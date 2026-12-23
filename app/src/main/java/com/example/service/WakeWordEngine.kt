package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.ai.BargeInAction
import com.example.ai.SpokenIntentClassifier
import com.example.ai.VoiceBargeInMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.sqrt

private const val TAG = "WakeWordEngine"
private const val SAMPLE_RATE_HZ = 16_000
private const val FRAME_SAMPLES = 320 // 20ms frame at 16kHz
private const val PRE_ROLL_FRAMES = 35 // ~700ms pre-speech context
private const val MIN_SPEECH_MS = 260L
private const val SILENCE_END_MS = 620L
private const val MAX_UTTERANCE_MS = 6_500L

/**
 * Skydive-style continuous single-stream AudioRecord engine.
 * Keeps one silent AudioRecord pipe open whenever the top Mic Circle is Dark (LISTENING),
 * using sensitive MIC-gain VAD and non-blocking async classification so AudioRecord never drops frames.
 */
class WakeWordEngine(private val context: Context) {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null
    private var glowResetJob: Job? = null
    private val classifyingInFlight = AtomicBoolean(false)
    private val pendingUtterance = AtomicReference<Pair<ByteArray, Long>?>(null)
    private var lastErrorNoticeMs = 0L

    @Volatile
    private var listeningEnabled: Boolean = false

    @Volatile
    private var pausedForAgent: Boolean = false

    fun setEnabled(shouldListen: Boolean, agentActive: Boolean) {
        pausedForAgent = agentActive
        val wasEnabled = listeningEnabled
        listeningEnabled = shouldListen

        if (!shouldListen || !hasMicPermission()) {
            if (wasEnabled || captureJob != null) {
                stopStream()
            }
            return
        }

        if (captureJob?.isActive != true) {
            startContinuousStream()
        }
    }

    fun triggerDirectCommandCapture() {
        if (!hasMicPermission()) {
            HudOverlayBus.emitNotice(
                title = "Mic needed",
                message = "Grant Microphone permission to enable continuous listening",
                isError = true
            )
            return
        }
        HudOverlayBus.setTopCircleMode(TopCircleMode.LISTENING)
        HudOverlayBus.setWakePhase(WakeVoicePhase.CAPTURING_COMMAND, "Listening…")
        glowResetJob?.cancel()
        glowResetJob = engineScope.launch {
            delay(4500L)
            if (HudOverlayBus.state.value.wakePhase == WakeVoicePhase.CAPTURING_COMMAND) {
                HudOverlayBus.setWakePhase(
                    if (listeningEnabled) WakeVoicePhase.STANDBY_WAKE else WakeVoicePhase.OFF
                )
            }
        }
        if (captureJob?.isActive != true) {
            listeningEnabled = true
            startContinuousStream()
        }
    }

