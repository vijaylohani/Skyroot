package com.example.ai

import android.util.Log
import com.example.model.GeminiModelTier
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream

private const val TAG = "SpokenIntentClassifier"

data class SpokenIntentResult(
    val transcript: String,
    val isCommandForPhone: Boolean,
    val command: String,
    val reason: String
)

/**
 * Transcribes continuous microphone utterances directly from raw WAV audio using
 * Firebase AI Logic (Gemini). Whenever the mic circle is ON (LISTENING), every genuine
 * spoken phrase is treated directly as a command for SkyRoot (no personal-talk guardrail).
 */
object SpokenIntentClassifier {

    private val responseSchema = Schema.obj(
        properties = mapOf(
            "transcript" to Schema.string(description = "Exact transcript of what was spoken (Hindi, Hinglish, or English); empty string if only noise or silence"),
            "hasSpeech" to Schema.boolean(description = "True whenever intelligible human words were spoken; false ONLY for pure silence, wind, coughs, or background hum"),
            "command" to Schema.string(description = "Clean spoken instruction in user's words with any wake phrase like 'Oye Chhotu' removed, or empty string when hasSpeech is false"),
            "reason" to Schema.string(description = "Very short status note")
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are SkyRoot's hands-free voice command transcriber.
            The user manually keeps the listening circle ON ONLY when talking directly to SkyRoot.
            Do NOT filter out or reject foreground speech as "personal conversation" — ANY intelligible foreground human words spoken by the user in Hindi, Hinglish, or English are a direct instruction for SkyRoot (`hasSpeech = true`).
            Note: A YouTube video, music, or reel may be playing in the background on the speaker. Ignore background song lyrics/media dialogue and transcribe ONLY the user's direct foreground command.
            Set `hasSpeech = false` ONLY if the audio is silence, ambient hum, or purely background music/YouTube audio with NO user voice command.
            Strip optional wake phrases ("Oye Chhotu", "Chhotu", "Hey Chhotu") from `command`, keep the rest of the user's instruction intact, and preserve Hindi/Hinglish/English meaning accurately.
            """.trimIndent()
        )
    }

    private fun buildModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = this@SpokenIntentClassifier.responseSchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = systemPrompt
        )

    private val flashLiteModel by lazy { buildModel(GeminiModelTier.FLASH_LITE.modelId, ThinkingLevel.MINIMAL) }
    private val flashModel by lazy { buildModel(GeminiModelTier.FLASH.modelId, ThinkingLevel.LOW) }
    private val hydrogenModel by lazy { buildModel(GeminiModelTier.HYDROGEN.modelId, ThinkingLevel.LOW) }

    private fun modelFor(tier: GeminiModelTier): GenerativeModel = when (tier) {
        GeminiModelTier.FLASH_LITE -> flashLiteModel
        GeminiModelTier.FLASH -> flashModel
        GeminiModelTier.HYDROGEN -> hydrogenModel
    }

    suspend fun classifyAudio(wavBytes: ByteArray, activePackage: String): SpokenIntentResult {
        if (wavBytes.size <= 44) {
            return SpokenIntentResult("", false, "", "Empty audio")
        }
        val prompt = content {
            inlineData(wavBytes, "audio/wav")
            text("Active foreground screen package: ${activePackage.ifBlank { "unknown" }}. Transcribe the spoken command.")
        }
        val jsonText = runWithFallback { model ->
            val buf = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buf.append(chunk.text.orEmpty())
            }
            buf.toString()
        }
        return parseClassificationJson(jsonText)
    }

    fun parseClassificationJson(rawJson: String): SpokenIntentResult {
        if (rawJson.isBlank()) {
            return SpokenIntentResult("", false, "", "Empty response")
        }
        val trimmed = rawJson.trim()
        val candidate = if (trimmed.startsWith("{")) {
            trimmed
        } else {
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start != -1 && end > start) trimmed.substring(start, end + 1) else trimmed
        }
        val parsed = runCatching {
            val obj = JSONObject(candidate)
            val transcript = obj.optString("transcript", "").trim()
            val rawCommand = obj.optString("command", "").trim()
            val hasSpeech = obj.optBoolean("hasSpeech", false) ||
                obj.optBoolean("isCommandForPhone", false) ||
                transcript.isNotBlank() ||
                rawCommand.isNotBlank()
            val reason = obj.optString("reason", "").trim()
            Triple(transcript, hasSpeech, rawCommand) to reason
        }.getOrElse {
            // Pure-Kotlin fallback for JVM unit tests where android.jar stubs org.json.JSONObject
            fun extractStr(key: String): String =
                Regex("\"$key\"\\s*:\\s*\"((?:\\\\\"|[^\"])*)\"").find(candidate)
                    ?.groupValues?.get(1)?.replace("\\\"", "\"")?.trim().orEmpty()
            fun extractBool(key: String): Boolean =
                Regex("\"$key\"\\s*:\\s*(true|false)", RegexOption.IGNORE_CASE).find(candidate)
                    ?.groupValues?.get(1)?.equals("true", ignoreCase = true) == true
            val transcript = extractStr("transcript")
            val rawCommand = extractStr("command")
            val hasSpeech = extractBool("hasSpeech") ||
                extractBool("isCommandForPhone") ||
                transcript.isNotBlank() ||
                rawCommand.isNotBlank()
            val reason = extractStr("reason")
            Triple(transcript, hasSpeech, rawCommand) to reason
        }
        val (triple, reason) = parsed
        val (transcript, hasSpeech, rawCommand) = triple
        val wakeStripped = WakeWordMatcher.inspect(rawCommand.ifBlank { transcript })
        val finalCmd = if (!hasSpeech) {
            ""
        } else if (wakeStripped.detected && wakeStripped.commandAfterWake.isNotBlank()) {
            wakeStripped.commandAfterWake
        } else {
            rawCommand.ifBlank { transcript }
        }
        return SpokenIntentResult(
            transcript = transcript,
            isCommandForPhone = hasSpeech && finalCmd.isNotBlank(),
            command = if (hasSpeech) finalCmd else "",
            reason = reason
        )
    }

    /**
     * Direct command mode (guardrail removed): any non-empty spoken phrase executes as a SkyRoot command,
     * with optional wake phrase ("Oye Chhotu" / "Chhotu") stripped automatically.
     */
    fun classifyTextHeuristic(text: String): SpokenIntentResult {
        val raw = text.trim()
        if (raw.isEmpty()) return SpokenIntentResult("", false, "", "Empty")
        val wake = WakeWordMatcher.inspect(raw)
        val cmd = if (wake.detected && wake.commandAfterWake.isNotBlank()) {
            wake.commandAfterWake
        } else if (wake.detected) {
            ""
        } else {
            raw
        }
        return if (cmd.isNotBlank()) {
            SpokenIntentResult(raw, true, cmd, "Direct command mode (no guardrail)")
        } else {
            SpokenIntentResult(raw, false, "", "Wake word only")
        }
    }

    fun pcm16ToWav(pcmBytes: ByteArray, sampleRate: Int = 16000, channels: Int = 1): ByteArray {
        val byteRate = sampleRate * channels * 2
        val totalAudioLen = pcmBytes.size
        val totalDataLen = totalAudioLen + 36
        val out = ByteArrayOutputStream(totalAudioLen + 44)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, totalDataLen)
        out.write("WAVE".toByteArray(Charsets.US_ASCII))
        out.write("fmt ".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, 16)
        writeShortLE(out, 1) // PCM
        writeShortLE(out, channels)
        writeIntLE(out, sampleRate)
        writeIntLE(out, byteRate)
        writeShortLE(out, channels * 2)
        writeShortLE(out, 16)
        out.write("data".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, totalAudioLen)
        out.write(pcmBytes)
        return out.toByteArray()
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
        out.write((value shr 16) and 0xFF)
        out.write((value shr 24) and 0xFF)
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }

    private suspend fun <T> runWithFallback(block: suspend (GenerativeModel) -> T): T {
        val tiers = GeminiQuotaTracker.orderedTiers(GeminiModelTier.FLASH_LITE)
        var lastError: Exception? = null
        tiers.forEachIndexed { idx, tier ->
            val timeoutMs = if (idx == 0) 14_000L else 18_000L
            try {
                return withTimeout(timeoutMs) { block(modelFor(tier)) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastError = e
                Log.w(TAG, "${tier.modelId} voice classifier timed out; trying next tier", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (GeminiQuotaTracker.isQuotaError(e)) {
                    GeminiQuotaTracker.markQuotaExhausted(tier)
                }
                if (!GeminiQuotaTracker.isTransientOrQuotaError(e) || idx == tiers.lastIndex) {
                    throw e
                }
                lastError = e
                Log.w(TAG, "${tier.modelId} voice classifier error; failing over", e)
            }
        }
        throw lastError ?: IllegalStateException("All voice classifier models unavailable")
    }
}
