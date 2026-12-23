package com.example.model

enum class BrainSource(val label: String, val badgeText: String) {
    LOCAL("Local Tiny LLM", "⚡ Local"),
    CLOUD("Cloud Streaming", "☁️ Cloud"),
    VISION("Vision 540p", "👁️ Vision"),
    ROUTER("Smart Router", "⇄ Router"),
    SAFETY("Safety Gate", "🛡️ Risky?")
}

enum class ExecutionMode(val title: String, val subtitle: String) {
    DRIVE("Drive", "Executes real taps, swipes, and typing via su / Accessibility"),
    DRY_RUN("Dry-Run", "Previews bounding boxes & planned taps without touching the screen"),
    GUIDE("Guide", "Highlights target UI controls with labels for manual tapping"),
    BACKGROUND("Background", "Uses Accessibility node actions without injecting screen touches")
}

enum class RoutingMode(val title: String, val subtitle: String) {
    HYBRID_AUTO("Hybrid Auto", "Local handles simple/safety checks; Cloud streams multi-step plans"),
    LOCAL_FIRST("Local First", "Always attempt Termux llama.cpp / FastAPI brain before Cloud"),
    CLOUD_ONLY("Cloud Only", "Direct line-by-line streaming Cloud planner")
}

enum class LocalModelPreset(
    val displayName: String,
    val quant: String,
    val ramFootprint: String,
    val note: String,
    val ggufFilename: String
) {
    QWEN_1_5B(
        displayName = "Qwen2.5-1.5B-Instruct",
        quant = "Q4_K_M",
        ramFootprint = "~1.0 GB RAM",
        note = "Best JSON & Freefall DSL accuracy",
        ggufFilename = "qwen2.5-1.5b-instruct-q4_k_m.gguf"
    ),
    QWEN_0_5B(
        displayName = "Qwen2.5-0.5B-Instruct",
        quant = "Q4_K_M",
        ramFootprint = "~420 MB RAM",
        note = "300-600ms basic taps & safety checks",
        ggufFilename = "qwen2.5-0.5b-instruct-q4_k_m.gguf"
    ),
    SMOLLM2_360M(
        displayName = "SmolLM2-360M-Instruct",
        quant = "Q4_K_M",
        ramFootprint = "~340 MB RAM",
        note = "Extreme speed for 2GB phones",
        ggufFilename = "smollm2-360m-instruct-q4_k_m.gguf"
    )
}

enum class CloudProvider(val title: String, val subtitle: String) {
    GEMINI_FLASH("Gemini Flash (Streaming)", "Built-in Firebase AI Logic line-by-line streaming"),
    GROQ_OPENAI("Groq / Custom SSE", "Optional external OpenAI-compatible SSE endpoint"),
    TERMUX_WS("Termux Python Brain (WS)", "Local/Laptop Freefall-style WebSocket brain")
}

data class UiNode(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val resourceId: String,
    val className: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val centerX: Int,
    val centerY: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val bounds: String,
    val isPassword: Boolean = false
) {
    fun bestLabel(): String {
        val primary = text.trim().ifEmpty { contentDesc.trim() }
        if (primary.isNotEmpty()) return primary.take(48)
        val shortRes = resourceId.substringAfterLast('/').trim()
        if (shortRes.isNotEmpty()) return "#$shortRes"
        return className.substringAfterLast('.').ifEmpty { "Node" }
    }

    fun toCompactLine(): String {
        val flags = buildList {
            if (clickable) add("tap")
            if (editable) add("input")
            if (scrollable) add("scroll")
        }.joinToString(",")
        val flagStr = if (flags.isNotEmpty()) " [$flags]" else ""
        val cleanLabel = bestLabel().replace("\"", "'").replace("\n", " ")
        return "[$id] \"$cleanLabel\" ($centerX, $centerY)$flagStr"
    }
}

data class UiTreeSnapshot(
    val packageName: String,
    val nodes: List<UiNode>,
    val source: String,
    val captureMs: Long,
    val screenWidth: Int,
    val screenHeight: Int
) {
    fun toPromptPayload(maxNodes: Int = 65): String {
        if (nodes.isEmpty()) return "PACKAGE: $packageName\nSCREEN: ${screenWidth}x${screenHeight}\nNODES: (empty)"
        val header = "PACKAGE: $packageName | SCREEN: ${screenWidth}x${screenHeight} | SOURCE: $source"
        val lines = nodes.take(maxNodes).joinToString("\n") { it.toCompactLine() }
        return "$header\n$lines"
    }

    fun findBestMatch(query: String): UiNode? {
        val q = query.trim().lowercase()
        if (q.isBlank()) return null
        return nodes.firstOrNull {
            it.text.trim().lowercase() == q || it.contentDesc.trim().lowercase() == q
        } ?: nodes.firstOrNull {
            it.bestLabel().lowercase().contains(q) ||
                it.text.lowercase().contains(q) ||
                it.contentDesc.lowercase().contains(q) ||
                it.resourceId.lowercase().contains(q)
        }
    }
}