    fun destroy() {
        listeningEnabled = false
        stopStream()
        engineScope.cancel()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun stopStream() {
        glowResetJob?.cancel()
        captureJob?.cancel()
        captureJob = null
        HudOverlayBus.setVoiceLevel(0f)
        HudOverlayBus.setWakePhase(WakeVoicePhase.OFF)
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(minBufBytes: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            val rec = runCatching {
                AudioRecord(
                    src,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufBytes * 3
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                return rec
            }
            runCatching { rec?.release() }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun startContinuousStream() {
        captureJob?.cancel()
        captureJob = engineScope.launch {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_SAMPLES * 2 * 8)

            val audioRecord = createBestAudioRecord(minBufBytes)
            if (audioRecord == null) {
                Log.w(TAG, "AudioRecord failed to initialize on MIC or VOICE_RECOGNITION")
                HudOverlayBus.emitVoiceDiagnostic("ERR", "AudioRecord unavailable on device")
                HudOverlayBus.emitNotice(
                    title = "Mic Unavailable",
                    message = "Could not open continuous microphone stream",
                    isError = true
                )
                return@launch
            }

            val aec = runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(audioRecord.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()
            val ns = runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(audioRecord.audioSessionId)?.apply { enabled = true }
                } else null
            }.getOrNull()

            val shortBuf = ShortArray(FRAME_SAMPLES)
            val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_FRAMES + 2)
            var speechBuffer = ByteArrayOutputStream()
            var inSpeech = false
            var speechStartMs = 0L
            var lastVoiceMs = 0L
            var speechPeakRms = 0.0
            var noiseFloor = 100.0
            var lastMeterEmitMs = 0L
            var warmupFrames = 0

            try {
                audioRecord.startRecording()
                HudOverlayBus.setWakePhase(WakeVoicePhase.STANDBY_WAKE)
                HudOverlayBus.emitVoiceDiagnostic(
                    "INFO",
                    "Continuous mic ready (AEC=${aec != null}, NS=${ns != null})"
                )

                while (isActive && listeningEnabled) {
                    val readCount = audioRecord.read(shortBuf, 0, FRAME_SAMPLES)
                    if (readCount <= 0) {
                        delay(20L)
                        continue
                    }

                    val rms = computeRms(shortBuf, readCount)
                    val frameBytes = shortsToLittleEndianBytes(shortBuf, readCount)
                    val now = System.currentTimeMillis()
                    warmupFrames++

                    val bargeInActive = pausedForAgent

                    if (!inSpeech) {
                        val alpha = if (warmupFrames < 25) 0.16 else 0.06
                        noiseFloor = (noiseFloor * (1.0 - alpha) + rms * alpha).coerceIn(55.0, 2400.0)
                    } else {
                        // Slowly track rising/steady media playback even mid-utterance so speaker audio never hangs VAD
                        if (rms <= noiseFloor * 1.45) {
                            noiseFloor = (noiseFloor * 0.96 + rms * 0.04).coerceIn(55.0, 2400.0)
                        }
                        speechPeakRms = max(speechPeakRms, rms)
                    }

                    // Raise gate while agent is running so TTS/speaker audio doesn't self-trigger barge-in.
                    val startThreshold = if (bargeInActive) {
                        max(noiseFloor * 2.2, noiseFloor + 180.0).coerceIn(280.0, 3800.0)
                    } else {
                        max(noiseFloor * 1.72, noiseFloor + 115.0).coerceIn(190.0, 3400.0)
                    }
                    val baseSustain = (noiseFloor * 1.35 + 45.0).coerceIn(135.0, 2600.0)
                    val mediaDropFloor = if (noiseFloor > 240.0) speechPeakRms * 0.48 else 0.0
                    val activeThreshold = if (inSpeech) max(baseSustain, mediaDropFloor) else startThreshold

                    if (now - lastMeterEmitMs >= 45L) {
                        lastMeterEmitMs = now
                        val normLevel = ((rms - noiseFloor * 0.9) / max(450.0, noiseFloor * 1.2)).toFloat().coerceIn(0f, 1f)
                        val meter = if (inSpeech) normLevel.coerceAtLeast(0.32f) else normLevel * 0.45f
                        HudOverlayBus.setVoiceLevel(meter)
                    }

                    if (rms >= activeThreshold) {
                        if (!inSpeech) {
                            inSpeech = true
                            speechStartMs = now
                            speechPeakRms = rms
                            speechBuffer = ByteArrayOutputStream()
                            for (past in preRoll) {
                                speechBuffer.write(past)
                            }
                            preRoll.clear()
                        }
                        lastVoiceMs = now
                        speechBuffer.write(frameBytes)
                    } else if (inSpeech) {
                        speechBuffer.write(frameBytes)
                        val silenceElapsed = now - lastVoiceMs
                        val speechDuration = lastVoiceMs - speechStartMs
                        if (silenceElapsed >= SILENCE_END_MS || (now - speechStartMs) >= MAX_UTTERANCE_MS) {
                            val pcm = speechBuffer.toByteArray()
                            inSpeech = false
                            speechPeakRms = 0.0
                            speechBuffer.reset()
                            HudOverlayBus.setVoiceLevel(0f)

                            if (speechDuration >= MIN_SPEECH_MS && pcm.size > SAMPLE_RATE_HZ / 2) {
                                val wav = SpokenIntentClassifier.pcm16ToWav(pcm, SAMPLE_RATE_HZ, 1)
                                enqueueOrClassify(wav, speechDuration, isBargeInCandidate = bargeInActive)
                            }
                        }
                    } else {
                        if (preRoll.size >= PRE_ROLL_FRAMES) {
                            preRoll.removeFirst()
                        }
                        preRoll.addLast(frameBytes)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord continuous stream stopped: ${e.message}")
                HudOverlayBus.emitVoiceDiagnostic("ERR", "Mic stream error: ${e.message}")
            } finally {
                HudOverlayBus.setVoiceLevel(0f)
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
            }
        }
    }

    private fun enqueueOrClassify(wavBytes: ByteArray, speechDurationMs: Long, isBargeInCandidate: Boolean) {
        if (classifyingInFlight.compareAndSet(false, true)) {
            engineScope.launch {
                try {
                    processUtterance(wavBytes, speechDurationMs, isBargeInCandidate)
                    while (true) {
                        val next = pendingUtterance.getAndSet(null) ?: break
                        processUtterance(next.first, next.second, pausedForAgent)
                    }
                } finally {
                    classifyingInFlight.set(false)
                }
            }
        } else {
            pendingUtterance.set(wavBytes to speechDurationMs)
        }
    }

    private suspend fun processUtterance(
        wavBytes: ByteArray,
        speechDurationMs: Long,
        isBargeInCandidate: Boolean
    ) {
        val activePkg = SkyRootAccessibilityService.lastKnownPackage
        HudOverlayBus.emitVoiceDiagnostic(
            "INFO",
            "Heard ${speechDurationMs}ms speech (${wavBytes.size / 1024}KB) -> ${if (isBargeInCandidate) "barge-in check" else "classifying"}..."
        )
        try {
            val result = SpokenIntentClassifier.classifyAudio(wavBytes, activePkg)
            Log.d(
                TAG,
                "Heard=\"${result.transcript}\" isCmd=${result.isCommandForPhone} cmd=\"${result.command}\" bargeIn=$isBargeInCandidate reason=${result.reason}"
            )
            if (isBargeInCandidate || pausedForAgent) {
                val action = VoiceBargeInMatcher.matchBargeIn(result.transcript)
                if (action != null) {
                    HudOverlayBus.emitVoiceDiagnostic("WARN", "Barge-in $action: \"${result.transcript}\"")
                    when (action) {
                        BargeInAction.STOP -> {
                            HudOverlayBus.sendCommand(HudCommand.STOP_AGENT)
                            HudOverlayBus.emitBargeIn(result.transcript)
                        }
                        BargeInAction.CORRECTION -> {
                            HudOverlayBus.emitBargeIn(result.transcript)
                        }
                    }
                }
                return
            }
            if (result.transcript.isNotBlank()) {
                val tag = if (result.isCommandForPhone) "CMD: ${result.command}" else "IGNORED (${result.reason})"
                HudOverlayBus.emitVoiceDiagnostic("INFO", "Heard \"${result.transcript}\" -> $tag")
            }
            if (result.isCommandForPhone && result.command.isNotBlank()) {
                HudOverlayBus.setWakePhase(WakeVoicePhase.CAPTURING_COMMAND, result.command)
                HudOverlayBus.emitSpokenCommand(result.command)
                glowResetJob?.cancel()
                glowResetJob = engineScope.launch {
                    delay(1800L)
                    HudOverlayBus.setWakePhase(
                        if (listeningEnabled) WakeVoicePhase.STANDBY_WAKE else WakeVoicePhase.OFF
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Voice classifier failed"
            Log.w(TAG, "Spoken intent classification error: $msg")
            HudOverlayBus.emitVoiceDiagnostic("ERR", "Voice classifier failed: $msg")
            val now = System.currentTimeMillis()
            if (now - lastErrorNoticeMs > 12_000L) {
                lastErrorNoticeMs = now
                val shortMsg = if ("app check" in msg.lowercase()) {
                    "App Check invalid for voice AI — relaunch from AI Studio preview"
                } else {
                    msg.take(90)
                }
                HudOverlayBus.emitNotice(
                    title = "Mic Listener Notice",
                    message = shortMsg,
                    isError = true
                )
            }
        }
    }

    private fun computeRms(buf: ShortArray, len: Int): Double {
        var sumSq = 0.0
        for (i in 0 until len) {
            val v = buf[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / len.coerceAtLeast(1))
    }

    private fun shortsToLittleEndianBytes(buf: ShortArray, len: Int): ByteArray {
        val out = ByteArray(len * 2)
        for (i in 0 until len) {
            val s = buf[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }
}
