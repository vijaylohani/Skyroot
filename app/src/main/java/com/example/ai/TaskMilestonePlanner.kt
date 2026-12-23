package com.example.ai

import android.util.Log
import com.example.model.GeminiModelTier
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "TaskMilestonePlanner"

/**
 * Breaks long or multi-step user goals (in Hindi, Hinglish, or English) into small,
 * sequential verifiable milestones so the execution loop solves one concrete stage at a time.
 */
object TaskMilestonePlanner {

    private val schema = Schema.obj(
        properties = mapOf(
            "milestones" to Schema.array(
                items = Schema.string(description = "One concrete, short sequential subtask (3-10 words)"),
                description = "2 to 5 ordered milestones to complete the full task reliably"
            )
        )
    )

    private val systemPrompt = content {
        text(
            """
            You decompose an Android phone automation goal (English, Hindi, or Hinglish) into 2 to 5 crisp, sequential UI milestones.
            Each milestone must represent ONE verifiable stage on screen so an Android UI agent can complete them in order.
            Examples:
            Goal: "Chrome kholo desktop site enable karo YouTube kholo aur chaiya chaiya song bajao"
            -> ["Open Chrome browser", "Enable Desktop site in Chrome menu", "Open YouTube and search Chaiya Chaiya", "Tap song result and verify playback started"]

            Goal: "Gemini ko open karo aur usmein search karo mere last mein jo maine notebook banaa rakhi hai usmein mere ko notes hai ya nahin"
            -> ["Open Gemini app", "Open Notebooks or recent history menu", "Open the latest notebook and verify if notes exist"]

            Goal: "Flipkart pe phone ka cover check kar"
            -> ["Open Flipkart (or browser site)", "Search for phone cover", "Open results and verify listings visible"]

            Keep each milestone short, concrete, and in English. Output JSON matching the schema.
            """.trimIndent()
        )
    }

