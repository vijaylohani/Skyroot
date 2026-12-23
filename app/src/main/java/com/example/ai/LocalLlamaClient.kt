package com.example.ai

import android.util.Log
import com.example.model.AgentAction
import com.example.model.UiTreeSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.system.measureTimeMillis

private const val TAG = "LocalLlamaClient"

data class LocalPingResult(
    val online: Boolean,
    val latencyMs: Long?,
    val info: String
)

data class LocalInferenceResult(
    val action: AgentAction?,
    val latencyMs: Long,
    val error: String? = null
)

class LocalLlamaClient {
    private val pingClient = OkHttpClient.Builder()
        .connectTimeout(900, TimeUnit.MILLISECONDS)
        .readTimeout(1200, TimeUnit.MILLISECONDS)
        .build()

    private val inferClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(6000, TimeUnit.MILLISECONDS)
        .build()

    suspend fun ping(serverUrl: String): LocalPingResult = withContext(Dispatchers.IO) {
        val base = serverUrl.trim().substringBefore("/v1/").trimEnd('/')
        if (base.isBlank()) {
            return@withContext LocalPingResult(false, null, "Empty server URL")
        }
        val candidates = listOf("$base/health", "$base/v1/models")
        for (url in candidates) {
            try {
                var code = 0
                var bodyStr = ""
                val ms = measureTimeMillis {
                    val req = Request.Builder().url(url).get().build()
                    pingClient.newCall(req).execute().use { resp ->
                        code = resp.code
                        bodyStr = resp.body?.string().orEmpty()
                    }
                }
                if (code in 200..299) {
                    val modelId = runCatching {
                        JSONObject(bodyStr).optJSONArray("data")?.optJSONObject(0)?.optString("id")
                    }.getOrNull().orEmpty()
                    val label = if (modelId.isNotBlank()) "Online ($modelId)" else "llama.cpp ready"
                    return@withContext LocalPingResult(true, ms, "$label · ${ms}ms")
                }
            } catch (_: Exception) {
            }
        }
        LocalPingResult(false, null, "Offline (Termux llama-server not reachable)")
    }

    suspend fun decideAction(
        serverUrl: String,
        modelName: String,
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>
    ): LocalInferenceResult = withContext(Dispatchers.IO) {
        val systemPrompt = """
            You are SkyRoot Local Tiny Agent on rooted Android. Decide ONE next UI action from the stripped UI nodes.
            If the screen needs complex multi-step planning, shows an unexpected dialog/captcha, or you are unsure, return action "escalate_cloud".
            Respond ONLY with valid compact JSON matching:
            {"action":"tap|long_press|swipe|type|back|home|open_app|wait|escalate_cloud|done","x":0,"y":0,"endX":0,"endY":0,"text":"","appName":"","reason":"short","confidence":0.9}
        """.trimIndent()

        val w = snapshot.screenWidth.coerceAtLeast(720)
        val h = snapshot.screenHeight.coerceAtLeast(1280)
        val swipeGuide = "SWIPE_GUIDE (${w}x${h}): scroll_down=(${w / 2},${(h * 0.74f).toInt()})->(${w / 2},${(h * 0.26f).toInt()}), drawer_up=(${w / 2},${(h * 0.80f).toInt()})->(${w / 2},${(h * 0.22f).toInt()})"
        val historyText = if (recentHistory.isEmpty()) "none" else recentHistory.takeLast(4).joinToString(" -> ")
        val userPrompt = """
            GOAL: $goal
            RECENT: $historyText
            $swipeGuide
            UI:
            ${snapshot.toPromptPayload(maxNodes = 40)}
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", modelName)
            put("temperature", 0.1)
            put("max_tokens", 160)
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                }
            )
        }

        try {
            var rawContent = ""
            var httpCode = 0
            val latency = measureTimeMillis {
                val req = Request.Builder()
                    .url(serverUrl.trim())
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                inferClient.newCall(req).execute().use { resp ->
                    httpCode = resp.code
                    val respText = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val root = JSONObject(respText)
                        rawContent = root.getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("message")
                            .getString("content")
                    } else {
                        rawContent = respText
                    }
                }
            }
            if (httpCode !in 200..299) {
                return@withContext LocalInferenceResult(null, latency, "HTTP $httpCode")
            }
            val parsed = parseActionJson(rawContent)
                ?: return@withContext LocalInferenceResult(null, latency, "Invalid local JSON")
            LocalInferenceResult(parsed, latency, null)
        } catch (e: Exception) {
            Log.w(TAG, "Local llama inference failed: ${e.message}")
            LocalInferenceResult(null, 0L, e.message ?: "Local server unreachable")
        }
    }

    companion object {
        fun parseActionJson(raw: String): AgentAction? {
            val cleaned = raw.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            val jsonSlice = cleaned.substring(start, end + 1)
            return try {
                val obj = JSONObject(jsonSlice)
                AgentAction(
                    action = obj.optString("action", "wait").lowercase(),
                    x = if (obj.has("x") && !obj.isNull("x")) obj.optInt("x") else null,
                    y = if (obj.has("y") && !obj.isNull("y")) obj.optInt("y") else null,
                    endX = if (obj.has("endX") && !obj.isNull("endX")) obj.optInt("endX") else null,
                    endY = if (obj.has("endY") && !obj.isNull("endY")) obj.optInt("endY") else null,
                    text = obj.optString("text", "").takeIf { it.isNotBlank() },
                    appName = obj.optString("appName", "").takeIf { it.isNotBlank() },
                    reason = obj.optString("reason", ""),
                    confidence = obj.optDouble("confidence", 0.85),
                    rawJson = jsonSlice
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
