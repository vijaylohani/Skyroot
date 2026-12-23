package com.example.ai

import com.example.model.NumberedBadgeOverlay
import com.example.model.UiTreeSnapshot

/**
 * Detects duplicate interactive labels on screen (e.g., 3 identical "Add to Cart" buttons)
 * and maps voice commands like "show numbers" or "2 dabao" / "tap 2" / "doosra" directly
 * to exact screen coordinates with zero LLM round-trips.
 */
object NumberedBadgeHelper {

    private val SHOW_NUMBERS_PHRASES = setOf(
        "show numbers", "show number", "number dikhao", "numbers dikhao",
        "show badges", "label screen", "number on"
    )

    private val CLEAR_NUMBERS_PHRASES = setOf(
        "hide numbers", "clear numbers", "number hatao", "numbers hatao", "hide badges"
    )

    private val ORDINAL_MAP = mapOf(
        "1" to 1, "one" to 1, "first" to 1, "pehla" to 1, "pehle" to 1, "ek" to 1,
        "2" to 2, "two" to 2, "second" to 2, "doosra" to 2, "dusra" to 2, "do" to 2,
        "3" to 3, "three" to 3, "third" to 3, "teesra" to 3, "tisra" to 3, "teen" to 3,
        "4" to 4, "four" to 4, "fourth" to 4, "chautha" to 4, "chaar" to 4,
        "5" to 5, "five" to 5, "fifth" to 5, "panchwa" to 5, "paanch" to 5,
        "6" to 6, "six" to 6, "sixth" to 6, "chhatha" to 6, "chhe" to 6
    )

    fun isShowNumbersRequest(goal: String): Boolean {
        val g = goal.trim().lowercase().trimEnd('.', '!', '?')
        return g in SHOW_NUMBERS_PHRASES
    }

    fun isClearNumbersRequest(goal: String): Boolean {
        val g = goal.trim().lowercase().trimEnd('.', '!', '?')
        return g in CLEAR_NUMBERS_PHRASES
    }

    /**
     * When [includeAllInteractive] is false (auto-ambiguity mode), only returns badges if
     * 2 or more clickable elements share the exact same visible label (e.g. 3 "Add to Cart").
     */
    fun buildBadgesForSnapshot(
        snapshot: UiTreeSnapshot,
        includeAllInteractive: Boolean,
        maxBadges: Int = 9
    ): List<NumberedBadgeOverlay> {
        val candidates = snapshot.nodes.filter {
            it.clickable && !it.isPassword && (it.text.isNotBlank() || it.contentDesc.isNotBlank())
        }
        if (candidates.isEmpty()) return emptyList()

        val targetNodes = if (includeAllInteractive) {
            candidates.take(maxBadges)
        } else {
            val grouped = candidates
                .groupBy { it.bestLabel().trim().lowercase() }
                .filter { (lbl, list) -> lbl.length >= 2 && list.size >= 2 }
            val biggestGroup = grouped.values.maxByOrNull { it.size }.orEmpty()
            biggestGroup
                .sortedWith(compareBy({ it.top / 40 }, { it.left }))
                .take(maxBadges)
        }

        return targetNodes.mapIndexed { idx, node ->
            NumberedBadgeOverlay(
                number = idx + 1,
                left = node.left,
                top = node.top,
                right = node.right,
                bottom = node.bottom,
                centerX = node.centerX,
                centerY = node.centerY,
                label = node.bestLabel()
            )
        }
    }

    fun resolveNumberedBadgeChoice(
        goal: String,
        activeBadges: List<NumberedBadgeOverlay>
    ): NumberedBadgeOverlay? {
        if (activeBadges.isEmpty()) return null
        val clean = goal.trim().lowercase().trimEnd('.', '!', '?')
        val actionHint = listOf("dabao", "daba", "tap", "click", "press", "select", "open", "wala", "number", "no")
        val tokens = clean.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (tokens.isEmpty() || tokens.size > 4) return null

        val number = tokens.firstNotNullOfOrNull { ORDINAL_MAP[it] } ?: return null
        val isPureNumberCommand = tokens.size == 1 || tokens.any { it in actionHint }
        if (!isPureNumberCommand) return null

        return activeBadges.firstOrNull { it.number == number }
    }
}
