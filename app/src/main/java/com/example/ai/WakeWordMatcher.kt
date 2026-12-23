package com.example.ai

/**
 * Matches wake-word phrases ("Oye Chhotu" / "Chhotu" and common STT phonetic spellings)
 * and extracts any inline command spoken in the same breath.
 */
object WakeWordMatcher {

    private val WAKE_PATTERNS = listOf(
        Regex("""^(?:hey|oye|oy|oi|hi|hello)?\s*,?\s*ch+h?[ou]t+[uo]u?\b[\s,.:;-]*""", RegexOption.IGNORE_CASE),
        Regex("""\b(?:oye|oy|oi)\s+ch+h?[ou]t+[uo]u?\b[\s,.:;-]*""", RegexOption.IGNORE_CASE),
        Regex("""\bchhotu\b[\s,.:;-]*""", RegexOption.IGNORE_CASE),
        Regex("""\bchotu\b[\s,.:;-]*""", RegexOption.IGNORE_CASE)
    )

    data class WakeDetection(
        val detected: Boolean,
        val commandAfterWake: String
    )

    fun inspect(transcript: String): WakeDetection {
        val raw = transcript.trim()
        if (raw.isEmpty()) return WakeDetection(false, "")
        for (pattern in WAKE_PATTERNS) {
            val match = pattern.find(raw)
            if (match != null) {
                val remainder = raw.substring(match.range.last + 1).trim()
                return WakeDetection(detected = true, commandAfterWake = remainder)
            }
        }
        return WakeDetection(false, "")
    }
}