data class AgentAction(
    val action: String,
    val x: Int? = null,
    val y: Int? = null,
    val endX: Int? = null,
    val endY: Int? = null,
    val text: String? = null,
    val appName: String? = null,
    val targetQuery: String? = null,
    val reason: String = "",
    val confidence: Double = 1.0,
    val rawJson: String = "",
    val isRisky: Boolean = false
)

data class AgentStepTrace(
    val stepNumber: Int,
    val brainSource: BrainSource,
    val action: AgentAction,
    val outcomeOk: Boolean,
    val outcomeDetail: String,
    val inferenceMs: Long,
    val executionMs: Long,
    val nodeCount: Int,
    val packageName: String,
    val usedVisionFallback: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

data class TargetBoxOverlay(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val label: String,
    val isDryRun: Boolean = false,
    val id: Long = System.nanoTime()
)

data class NumberedBadgeOverlay(
    val number: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val centerX: Int,
    val centerY: Int,
    val label: String
)

data class DiagnosticLogEntry(
    val timestampMs: Long = System.currentTimeMillis(),
    val tag: String,
    val level: String, // INFO, WARN, ERR
    val message: String
)

data class SystemHealth(
    val isRooted: Boolean = false,
    val persistentShellActive: Boolean = false,
    val suLatencyMs: Long? = null,
    val rootMessage: String = "Checking root...",
    val accessibilityEnabled: Boolean = false,
    val overlayGranted: Boolean = false,
    val micGranted: Boolean = false,
    val localLlmOnline: Boolean = false,
    val localLlmLatencyMs: Long? = null,
    val localLlmInfo: String = "Not checked",
    val touchPauseListening: Boolean = false
)

enum class GeminiModelTier(
    val modelId: String,
    val title: String,
    val note: String
) {
    FLASH_LITE(
        modelId = "gemini-3.5-flash-lite",
        title = "Gemini 3.5 Flash-Lite",
        note = "Default · Highest free-tier quota & fastest TTFT"
    ),
    FLASH(
        modelId = "gemini-3.8-flash",
        title = "Gemini 3.8 Flash",
        note = "Balanced reasoning & fast streaming"
    ),
    HYDROGEN(
        modelId = "gemini-4-hydrogen",
        title = "Gemini 4 Hydrogen",
        note = "Flagship intelligence (20 req/day free tier)"
    )
}

data class AgentSettings(
    val executionMode: ExecutionMode = ExecutionMode.DRIVE,
    val localServerUrl: String = "http://127.0.0.1:8080/v1/chat/completions",
    val termuxWsUrl: String = "ws://127.0.0.1:8765/ws",
    val localPreset: LocalModelPreset = LocalModelPreset.QWEN_1_5B,
    val routingMode: RoutingMode = RoutingMode.HYBRID_AUTO,
    val cloudProvider: CloudProvider = CloudProvider.GEMINI_FLASH,
    val geminiModelTier: GeminiModelTier = GeminiModelTier.FLASH_LITE,
    val customCloudUrl: String = "https://api.groq.com/openai/v1/chat/completions",
    val customCloudModel: String = "llama-3.3-70b-versatile",
    val customCloudApiKey: String = "",
    val xmlFirstVisionSecond: Boolean = true,
    val changeGatedCapture: Boolean = true,
    val safetyGateEnabled: Boolean = true,
    val usePersistentSuShell: Boolean = true,
    val touchPauseEnabled: Boolean = true,
    val glowingEdgeEnabled: Boolean = true,
    val liveBrainPillEnabled: Boolean = true,
    val tapRippleEnabled: Boolean = true,
    val floatingMicOrbEnabled: Boolean = false,
    val volumeDoublePressStop: Boolean = true,
    val wakeWordEnabled: Boolean = true,
    val voiceRepliesEnabled: Boolean = true,
    val privacyShieldEnabled: Boolean = true
)
