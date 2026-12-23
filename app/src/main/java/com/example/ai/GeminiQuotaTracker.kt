package com.example.ai

import com.example.model.GeminiModelTier
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks per-model Gemini free-tier quota cooldowns so CloudAiClient, SpokenIntentClassifier,
 * and TaskMilestonePlanner skip already-exhausted models and cascade cleanly across all 3 tiers:
 * gemini-3.5-flash-lite -> gemini-3.8-flash -> gemini-4-hydrogen.
 */
object GeminiQuotaTracker {

    private const val QUOTA_COOLDOWN_MS = 15 * 60 * 1000L // 15 minutes cooldown per exhausted model
    private val exhaustedUntilMs = ConcurrentHashMap<GeminiModelTier, Long>()

    fun thinkingLevelFor(tier: GeminiModelTier): ThinkingLevel = when (tier) {
        GeminiModelTier.FLASH_LITE -> ThinkingLevel.MINIMAL
        GeminiModelTier.FLASH, GeminiModelTier.HYDROGEN -> ThinkingLevel.LOW
    }

    fun isQuotaError(t: Throwable): Boolean {
        if (t is QuotaExceededException) return true
        val msg = generateSequence(t) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return "quota" in msg ||
            "resource_exhausted" in msg ||
            "resource exhausted" in msg ||
            "rate limit" in msg ||
            "too many requests" in msg ||
            Regex("\\b429\\b").containsMatchIn(msg)
    }

    fun isTransientOrQuotaError(t: Throwable): Boolean {
        if (t is RequestTimeoutException || isQuotaError(t)) return true
        val msg = generateSequence(t) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        if ("app check" in msg || Regex("\\b(?:400|401|403)\\b").containsMatchIn(msg)) return false
        if (t is ServerException) {
            return Regex("\\b(?:429|503|504)\\b").containsMatchIn(msg) ||
                "unavailable" in msg ||
                "overloaded" in msg ||
                "high demand" in msg ||
                "deadline exceeded" in msg
        }
        return false
    }

    fun markQuotaExhausted(tier: GeminiModelTier, nowMs: Long = System.currentTimeMillis()) {
        exhaustedUntilMs[tier] = nowMs + QUOTA_COOLDOWN_MS
    }

    fun isInCooldown(tier: GeminiModelTier, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = exhaustedUntilMs[tier] ?: return false
        if (nowMs >= until) {
            exhaustedUntilMs.remove(tier)
            return false
        }
        return true
    }

    fun hasAnyAvailableTier(nowMs: Long = System.currentTimeMillis()): Boolean =
        GeminiModelTier.entries.any { !isInCooldown(it, nowMs) }

    fun orderedTiers(
        preferred: GeminiModelTier = GeminiModelTier.FLASH_LITE,
        nowMs: Long = System.currentTimeMillis()
    ): List<GeminiModelTier> {
        val all = buildList {
            add(preferred)
            GeminiModelTier.entries.forEach { if (it != preferred) add(it) }
        }
        val healthy = all.filter { !isInCooldown(it, nowMs) }
        // If all 3 tiers are in cooldown, still allow one probe on preferred/non-lite just in case reset occurred.
        return healthy.ifEmpty { all }
    }

    fun clearForTests() {
        exhaustedUntilMs.clear()
    }
}
