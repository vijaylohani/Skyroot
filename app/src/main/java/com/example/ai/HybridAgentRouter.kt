package com.example.ai

import android.graphics.Bitmap
import com.example.model.AgentAction
import com.example.model.AgentSettings
import com.example.model.BrainSource
import com.example.model.RoutingMode
import com.example.model.UiTreeSnapshot

data class RoutedStreamPlan(
    val actions: List<AgentAction>,
    val brainSource: BrainSource,
    val inferenceMs: Long,
    val routerNote: String,
    val usedVisionFallback: Boolean
)

class HybridAgentRouter(
    private val localClient: LocalLlamaClient,
    private val cloudClient: CloudAiClient
) {
    private val simpleVerbHints = listOf(
        "scroll", "back", "home", "open ", "launch ", "tap ", "click ", "swipe"
    )

    suspend fun routeAndStream(
        settings: AgentSettings,
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>,
        localReachable: Boolean,
        milestoneContext: String = "",
        sessionContext: String = "",
        userMemoryContext: String = "",
        sameScreenCycles: Int = 0,
        capture540pFallback: suspend () -> Bitmap?,
        onStreamingAction: suspend (BrainSource, AgentAction) -> Unit
    ): RoutedStreamPlan {
        // 0. Zero-Quota Deterministic Fast-Path for unambiguous local OS commands
        val fastActions = tryDeterministicFastPlan(goal)
        if (fastActions != null) {
            val t0 = System.currentTimeMillis()
            for (act in fastActions) {
                onStreamingAction(BrainSource.LOCAL, act)
            }
            val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            return RoutedStreamPlan(
                actions = fastActions,
                brainSource = BrainSource.LOCAL,
                inferenceMs = elapsed,
                routerNote = "Zero-quota fast action (${elapsed}ms)",
                usedVisionFallback = false
            )
        }

        val cloudSafeSnapshot = if (settings.privacyShieldEnabled) {
            PrivacyGuard.sanitizeForCloud(snapshot)
        } else {
            snapshot
        }
        val combinedSessionCtx = listOf(userMemoryContext, sessionContext)
            .filter { it.isNotBlank() }
            .joinToString("\n")

        // 1. Smart Vision Trigger (empty XML, sparse/unlabeled Flutter/Instagram/WebView, or stuck same screen)
        val wantsVision = settings.xmlFirstVisionSecond &&
            shouldTriggerVisionFallback(cloudSafeSnapshot, sameScreenCycles) &&
            !(settings.privacyShieldEnabled && PrivacyGuard.shouldBlockVisionScreenshot(snapshot))

        if (wantsVision) {
            val bitmap = capture540pFallback()
            if (bitmap != null) {
                val res = cloudClient.streamPlan(
                    settings = settings,
                    goal = goal,
                    snapshot = cloudSafeSnapshot,
                    recentHistory = recentHistory,
                    visionBitmap = bitmap,
                    milestoneContext = milestoneContext,
                    sessionContext = combinedSessionCtx,
                    onActionLine = { act -> onStreamingAction(BrainSource.VISION, act) }
                )
                return RoutedStreamPlan(
                    actions = res.actions,
                    brainSource = BrainSource.VISION,
                    inferenceMs = res.latencyMs,
                    routerNote = "Smart Vision 540p (${res.modelUsed}, ${res.latencyMs}ms)",
                    usedVisionFallback = true
                )
            }
        }

        // 2. Local Tiny LLM for quick single-step / offline routing
        val shouldTryLocal = when (settings.routingMode) {
            RoutingMode.CLOUD_ONLY -> false
            RoutingMode.LOCAL_FIRST -> localReachable
            RoutingMode.HYBRID_AUTO -> localReachable && isLocalFriendlyStep(goal, snapshot, recentHistory)
        }

        if (shouldTryLocal) {
            val localRes = localClient.decideAction(
                serverUrl = settings.localServerUrl,
                modelName = settings.localPreset.displayName,
                goal = goal,
                snapshot = snapshot,
                recentHistory = recentHistory
            )
            val act = localRes.action
            if (act != null && act.action != "escalate_cloud" && act.confidence >= 0.65) {
                onStreamingAction(BrainSource.LOCAL, act)
                return RoutedStreamPlan(
                    actions = listOf(act),
                    brainSource = BrainSource.LOCAL,
                    inferenceMs = localRes.latencyMs,
                    routerNote = "${settings.localPreset.displayName} (${localRes.latencyMs}ms)",
                    usedVisionFallback = false
                )
            }
        }

        // 3. Streaming Cloud Planner (line-by-line execution!)
        val cloudRes = cloudClient.streamPlan(
            settings = settings,
            goal = goal,
            snapshot = cloudSafeSnapshot,
            recentHistory = recentHistory,
            visionBitmap = null,
            milestoneContext = milestoneContext,
            sessionContext = combinedSessionCtx,
            onActionLine = { act -> onStreamingAction(BrainSource.CLOUD, act) }
        )
        val note = if (shouldTryLocal) {
            "Local escalated -> ${cloudRes.modelUsed} stream (${cloudRes.latencyMs}ms)"
        } else {
            "${cloudRes.modelUsed} streaming (${cloudRes.latencyMs}ms)"
        }
        return RoutedStreamPlan(
            actions = cloudRes.actions,
            brainSource = BrainSource.CLOUD,
            inferenceMs = cloudRes.latencyMs,
            routerNote = note,
            usedVisionFallback = false
        )
    }

    private fun isLocalFriendlyStep(
        goal: String,
        snapshot: UiTreeSnapshot,
        recentHistory: List<String>
    ): Boolean {
        val lower = goal.lowercase()
        val hasSimpleVerb = simpleVerbHints.any { it in lower }
        val compactScreen = snapshot.nodes.size <= 45
        return (hasSimpleVerb || recentHistory.size < 2) && compactScreen
    }

    companion object {
        fun countLabeledInteractiveNodes(snapshot: UiTreeSnapshot): Int =
            snapshot.nodes.count { node ->
                (node.clickable || node.editable) &&
                    (node.text.isNotBlank() || node.contentDesc.isNotBlank())
            }

        /**
         * Smart Vision Fallback: triggers on empty trees, sparse/unlabeled Flutter/Instagram/WebView
         * screens (<3 labeled interactive controls), or when the UI has been stuck unchanged for >=1 cycle.
         */
        fun shouldTriggerVisionFallback(snapshot: UiTreeSnapshot, sameScreenCycles: Int): Boolean {
            if (snapshot.packageName == "transitioning_window" || snapshot.packageName == "no_a11y_bridge") {
                return false
            }
            if (snapshot.nodes.isEmpty()) return true
            if (countLabeledInteractiveNodes(snapshot) < 3) return true
            return sameScreenCycles >= 1
        }

        private val multiStepTokens = setOf(
            "and", "or", "aur", "then", "fir", "phir", "usme", "usmein", "mein", "me",
            "pe", "par", "desktop", "site", "search", "play", "scroll", "swipe", "check",
            "tap", "click", "type", "song", "gaana", "video", "chalo", "chalao",
            "bajao", "bajaao", "bajaane", "but", "with", "for", "find", "summarize", "read"
        )

        private val scrollDownPhrases = setOf(
            "scroll down", "go down", "swipe down", "neeche", "niche",
            "neeche scroll", "neeche scroll karo", "scroll neeche", "down"
        )

        private val scrollUpPhrases = setOf(
            "scroll up", "go up", "swipe up", "upar", "oopar",
            "upar scroll", "upar scroll karo", "scroll upar", "up"
        )

        private val backPhrases = setOf(
            "back", "go back", "wapas", "waapas", "peeche", "piche", "back karo", "go back please"
        )

        private val homePhrases = setOf(
            "home", "go home", "home screen", "go to home", "home jaao", "home jao"
        )

        private val trailingPoliteness = setOf("please", "karo", "kr", "kar", "app")

        fun extractSimpleAppLaunchTarget(goal: String): String? {
            val rawTokens = goal.trim()
                .split(Regex("[\\s,]+"))
                .map { it.trim('.', '!', '?') }
                .filter { it.isNotBlank() }
            if (rawTokens.isEmpty() || rawTokens.size > 4) return null

            val lowerTokens = rawTokens.map { it.lowercase() }
            if (lowerTokens.any { it in multiStepTokens }) return null

            if (lowerTokens == listOf("settings")) return "Settings"

            // Trim trailing politeness ("please", "karo", "kr", "kar", "app") while preserving app name words
            var endIdx = rawTokens.size
            while (endIdx > 1 && lowerTokens[endIdx - 1] in trailingPoliteness) {
                // Keep "app" if stripping it would leave only a verb ("open app")
                if (endIdx == 2 && lowerTokens[0] in setOf("open", "launch", "start")) break
                endIdx--
            }
            val cleanedRaw = rawTokens.subList(0, endIdx)
            val cleanedLower = lowerTokens.subList(0, endIdx)

            return when {
                cleanedRaw.size in 2..3 && cleanedLower[0] in setOf("open", "launch", "start") ->
                    cleanedRaw.drop(1).joinToString(" ")
                cleanedRaw.size in 2..3 && cleanedLower.last() in setOf("kholo", "khol", "kholna", "open") ->
                    cleanedRaw.dropLast(1).joinToString(" ")
                else -> null
            }
        }

        fun tryDeterministicFastPlan(goal: String): List<AgentAction>? {
            val clean = goal.trim().trimEnd('.', '!', '?')
            if (clean.isBlank()) return null
            val lower = clean.lowercase()

            if (lower.startsWith("scroll down (follow-up:") || lower in scrollDownPhrases) {
                return listOf(
                    AgentAction(
                        action = "scroll",
                        text = "down",
                        reason = "Scroll down (zero-quota fast action)",
                        rawJson = "scroll down"
                    ),
                    AgentAction(
                        action = "done",
                        reason = "Scrolled down",
                        rawJson = "done \"Scrolled down\""
                    )
                )
            }

            if (lower.startsWith("scroll up (follow-up:") || lower in scrollUpPhrases) {
                return listOf(
                    AgentAction(
                        action = "scroll",
                        text = "up",
                        reason = "Scroll up (zero-quota fast action)",
                        rawJson = "scroll up"
                    ),
                    AgentAction(
                        action = "done",
                        reason = "Scrolled up",
                        rawJson = "done \"Scrolled up\""
                    )
                )
            }

            if (lower in backPhrases) {
                return listOf(
                    AgentAction(
                        action = "back",
                        reason = "Navigate back (zero-quota fast action)",
                        rawJson = "back"
                    ),
                    AgentAction(
                        action = "done",
                        reason = "Navigated back",
                        rawJson = "done \"Navigated back\""
                    )
                )
            }

            if (lower in homePhrases) {
                return listOf(
                    AgentAction(
                        action = "home",
                        reason = "Go Home (zero-quota fast action)",
                        rawJson = "home"
                    ),
                    AgentAction(
                        action = "done",
                        reason = "Went to Home screen",
                        rawJson = "done \"Went to Home screen\""
                    )
                )
            }

            val appTarget = extractSimpleAppLaunchTarget(clean)
            if (appTarget != null) {
                return listOf(
                    AgentAction(
                        action = "open_app",
                        appName = appTarget,
                        reason = "Open $appTarget (zero-quota fast action)",
                        rawJson = "open \"$appTarget\""
                    ),
                    AgentAction(
                        action = "done",
                        reason = "Opened $appTarget",
                        rawJson = "done \"Opened $appTarget\""
                    )
                )
            }

            return null
        }
    }
}
