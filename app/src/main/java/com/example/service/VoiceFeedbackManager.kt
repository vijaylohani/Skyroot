package com.example.service

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

private const val TAG = "VoiceFeedbackManager"

enum class Earcon {
    WAKE,
    TAP,
    DONE,
    ERROR
}

/**
 * Provides concise TTS spoken replies and subtle short earcons (wake chime, tap tick, done tone, error buzz)
 * so SkyRoot feels responsive hands-free without forcing the user to stare at the screen.
 */
class VoiceFeedbackManager(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady = false

    @Volatile
    private var enabled: Boolean = true

    private var toneGenerator: ToneGenerator? = null

    init {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    runCatching { tts?.language = Locale.getDefault() }
                } else {
                    Log.w(TAG, "TTS init failed with status=$status")
                }
            }
        }
        runCatching {
            toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 38)
        }
    }

    fun setEnabled(isEnabled: Boolean) {
        enabled = isEnabled
    }

    fun playEarcon(earcon: Earcon) {
        if (!enabled) return
        scope.launch {
            runCatching {
                val (tone, ms) = when (earcon) {
                    Earcon.WAKE -> ToneGenerator.TONE_PROP_BEEP to 70
                    Earcon.TAP -> ToneGenerator.TONE_PROP_ACK to 35
                    Earcon.DONE -> ToneGenerator.TONE_PROP_BEEP2 to 110
                    Earcon.ERROR -> ToneGenerator.TONE_PROP_NACK to 130
                }
                toneGenerator?.startTone(tone, ms)
            }
        }
    }

    fun speak(text: String, flush: Boolean = true) {
        if (!enabled) return
        val clean = text.trim().replace(Regex("""\s+"""), " ").take(160)
        if (clean.isEmpty() || !ttsReady) return
        runCatching {
            val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            tts?.speak(clean, mode, null, "skyroot_${System.nanoTime()}")
        }
    }

    fun release() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }
}