    private fun buildPlannerModel(tier: GeminiModelTier): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = tier.modelId,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = schema
                maxOutputTokens = 512
                thinkingConfig = thinkingConfig {
                    thinkingLevel = GeminiQuotaTracker.thinkingLevelFor(tier)
                }
            },
            systemInstruction = systemPrompt
        )

    private val flashLitePlanner by lazy { buildPlannerModel(GeminiModelTier.FLASH_LITE) }
    private val flashPlanner by lazy { buildPlannerModel(GeminiModelTier.FLASH) }
    private val hydrogenPlanner by lazy { buildPlannerModel(GeminiModelTier.HYDROGEN) }

    private fun plannerFor(tier: GeminiModelTier): GenerativeModel = when (tier) {
        GeminiModelTier.FLASH_LITE -> flashLitePlanner
        GeminiModelTier.FLASH -> flashPlanner
        GeminiModelTier.HYDROGEN -> hydrogenPlanner
    }

    private val multiStepConnectors = listOf(
        " and ", " aur ", " or ", " then ", " fir ", " phir ",
        " usme ", " usmein ", " mein ", " me ", " pe ", " par ",
        " desktop", " search", " play", " bajao", " chala", " chalao",
        " check", " verify", " enable", " send", " summarize", ","
    )

    fun shouldDecompose(goal: String): Boolean {
        val clean = goal.trim()
        val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size <= 2) return false
        if (words.size >= 5) return true
        val lower = " ${clean.lowercase()} "
        return multiStepConnectors.any { it in lower }
    }

    suspend fun planMilestones(goal: String, allowCloud: Boolean): List<String> {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return emptyList()
        if (!shouldDecompose(cleanGoal)) return listOf(cleanGoal)

        if (allowCloud && GeminiQuotaTracker.hasAnyAvailableTier()) {
            for (tier in GeminiQuotaTracker.orderedTiers(GeminiModelTier.FLASH_LITE)) {
                try {
                    val raw = withTimeout(6_500L) {
                        val buf = StringBuilder()
                        plannerFor(tier).generateContentStream(
                            content { text("Goal: \"$cleanGoal\"\nBreak into ordered Android UI milestones.") }
                        ).collect { chunk ->
                            buf.append(chunk.text.orEmpty())
                        }
                        buf.toString()
                    }
                    val parsed = parseMilestonesJson(raw)
                    if (parsed.size >= 2) {
                        return parsed.take(5)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    if (GeminiQuotaTracker.isQuotaError(e)) {
                        GeminiQuotaTracker.markQuotaExhausted(tier)
                    }
                    Log.w(TAG, "Milestone decomposition fallback from ${tier.modelId}: ${e.message}")
                    if (!GeminiQuotaTracker.isTransientOrQuotaError(e)) break
                }
            }
        }

        return splitDeterministically(cleanGoal)
    }

    fun parseMilestonesJson(rawJson: String): List<String> {
        if (rawJson.isBlank()) return emptyList()
        val trimmed = rawJson.trim()
        val jsonCandidate = if (trimmed.startsWith("{")) {
            trimmed
        } else {
            val s = trimmed.indexOf('{')
            val e = trimmed.lastIndexOf('}')
            if (s != -1 && e > s) trimmed.substring(s, e + 1) else trimmed
        }
        val orgResult = runCatching {
            val obj = JSONObject(jsonCandidate)
            val arr = obj.optJSONArray("milestones") ?: return emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val step = arr.optString(i, "").trim()
                    if (step.isNotBlank()) add(step)
                }
            }
        }
        if (orgResult.isSuccess) return orgResult.getOrDefault(emptyList())

        // Pure-Kotlin fallback for JVM unit tests where android.jar stubs org.json.JSONObject
        val arrMatch = Regex("\"milestones\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
            .find(jsonCandidate) ?: return emptyList()
        return Regex("\"((?:\\\\\"|[^\"])*)\"")
            .findAll(arrMatch.groupValues[1])
            .map { it.groupValues[1].replace("\\\"", "\"").trim() }
            .filter { it.isNotBlank() }
            .toList()
    }

    fun splitDeterministically(goal: String): List<String> {
        val clean = goal.trim()
        if (clean.isEmpty()) return emptyList()
        val clauses = clean
            .split(Regex("(?i)\\s*(?:,|\\band\\b|\\baur\\b|\\bthen\\b|\\bfir\\b|\\bphir\\b)\\s*"))
            .map { it.trim() }
            .filter { it.length >= 3 }
        if (clauses.size >= 2) {
            return clauses.take(5)
        }
        // Single-clause multi-step goal like "Flipkart pe phone ka cover check kar"
        val lower = clean.lowercase()
        val appHint = listOf("flipkart", "amazon", "youtube", "gemini", "chatgpt", "chrome", "settings", "whatsapp", "zomato", "myntra")
            .firstOrNull { it in lower }
        if (appHint != null) {
            val title = appHint.replaceFirstChar { it.uppercase() }
            return listOf(
                "Open $title",
                clean,
                "Verify final screen matches: $clean"
            )
        }
        return listOf(clean)
    }

    /**
     * Extracts the target app name from multi-step goals like "Flipkart pe X search kar"
     * or "Open YouTube and play chaiya chaiya" so we can launch the app in parallel while
     * milestone planning runs (saving 1.5–2s per task).
     */
    fun extractImmediateLaunchApp(goal: String): String? {
        val lower = " ${goal.trim().lowercase()} "
        val knownApps = listOf(
            "flipkart" to "Flipkart",
            "amazon" to "Amazon",
            "youtube" to "YouTube",
            "chrome" to "Chrome",
            "whatsapp" to "WhatsApp",
            "instagram" to "Instagram",
            "settings" to "Settings",
            "gemini" to "Gemini",
            "chatgpt" to "ChatGPT",
            "spotify" to "Spotify",
            "zomato" to "Zomato",
            "swiggy" to "Swiggy",
            "myntra" to "Myntra",
            "telegram" to "Telegram",
            "gmail" to "Gmail",
            "maps" to "Maps",
            "brave" to "Brave",
            "calculator" to "Calculator"
        )
        val firstMatch = knownApps
            .mapNotNull { (kw, label) ->
                val idx = lower.indexOf(" $kw ")
                val hit = if (idx >= 0) idx else lower.indexOf(kw)
                if (hit >= 0) hit to label else null
            }
            .minByOrNull { it.first }
        return firstMatch?.second
    }

    fun formatPromptContext(milestones: List<String>, activeIndex: Int): String {
        if (milestones.size <= 1) return ""
        val safeIdx = activeIndex.coerceIn(0, milestones.lastIndex)
        return buildString {
            append("MILESTONE_PROGRESS (${safeIdx + 1}/${milestones.size}):\n")
            milestones.forEachIndexed { idx, step ->
                val tag = when {
                    idx < safeIdx -> "[✓]"
                    idx == safeIdx -> "[>]"
                    else -> "[ ]"
                }
                val focus = if (idx == safeIdx) "  <-- CURRENT SUBTASK" else ""
                append("  $tag ${idx + 1}. $step$focus\n")
            }
        }.trimEnd()
    }
}
