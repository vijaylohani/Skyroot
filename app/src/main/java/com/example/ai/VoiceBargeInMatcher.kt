package com.example.ai

enum class BargeInAction {
    STOP,
    CORRECTION
}

/**
 * Matches spoken barge-in interruptions while the agent is actively executing tasks.
 */
object VoiceBargeInMatcher {

    private val STOP_PHRASES = listOf(
        "ruk ja", "ruk jao", "ruko", "ruk", "stop", "band karo", "band kar",
        "cancel", "chhodo", "chhod do", "abort", "pause", "bas karo", "bas"
    )

    private val CORRECTION_PHRASES = listOf(
        "nahi", "galat", "doosra", "dusra", "dusre", "doosre", "wrong", "wait", "actually"
    )

    fun matchBargeIn(transcript: String): BargeInAction? {
        val clean = transcript.trim().lowercase().replace(Regex("""[^\p{L}\p{N}\s]"""), " ").trim()
        if (clean.isBlank()) return null
        val padded = " $clean "
        if (STOP_PHRASES.any { " $it " in padded || clean == it }) {
            return BargeInAction.STOP
        }
        if (CORRECTION_PHRASES.any { " $it " in padded }) {
            return BargeInAction.CORRECTION
        }
        return null
    }
}
