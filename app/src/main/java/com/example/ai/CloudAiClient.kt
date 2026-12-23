package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.model.AgentAction
import com.example.model.AgentSettings
import com.example.model.CloudProvider
import com.example.model.GeminiModelTier
import com.example.model.UiTreeSnapshot
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.system.measureTimeMillis

private const val TAG = "CloudAiClient"
private const val PRIMARY_TIMEOUT_MS = 20_000L
private const val FALLBACK_TIMEOUT_MS = 25_000L

data class CloudStreamResult(
    val actions: List<AgentAction>,
    val latencyMs: Long,
    val modelUsed: String,
    val rawTranscript: String
)

class CloudAiClient {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4000, TimeUnit.MILLISECONDS)
        .readTimeout(25_000, TimeUnit.MILLISECONDS)
        .build()

    private val plannerInstruction = content {
        text(
            """
            You are SkyRoot (Freefall for Android), an ultra-fast Android UI automation planner.
            Output ONLY newline-delimited action commands (one command per line, NO markdown fences, NO commentary).
            Allowed commands:
              open "AppName"
              find "Exact or partial visible button/text"
              find_or_scroll "Off-screen button/text to locate locally by scrolling"
              tap X Y
              long_press X Y
              swipe X1 Y1 X2 Y2
              scroll down|up
              type "text to enter"
              enter
              back
              home
              wait 600
              milestone_done "completed current subtask summary"
              noop "not visible on screen; take no action"
              stuck "clear reason why task is blocked or app shows error"
              done "short summary"

            Rules:
            - CONTEXTUAL FOLLOW-UPS (use SESSION_CONTEXT): If GOAL is a short follow-up like "more", "aur", "again", "next", "continue", "same", or "thoda aur", inspect SESSION_CONTEXT to see what the user just did in the active app. For example, if the previous turn scrolled down/up (e.g. in Instagram, Chrome, YouTube, Settings), IMMEDIATELY perform `scroll down` (or `scroll up` / `swipe`) again and emit `done "Scrolled more"`. Never reply stuck on "more" when a clear previous action exists in SESSION_CONTEXT!
            - APP-AWARE BARE NAMES & SAFE NO-OP RULE: If GOAL is a bare person/item/chat name with NO action verb (e.g. "Vijay", "Mom", "Rahul") while in a chat/list/social app (WhatsApp, Telegram, Messages, Contacts, Instagram, Settings): check ACTIVE_UI on the current screen. If a matching name/chat is VISIBLY present in ACTIVE_UI, tap it (`find "Vijay"`) and emit `done "Opened Vijay"`. If it is NOT visible anywhere in ACTIVE_UI, DO NOT open any random chat, DO NOT scroll or search unless asked — immediately emit `noop "Vijay not visible on current screen"`.
            - When MILESTONE_PROGRESS is provided, focus ONLY on completing the active `<-- CURRENT SUBTASK` milestone. Once that milestone is visibly completed on screen (and remaining `[ ]` milestones still exist), emit `milestone_done "summary"` so SkyRoot advances to the next milestone! Emit `done "final summary"` ONLY after the FINAL milestone succeeds.
            - To open Settings, Chrome, YouTube, Flipkart, Gemini, ChatGPT, or any app, emit ONLY `open "AppName"` on this turn — SkyRoot launches the native app if installed, or automatically opens its website in the browser if not installed!
            - Think with common sense: if an app isn't installed natively (e.g. Flipkart, Amazon, Zomato, Myntra), continue completing the goal on its website in Chrome (dismiss login/cookie popups, tap the Search box, type the item, and review results).
            - NEVER emit `done` on the same turn as `open`, and NEVER emit `done` until you DOUBLE-CHECK ACTIVE_UI + RECENT_STEPS to confirm EVERY milestone of GOAL actually succeeded (including sub-steps like desktop site, notebooks/history, searching, or playing).
            - In Chrome/browser: dismiss any "Use without an account"/"Got it"/"No thanks" prompt if visible; tap the address/search bar before `type "https://m.youtube.com"` + `enter`; if asked for Desktop site, tap Chrome's 3-dot "More options"/"Customize" menu and enable "Desktop site" before or after loading the page.
            - For search/play goals: tap/find "Search", emit `type "query"` + `enter` (or tap matching suggestion), then tap the video/play item. Once the watch/player screen shows active player controls (e.g. "Pause", "Pause video", "Miniplayer", "Seek", "Like", "Subscribe"), IMMEDIATELY emit `done "Playing <title>"` — do NOT tap again or wait around once playback started.
            - In AI / chat apps (ChatGPT, Gemini, WhatsApp, Telegram, Messages): after `type "..."`, tap the Send/Submit arrow button (`find "Send"` or `tap X Y` on the rightmost Send button beside/below the input box — NOT the Microphone button). Emit `enter` only if no Send button is visible.
            - If ACTIVE_UI shows an app/network error (e.g. "400", "Something went wrong", "No connection") or you repeated the same step twice with no screen change, emit `stuck "what blocked it and what screen shows"` instead of `done`.
            - For scrolling/sliding, use `scroll down`, `scroll up`, or `swipe X1 Y1 X2 Y2` strictly using the exact pixel hints in SWIPE_GUIDE for the current SCREEN size.
            - Prefer `find "Label"` when a visible node label is in ACTIVE_UI, or `tap X Y` using exact coordinates from ACTIVE_UI.
            - Emit 1 to 2 immediate commands for the current screen, then stop.
            """.trimIndent()
        )
    }

    private fun buildStreamingPlanner(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                maxOutputTokens = 512
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = plannerInstruction
        )

    private val flashLiteModel by lazy {
        buildStreamingPlanner("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private val flashModel by lazy {
        // gemini-3.8-flash rejects ThinkingLevel.MINIMAL with HTTP 400; LOW minimizes latency safely.
        buildStreamingPlanner("gemini-3.8-flash", ThinkingLevel.LOW)
    }

    private val hydrogenModel by lazy {
        // gemini-4-hydrogen defaults to HIGH and rejects MINIMAL with HTTP 400; LOW minimizes latency safely.
        buildStreamingPlanner("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    /**
     * Streams Freefall-style newline-delimited commands and triggers [onActionLine]
     * the instant each complete line arrives!
     */
    suspend fun streamPlan(
        settings: AgentSettings,
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>,
        visionBitmap: Bitmap? = null,
        milestoneContext: String = "",
        sessionContext: String = "",
        onActionLine: suspend (AgentAction) -> Unit
    ): CloudStreamResult {
        val safeSnapshot = if (settings.privacyShieldEnabled) {
            PrivacyGuard.sanitizeForCloud(snapshot)
        } else {
            snapshot
        }
        return when {
            settings.cloudProvider == CloudProvider.TERMUX_WS && visionBitmap == null -> {
                streamFromTermuxWebSocket(settings, goal, safeSnapshot, recentHistory, milestoneContext, sessionContext, onActionLine)
            }
            settings.cloudProvider == CloudProvider.GROQ_OPENAI &&
                settings.customCloudApiKey.isNotBlank() &&
                visionBitmap == null -> {
                streamFromOpenAiCompatible(settings, goal, safeSnapshot, recentHistory, milestoneContext, sessionContext, onActionLine)
            }
            else -> {
                streamFromFirebaseAi(
                    settings.geminiModelTier,
                    goal,
                    safeSnapshot,
                    recentHistory,
                    visionBitmap,
                    milestoneContext,
                    sessionContext,
                    onActionLine
                )
            }
        }
    }

    private suspend fun streamFromFirebaseAi(
        tier: GeminiModelTier,
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>,
        visionBitmap: Bitmap?,
        milestoneContext: String,
        sessionContext: String,
        onActionLine: suspend (AgentAction) -> Unit
    ): CloudStreamResult {
        val w = snapshot.screenWidth.coerceAtLeast(720)
        val h = snapshot.screenHeight.coerceAtLeast(1280)
        val swipeGuide = "SWIPE_GUIDE (${w}x${h}): " +
            "scroll_down=swipe ${w / 2} ${(h * 0.74f).toInt()} ${w / 2} ${(h * 0.26f).toInt()} | " +
            "scroll_up=swipe ${w / 2} ${(h * 0.28f).toInt()} ${w / 2} ${(h * 0.76f).toInt()} | " +
            "drawer_up=swipe ${w / 2} ${(h * 0.80f).toInt()} ${w / 2} ${(h * 0.22f).toInt()} | " +
            "next_page=swipe ${(w * 0.86f).toInt()} ${h / 2} ${(w * 0.14f).toInt()} ${h / 2}"
        val historyText = if (recentHistory.isEmpty()) "None" else recentHistory.takeLast(6).joinToString(" -> ")
        val sessionBlock = if (sessionContext.isNotBlank()) "SESSION_CONTEXT:\n$sessionContext\n" else ""
        val milestoneBlock = if (milestoneContext.isNotBlank()) "$milestoneContext\n" else ""
        val promptText = """
            GOAL: $goal
            ${sessionBlock}${milestoneBlock}RECENT_STEPS: $historyText
            $swipeGuide
            ACTIVE_UI:
            ${snapshot.toPromptPayload(maxNodes = 70)}
        """.trimIndent()

        val promptContent: Content = content {
            if (visionBitmap != null) {
                image(visionBitmap)
                text("XML nodes unavailable/empty; use this 540p screenshot (${snapshot.screenWidth}x${snapshot.screenHeight}) to pick actions.\n$promptText")
            } else {
                text(promptText)
            }
        }

        val candidateTiers = GeminiQuotaTracker.orderedTiers(tier)
        var usedModel = candidateTiers.first().modelId
        val emittedActions = mutableListOf<AgentAction>()
        val fullTranscript = StringBuilder()

        val latency = measureTimeMillis {
            runWithMultiModelFallback(
                tiers = candidateTiers,
                modelFor = { targetTier ->
                    when (targetTier) {
                        GeminiModelTier.FLASH_LITE -> flashLiteModel
                        GeminiModelTier.FLASH -> flashModel
                        GeminiModelTier.HYDROGEN -> hydrogenModel
                    }
                },
                onAttemptTier = { usedModel = it.modelId }
            ) { model ->
                emittedActions.clear()
                fullTranscript.clear()
                val lineBuffer = StringBuilder()

                model.generateContentStream(promptContent).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        fullTranscript.append(delta)
                        lineBuffer.append(delta)
                        while (true) {
                            val nlIdx = lineBuffer.indexOf("\n")
                            if (nlIdx == -1) break
                            val completeLine = lineBuffer.substring(0, nlIdx)
                            lineBuffer.delete(0, nlIdx + 1)
                            val parsed = FreefallDslParser.parseLine(completeLine)
                            if (parsed != null) {
                                emittedActions.add(parsed)
                                onActionLine(parsed)
                            }
                        }
                    }
                }

                val tail = lineBuffer.toString()
                if (tail.isNotBlank()) {
                    val parsed = FreefallDslParser.parseLine(tail)
                    if (parsed != null) {
                        emittedActions.add(parsed)
                        onActionLine(parsed)
                    }
                }
            }
        }

        if (emittedActions.isEmpty()) {
            throw IllegalStateException(
                "Cloud planner returned no executable commands (${fullTranscript.toString().take(80)})"
            )
        }

        return CloudStreamResult(
            actions = emittedActions,
            latencyMs = latency,
            modelUsed = usedModel,
            rawTranscript = fullTranscript.toString()
        )
    }

    private suspend fun streamFromOpenAiCompatible(
        settings: AgentSettings,
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>,
        milestoneContext: String,
        sessionContext: String,
        onActionLine: suspend (AgentAction) -> Unit
    ): CloudStreamResult = withContext(Dispatchers.IO) {
        val w = snapshot.screenWidth.coerceAtLeast(720)
        val h = snapshot.screenHeight.coerceAtLeast(1280)
        val swipeGuide = "SWIPE_GUIDE (${w}x${h}): scroll_down=swipe ${w / 2} ${(h * 0.74f).toInt()} ${w / 2} ${(h * 0.26f).toInt()} | drawer_up=swipe ${w / 2} ${(h * 0.80f).toInt()} ${w / 2} ${(h * 0.22f).toInt()} | next_page=swipe ${(w * 0.86f).toInt()} ${h / 2} ${(w * 0.14f).toInt()} ${h / 2}"
        val historyText = if (recentHistory.isEmpty()) "None" else recentHistory.takeLast(6).joinToString(" -> ")
        val sys = """
            You are SkyRoot (Freefall Android). Output ONLY newline-delimited action commands:
            open "AppName" | find "Label" | tap X Y | swipe X1 Y1 X2 Y2 | scroll down|up | type "text" | enter | back | home | wait 600 | milestone_done "msg" | noop "msg" | stuck "msg" | done "msg"
        """.trimIndent()
        val sBlock = if (sessionContext.isNotBlank()) "SESSION_CONTEXT:\n$sessionContext\n" else ""
        val mBlock = if (milestoneContext.isNotBlank()) "$milestoneContext\n" else ""
        val usr = "GOAL: $goal\n${sBlock}${mBlock}RECENT: $historyText\n$swipeGuide\nACTIVE_UI:\n${snapshot.toPromptPayload(70)}"

        val payload = JSONObject().apply {
            put("model", settings.customCloudModel.trim().ifEmpty { "llama-3.3-70b-versatile" })
            put("temperature", 0.1)
            put("max_tokens", 256)
            put("stream", true)
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", sys))
                    put(JSONObject().put("role", "user").put("content", usr))
                }
            )
        }

        val actions = mutableListOf<AgentAction>()
        val transcript = StringBuilder()
        val lineBuf = StringBuilder()

        val latency = measureTimeMillis {
            val req = Request.Builder()
                .url(settings.customCloudUrl.trim())
                .addHeader("Authorization", "Bearer ${settings.customCloudApiKey.trim()}")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(160)
                    throw IllegalStateException("Custom SSE HTTP ${resp.code}: $err")
                }
                val source = resp.body?.source() ?: throw IllegalStateException("Empty SSE body")
                while (!source.exhausted()) {
                    val sseLine = source.readUtf8Line() ?: break
                    if (!sseLine.startsWith("data:")) continue
                    val data = sseLine.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    val delta = runCatching {
                        JSONObject(data)
                            .getJSONArray("choices")
                            .getJSONObject(0)
                            .getJSONObject("delta")
                            .optString("content", "")
                    }.getOrDefault("")
                    if (delta.isNotEmpty()) {
                        transcript.append(delta)
                        lineBuf.append(delta)
                        while (true) {
                            val nl = lineBuf.indexOf("\n")
                            if (nl == -1) break
                            val line = lineBuf.substring(0, nl)
                            lineBuf.delete(0, nl + 1)
                            FreefallDslParser.parseLine(line)?.let {
                                actions.add(it)
                                onActionLine(it)
                            }
                        }
                    }
                }
                if (lineBuf.isNotBlank()) {
                    FreefallDslParser.parseLine(lineBuf.toString())?.let {
                        actions.add(it)
                        onActionLine(it)
                    }
                }
            }
        }

        if (actions.isEmpty()) {
            throw IllegalStateException("Custom SSE returned no commands: ${transcript.toString().take(80)}")
        }

        CloudStreamResult(actions, latency, settings.customCloudModel, transcript.toString())
    }

    private suspend fun streamFromTermuxWebSocket(
        settings: AgentSettings,
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>,
        milestoneContext: String,
        sessionContext: String,
        onActionLine: suspend (AgentAction) -> Unit
    ): CloudStreamResult {
        val rawLines = mutableListOf<String>()
        var elapsed = 0L
        val wsUrl = settings.termuxWsUrl.trim()

        val rawResponse = withTimeout(12_000L) {
            suspendCancellableCoroutine<String> { cont ->
                val startMs = System.currentTimeMillis()
                val req = Request.Builder().url(wsUrl).build()
                val buf = StringBuilder()
                val ws = httpClient.newWebSocket(
                    req,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            val msg = JSONObject().apply {
                                put("goal", goal)
                                put("session", sessionContext)
                                put("milestones", milestoneContext)
                                put("history", JSONArray(recentHistory))
                                put("ui", snapshot.toPromptPayload(70))
                            }
                            webSocket.send(msg.toString())
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (text.trim() == "[DONE]") {
                                elapsed = System.currentTimeMillis() - startMs
                                webSocket.close(1000, "done")
                                if (cont.isActive) cont.resume(buf.toString())
                            } else {
                                buf.append(text).append('\n')
                                rawLines.add(text)
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            if (cont.isActive) {
                                cont.resumeWithException(
                                    IllegalStateException("Termux WS failed ($wsUrl): ${t.message}")
                                )
                            }
                        }
                    }
                )
                cont.invokeOnCancellation { ws.cancel() }
            }
        }

        val actions = mutableListOf<AgentAction>()
        for (line in rawResponse.lines()) {
            val act = FreefallDslParser.parseLine(line)
            if (act != null) {
                actions.add(act)
                onActionLine(act)
            }
        }
        if (actions.isEmpty()) {
            throw IllegalStateException("Termux WS brain returned no commands")
        }
        return CloudStreamResult(actions, elapsed, "Termux Python WS", rawResponse)
    }

    private suspend fun <T> runWithMultiModelFallback(
        tiers: List<GeminiModelTier>,
        modelFor: (GeminiModelTier) -> GenerativeModel,
        onAttemptTier: (GeminiModelTier) -> Unit,
        block: suspend (GenerativeModel) -> T
    ): T {
        var lastError: Exception? = null
        tiers.forEachIndexed { idx, targetTier ->
            val timeoutMs = if (idx == 0) PRIMARY_TIMEOUT_MS else FALLBACK_TIMEOUT_MS
            try {
                onAttemptTier(targetTier)
                return withTimeout(timeoutMs) { block(modelFor(targetTier)) }
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastError = e
                Log.w(TAG, "${targetTier.modelId} timed out; trying next tier", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (GeminiQuotaTracker.isQuotaError(e)) {
                    GeminiQuotaTracker.markQuotaExhausted(targetTier)
                }
                if (!GeminiQuotaTracker.isTransientOrQuotaError(e) || idx == tiers.lastIndex) {
                    throw e
                }
                lastError = e
                Log.w(TAG, "${targetTier.modelId} transient/quota error; failing over to next tier", e)
            }
        }
        throw lastError ?: IllegalStateException("All Gemini tiers unavailable")
    }
}
