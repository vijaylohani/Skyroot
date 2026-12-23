package com.example.ai

import com.example.data.AppSkillEntity
import com.example.data.UserMemoryEntity
import com.example.model.AgentAction
import com.example.model.UiTreeSnapshot
import org.json.JSONArray

/**
 * Pure-JVM helpers for:
 * - Zero-LLM App-Skill / Macro Cache matching & serialization
 * - Personal User Memory top-K relevance ranking
 * - Cross-app working memory fact extraction (prices, URLs, short answers)
 */
object MemoryAndSkillMatcher {

    private val FILLER_WORDS = setOf(
        "the", "a", "an", "to", "for", "of", "in", "on", "me", "my", "please",
        "kar", "karo", "kr", "karde", "de", "do", "ko", "ki", "ka", "ke",
        "ab", "ye", "is", "aur", "and", "then", "fir", "phir"
    )

    private val PRICE_REGEX = Regex("""(?:₹|rs\.?|inr|\$)\s?\d[\d,]*(?:\.\d{1,2})?""", RegexOption.IGNORE_CASE)
    private val URL_REGEX = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    fun normalizeGoalPattern(goal: String): String {
        val cleaned = goal.trim().lowercase()
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() && it !in FILLER_WORDS }
        return cleaned.joinToString(" ").trim()
    }

    fun isReusableSkillGoal(goal: String): Boolean {
        val clean = goal.trim()
        if (clean.length < 5) return false
        val tokens = normalizeGoalPattern(clean).split(" ").filter { it.isNotBlank() }
        // Skip trivial 1-word follow-ups like "more" / "back" / "2 dabao"
        return tokens.size >= 2
    }

    fun serializeActionsToJson(actions: List<AgentAction>): String {
        val lines = actions
            .filter { it.action !in setOf("done", "milestone_done", "noop", "stuck", "wait") }
            .mapNotNull { act ->
                val raw = act.rawJson.trim()
                when {
                    raw.isNotBlank() && !raw.startsWith("{") -> raw
                    act.action == "open_app" && !act.appName.isNullOrBlank() -> "open \"${act.appName}\""
                    act.action == "find" && !act.targetQuery.isNullOrBlank() -> "find \"${act.targetQuery}\""
                    act.action == "find_or_scroll" && !act.targetQuery.isNullOrBlank() -> "find_or_scroll \"${act.targetQuery}\""
                    act.action == "type" && !act.text.isNullOrBlank() -> "type \"${act.text.replace("\"", "\\\"")}\""
                    act.action == "scroll" -> "scroll ${act.text ?: "down"}"
                    act.action == "enter" -> "enter"
                    act.action == "back" -> "back"
                    act.action == "home" -> "home"
                    else -> null
                }
            }
            .take(8)
        return runCatching {
            JSONArray(lines).toString()
        }.getOrElse {
            lines.joinToString(prefix = "[", postfix = "]") {
                "\"${it.replace("\\", "\\\\").replace("\"", "\\\"")}\""
            }
        }
    }

    fun deserializeActionsFromJson(json: String): List<AgentAction> {
        if (json.isBlank()) return emptyList()
        val rawLines = runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotBlank()) add(s)
                }
            }
        }.getOrElse {
            Regex("\"((?:\\\\\"|[^\"])*)\"")
                .findAll(json)
                .map { it.groupValues[1].replace("\\\"", "\"").replace("\\\\", "\\").trim() }
                .filter { it.isNotBlank() }
                .toList()
        }
        return rawLines.mapNotNull { FreefallDslParser.parseLine(it) }
    }

    fun findBestMatchingSkill(
        goal: String,
        skills: List<AppSkillEntity>,
        minOverlap: Double = 0.72
    ): AppSkillEntity? {
        if (skills.isEmpty()) return null
        val targetNorm = normalizeGoalPattern(goal)
        if (targetNorm.isBlank()) return null

        val exact = skills.firstOrNull { it.goalPattern == targetNorm }
        if (exact != null) return exact

        val targetTokens = targetNorm.split(" ").filter { it.isNotBlank() }.toSet()
        if (targetTokens.size < 2) return null

        var bestSkill: AppSkillEntity? = null
        var bestScore = 0.0
        for (skill in skills) {
            val candTokens = skill.goalPattern.split(" ").filter { it.isNotBlank() }.toSet()
            if (candTokens.isEmpty()) continue
            val inter = targetTokens.intersect(candTokens).size.toDouble()
            val union = targetTokens.union(candTokens).size.toDouble()
            val score = if (union > 0.0) inter / union else 0.0
            if (score >= minOverlap && score > bestScore) {
                bestScore = score
                bestSkill = skill
            }
        }
        return bestSkill
    }

    fun selectTopRelevantMemories(
        goal: String,
        memories: List<UserMemoryEntity>,
        topK: Int = 5
    ): List<UserMemoryEntity> {
        if (memories.isEmpty()) return emptyList()
        val lowerGoal = goal.lowercase()
        val goalTokens = normalizeGoalPattern(goal).split(" ").filter { it.isNotBlank() }.toSet()

        return memories
            .map { mem ->
                val keyLower = mem.aliasKey.lowercase()
                val valLower = mem.resolvedValue.lowercase()
                var score = 0
                if (keyLower in lowerGoal) score += 10
                val keyTokens = keyLower.split(Regex("""\s+""")).filter { it.length >= 2 }
                score += keyTokens.count { it in goalTokens } * 3
                val valTokens = valLower.split(Regex("""\s+""")).filter { it.length >= 3 }
                score += valTokens.count { it in goalTokens }
                mem to score
            }
            .sortedWith(compareByDescending<Pair<UserMemoryEntity, Int>> { it.second }.thenByDescending { it.first.updatedAtMs })
            .take(topK)
            .map { it.first }
    }

    fun formatUserMemoryPromptBlock(memories: List<UserMemoryEntity>): String {
        if (memories.isEmpty()) return ""
        return buildString {
            append("USER_MEMORY:\n")
            memories.forEach { m ->
                append("- [${m.category}] \"${m.aliasKey}\" -> \"${m.resolvedValue}\"\n")
            }
        }.trimEnd()
    }

    fun extractFactFromSnapshot(goal: String, snapshot: UiTreeSnapshot?): String {
        if (snapshot == null || snapshot.nodes.isEmpty()) return ""
        if (PrivacyGuard.isSensitiveBankingApp(snapshot.packageName)) return ""
        val g = goal.lowercase()
        val allText = snapshot.nodes
            .filterNot { PrivacyGuard.isPasswordOrSecretNode(it) }
            .map { it.bestLabel().trim() }
            .filter { it.length in 2..80 }

        val prefersPrice = listOf("price", "cost", "rate", "rupee", "rs", "cover", "buy", "flipkart", "amazon", "check", "kitne").any { it in g }
        val priceHit = allText.firstNotNullOfOrNull { PRICE_REGEX.find(it)?.value }
        if (prefersPrice && priceHit != null) {
            val title = allText.firstOrNull { it.length in 10..60 && !it.startsWith("#") && !PRICE_REGEX.containsMatchIn(it) }
            return if (title != null) "$title · $priceHit" else priceHit
        }

        val urlHit = allText.firstNotNullOfOrNull { URL_REGEX.find(it)?.value }
        if (urlHit != null) return urlHit.take(90)

        return priceHit ?: ""
    }
}
