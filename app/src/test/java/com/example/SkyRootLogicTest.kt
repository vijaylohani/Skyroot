package com.example

import com.example.agent.AgentExecutionEngine
import com.example.ai.BargeInAction
import com.example.ai.FreefallDslParser
import com.example.ai.GeminiQuotaTracker
import com.example.ai.HybridAgentRouter
import com.example.ai.MemoryAndSkillMatcher
import com.example.ai.NumberedBadgeHelper
import com.example.ai.PrivacyGuard
import com.example.ai.SafetyGate
import com.example.ai.SpokenIntentClassifier
import com.example.ai.TaskMilestonePlanner
import com.example.ai.VoiceBargeInMatcher
import com.example.ai.WakeWordMatcher
import com.example.data.AppSkillEntity
import com.example.data.UserMemoryEntity
import com.example.model.AgentAction
import com.example.model.GeminiModelTier
import com.example.model.UiNode
import com.example.model.UiTreeSnapshot
import com.example.service.HudOverlayBus
import com.example.service.TopCircleMode
import com.google.firebase.ai.type.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyRootLogicTest {

    @Test
    fun parsesFreefallStreamingDslCommands() {
        val openAct = FreefallDslParser.parseLine("open \"Settings\"")
        assertEquals("open_app", openAct?.action)
        assertEquals("Settings", openAct?.appName)

        val findAct = FreefallDslParser.parseLine("find \"Battery usage\"")
        assertEquals("find", findAct?.action)
        assertEquals("Battery usage", findAct?.targetQuery)

        val tapAct = FreefallDslParser.parseLine("tap 540 1200")
        assertEquals("tap", tapAct?.action)
        assertEquals(540, tapAct?.x)
        assertEquals(1200, tapAct?.y)

        val swipeAct = FreefallDslParser.parseLine("swipe 540 1600 540 400")
        assertEquals("swipe", swipeAct?.action)
        assertEquals(400, swipeAct?.endY)

        val typeAct = FreefallDslParser.parseLine("type \"hello skyroot\"")
        assertEquals("type", typeAct?.action)
        assertEquals("hello skyroot", typeAct?.text)

        val scrollAct = FreefallDslParser.parseLine("scroll down")
        assertEquals("scroll", scrollAct?.action)
        assertEquals("down", scrollAct?.text)

        val enterAct = FreefallDslParser.parseLine("enter")
        assertEquals("enter", enterAct?.action)

        val milestoneAct = FreefallDslParser.parseLine("milestone_done \"Opened Gemini history\"")
        assertEquals("milestone_done", milestoneAct?.action)
        assertEquals("Opened Gemini history", milestoneAct?.reason)

        val noopAct = FreefallDslParser.parseLine("noop \"Vijay not visible on current screen\"")
        assertEquals("noop", noopAct?.action)
        assertEquals("Vijay not visible on current screen", noopAct?.reason)

        val stuckAct = FreefallDslParser.parseLine("stuck \"YouTube 400 error\"")
        assertEquals("stuck", stuckAct?.action)
        assertEquals("YouTube 400 error", stuckAct?.reason)

        val doneAct = FreefallDslParser.parseLine("done \"Checked battery\"")
        assertEquals("done", doneAct?.action)
        assertEquals("Checked battery", doneAct?.reason)
    }

    @Test
    fun safetyGateFlagsRiskyActionsAndAllowsSafeOnes() {
        val snap = UiTreeSnapshot(
            packageName = "com.example.bank",
            nodes = listOf(
                UiNode(1, "Pay Now", "", "", "Button", 100, 900, 400, 1000, 250, 950, true, false, false, "[100,900][400,1000]"),
                UiNode(2, "Settings", "", "", "Button", 100, 200, 400, 300, 250, 250, true, false, false, "[100,200][400,300]")
            ),
            source = "Test",
            captureMs = 5L,
            screenWidth = 1080,
            screenHeight = 2400
        )

        val risky = SafetyGate.evaluateRisk(AgentAction(action = "tap", x = 250, y = 950, reason = "Tap Pay Now"), snap)
        assertNotNull(risky)

        val safe = SafetyGate.evaluateRisk(AgentAction(action = "tap", x = 250, y = 250, reason = "Open Settings"), snap)
        assertNull(safe)
        assertTrue(snap.findBestMatch("pay")?.centerY == 950)
    }

    @Test
    fun matchesOyeChhotuAndChhotuWakePhrases() {
        val wakeOnly = WakeWordMatcher.inspect("Oye Chhotu")
        assertTrue(wakeOnly.detected)
        assertEquals("", wakeOnly.commandAfterWake)

        val inlineOneBreath = WakeWordMatcher.inspect("Oye chotu open YouTube and play chaiya chaiya")
        assertTrue(inlineOneBreath.detected)
        assertEquals("open YouTube and play chaiya chaiya", inlineOneBreath.commandAfterWake)

        val shortChhotu = WakeWordMatcher.inspect("chhotu, open settings")
        assertTrue(shortChhotu.detected)
        assertEquals("open settings", shortChhotu.commandAfterWake)

        val unrelated = WakeWordMatcher.inspect("hey google open maps")
        assertFalse(unrelated.detected)
    }

    @Test
    fun findsUnlabeledSendArrowNextToChatGptComposer() {
        val snap = UiTreeSnapshot(
            packageName = "com.openai.chatgpt",
            nodes = listOf(
                UiNode(1, "Seeta ke bachcho ka naam", "", "", "EditText", 60, 1280, 1000, 1380, 530, 1330, true, true, false, "[60,1280][1000,1380]"),
                UiNode(2, "", "Voice input", "", "Button", 810, 1390, 900, 1470, 855, 1430, true, false, false, "[810,1390][900,1470]"),
                UiNode(3, "", "", "", "Button", 920, 1390, 1010, 1470, 965, 1430, true, false, false, "[920,1390][1010,1470]")
            ),
            source = "Test",
            captureMs = 4L,
            screenWidth = 1080,
            screenHeight = 2400
        )
        val sendBtn = AgentExecutionEngine.findChatSendButton(snap, 2400)
        assertNotNull(sendBtn)
        assertEquals(3, sendBtn?.id)
    }

    @Test
    fun executesAllSpeechDirectlyWithoutPersonalGuardrailAndBreaksMilestones() {
        // Guardrail removed: any spoken speech runs directly without dropping phrases
        val casualPhrase = SpokenIntentClassifier.classifyTextHeuristic("battery status check kar aur wifi band kar")
        assertTrue(casualPhrase.isCommandForPhone)

        val flipkartCmd = SpokenIntentClassifier.classifyTextHeuristic("flipkart pe phone ka cover check kr")
        assertTrue(flipkartCmd.isCommandForPhone)

        val emptyInput = SpokenIntentClassifier.classifyTextHeuristic("   ")
        assertFalse(emptyInput.isCommandForPhone)

        val parsedSpeech = SpokenIntentClassifier.parseClassificationJson(
            """{"transcript":"Oye Chhotu Gemini kholo","hasSpeech":true,"command":"Gemini kholo","reason":"speech"}"""
        )
        assertTrue(parsedSpeech.isCommandForPhone)
        assertEquals("Gemini kholo", parsedSpeech.command)

        val parsedSilence = SpokenIntentClassifier.parseClassificationJson(
            """{"transcript":"","hasSpeech":false,"command":"","reason":"silence"}"""
        )
        assertFalse(parsedSilence.isCommandForPhone)

        // Milestone decomposition & prompt formatting
        assertFalse(TaskMilestonePlanner.shouldDecompose("Open Settings"))
        assertFalse(TaskMilestonePlanner.shouldDecompose("more"))
        assertFalse(TaskMilestonePlanner.shouldDecompose("vijay"))
        assertTrue(TaskMilestonePlanner.shouldDecompose("Gemini ko open karo aur usmein search karo mere notebook notes"))

        val parsedMilestones = TaskMilestonePlanner.parseMilestonesJson(
            """{"milestones":["Open Gemini app","Open Notebooks history","Check latest notebook for notes"]}"""
        )
        assertEquals(3, parsedMilestones.size)

        val split = TaskMilestonePlanner.splitDeterministically("Chrome kholo aur desktop site enable karo aur YouTube bajao")
        assertEquals(3, split.size)
        val promptCtx = TaskMilestonePlanner.formatPromptContext(split, 1)
        assertTrue(promptCtx.contains("[✓] 1."))
        assertTrue(promptCtx.contains("[>] 2.") && promptCtx.contains("CURRENT SUBTASK"))
        assertTrue(promptCtx.contains("[ ] 3."))

        assertEquals("https://www.flipkart.com", AgentExecutionEngine.resolveWebFallbackUrl("Flipkart"))
        assertEquals("https://www.amazon.in", AgentExecutionEngine.resolveWebFallbackUrl("Amazon"))
        assertEquals("https://www.zomato.com", AgentExecutionEngine.resolveWebFallbackUrl("Zomato"))

        HudOverlayBus.setTopCircleMode(TopCircleMode.LISTENING)
        HudOverlayBus.toggleTopCircleMode()
        assertEquals(TopCircleMode.DIM_IDLE, HudOverlayBus.state.value.topCircleMode)
        HudOverlayBus.toggleTopCircleMode()
        assertEquals(TopCircleMode.LISTENING, HudOverlayBus.state.value.topCircleMode)
    }

    @Test
    fun geminiQuotaTrackerSkipsExhaustedTiersAcrossAllThreeModels() {
        GeminiQuotaTracker.clearForTests()
        try {
            val baseTime = 1_000_000L
            assertTrue(GeminiQuotaTracker.hasAnyAvailableTier(baseTime))
            assertEquals(
                listOf(GeminiModelTier.FLASH_LITE, GeminiModelTier.FLASH, GeminiModelTier.HYDROGEN),
                GeminiQuotaTracker.orderedTiers(GeminiModelTier.FLASH_LITE, baseTime)
            )
            assertEquals(ThinkingLevel.MINIMAL, GeminiQuotaTracker.thinkingLevelFor(GeminiModelTier.FLASH_LITE))
            assertEquals(ThinkingLevel.LOW, GeminiQuotaTracker.thinkingLevelFor(GeminiModelTier.FLASH))
            assertEquals(ThinkingLevel.LOW, GeminiQuotaTracker.thinkingLevelFor(GeminiModelTier.HYDROGEN))

            GeminiQuotaTracker.markQuotaExhausted(GeminiModelTier.FLASH_LITE, baseTime)
            assertTrue(GeminiQuotaTracker.isInCooldown(GeminiModelTier.FLASH_LITE, baseTime + 60_000L))
            assertEquals(
                listOf(GeminiModelTier.FLASH, GeminiModelTier.HYDROGEN),
                GeminiQuotaTracker.orderedTiers(GeminiModelTier.FLASH_LITE, baseTime + 60_000L)
            )

            GeminiQuotaTracker.markQuotaExhausted(GeminiModelTier.FLASH, baseTime)
            assertEquals(
                listOf(GeminiModelTier.HYDROGEN),
                GeminiQuotaTracker.orderedTiers(GeminiModelTier.FLASH_LITE, baseTime + 60_000L)
            )

            GeminiQuotaTracker.markQuotaExhausted(GeminiModelTier.HYDROGEN, baseTime)
            assertFalse(GeminiQuotaTracker.hasAnyAvailableTier(baseTime + 60_000L))

            // After 15m cooldown expires, all tiers recover cleanly
            val afterCooldown = baseTime + (16 * 60 * 1000L)
            assertTrue(GeminiQuotaTracker.hasAnyAvailableTier(afterCooldown))
            assertEquals(3, GeminiQuotaTracker.orderedTiers(GeminiModelTier.FLASH_LITE, afterCooldown).size)

            assertTrue(GeminiQuotaTracker.isQuotaError(IllegalStateException("429 RESOURCE_EXHAUSTED: Quota exceeded")))
            assertFalse(GeminiQuotaTracker.isQuotaError(IllegalStateException("403 App Check token is invalid")))
        } finally {
            GeminiQuotaTracker.clearForTests()
        }
    }

    @Test
    fun deterministicFastPlannerHandlesSimpleActionsWithZeroQuota() {
        val openSettings = HybridAgentRouter.tryDeterministicFastPlan("Open Settings")
        assertNotNull(openSettings)
        assertEquals("open_app", openSettings?.firstOrNull()?.action)
        assertEquals("Settings", openSettings?.firstOrNull()?.appName)

        val hinglishOpen = HybridAgentRouter.tryDeterministicFastPlan("WhatsApp kholo")
        assertNotNull(hinglishOpen)
        assertEquals("WhatsApp", hinglishOpen?.firstOrNull()?.appName)

        val scrollDown = HybridAgentRouter.tryDeterministicFastPlan("scroll down")
        assertEquals("scroll", scrollDown?.firstOrNull()?.action)
        assertEquals("down", scrollDown?.firstOrNull()?.text)

        val followUpScroll = HybridAgentRouter.tryDeterministicFastPlan("scroll down (follow-up: more)")
        assertEquals("scroll", followUpScroll?.firstOrNull()?.action)
        assertEquals("down", followUpScroll?.firstOrNull()?.text)

        val backPlan = HybridAgentRouter.tryDeterministicFastPlan("go back")
        assertEquals("back", backPlan?.firstOrNull()?.action)

        val homePlan = HybridAgentRouter.tryDeterministicFastPlan("home")
        assertEquals("home", homePlan?.firstOrNull()?.action)

        // Complex multi-step or context-dependent bare names must still route to LLM planner
        assertNull(HybridAgentRouter.tryDeterministicFastPlan("Open YouTube and play chaiya chaiya"))
        assertNull(HybridAgentRouter.tryDeterministicFastPlan("Open Settings and check battery usage"))
        assertNull(HybridAgentRouter.tryDeterministicFastPlan("Flipkart pe phone ka cover check kr"))
        assertNull(HybridAgentRouter.tryDeterministicFastPlan("vijay"))
    }

    @Test
    fun privacyGuardMasksSecretsAndBlocksBankingVision() {
        val bankSnap = UiTreeSnapshot(
            packageName = "com.phonepe.app",
            nodes = listOf(
                UiNode(1, "4321", "", "password_field", "EditText", 0, 0, 400, 100, 200, 50, true, true, false, "[0,0][400,100]", isPassword = true),
                UiNode(2, "OTP: 994422 for card 4111 2222 3333 4444", "", "", "TextView", 0, 120, 600, 200, 300, 160, false, false, false, "[0,120][600,200]")
            ),
            source = "Test",
            captureMs = 3L,
            screenWidth = 1080,
            screenHeight = 2400
        )
        assertTrue(PrivacyGuard.isSensitiveBankingApp(bankSnap.packageName))
        assertTrue(PrivacyGuard.shouldBlockVisionScreenshot(bankSnap))
        val sanitized = PrivacyGuard.sanitizeForCloud(bankSnap)
        assertEquals("[REDACTED_PASSWORD]", sanitized.nodes[0].text)
        assertFalse(sanitized.nodes[1].text.contains("994422"))
        assertFalse(sanitized.nodes[1].text.contains("4111 2222"))
    }

    @Test
    fun memoryAndSkillMatcherRoundTripsMatchesAndExtractsFacts() {
        val pattern = MemoryAndSkillMatcher.normalizeGoalPattern("YouTube pe Chaiya Chaiya play karo")
        val actions = listOf(
            AgentAction(action = "open_app", appName = "YouTube", rawJson = "open \"YouTube\""),
            AgentAction(action = "find_or_scroll", targetQuery = "Search", rawJson = "find_or_scroll \"Search\"")
        )
        val json = MemoryAndSkillMatcher.serializeActionsToJson(actions)
        val parsed = MemoryAndSkillMatcher.deserializeActionsFromJson(json)
        assertEquals(2, parsed.size)
        assertEquals("find_or_scroll", parsed[1].action)

        val skill = AppSkillEntity(
            id = 1L,
            goalPattern = pattern,
            rawGoalExample = "YouTube pe Chaiya Chaiya play karo",
            packageName = "com.google.android.youtube",
            actionSequenceJson = json
        )
        assertNotNull(MemoryAndSkillMatcher.findBestMatchingSkill("YouTube pe chaiya chaiya play kr", listOf(skill)))

        val memories = listOf(
            UserMemoryEntity(id = 1, aliasKey = "ammi", resolvedValue = "Mom", category = "CONTACT"),
            UserMemoryEntity(id = 2, aliasKey = "mera browser", resolvedValue = "Brave", category = "APP")
        )
        val ranked = MemoryAndSkillMatcher.selectTopRelevantMemories("Ammi ko message bhejo", memories, topK = 1)
        assertEquals("ammi", ranked.first().aliasKey)

        val productSnap = UiTreeSnapshot(
            packageName = "com.flipkart.android",
            nodes = listOf(
                UiNode(1, "Silicone Phone Cover Black", "", "", "TextView", 0, 0, 600, 80, 300, 40, false, false, false, "[0,0][600,80]"),
                UiNode(2, "₹299", "", "", "TextView", 0, 90, 200, 150, 100, 120, false, false, false, "[0,90][200,150]")
            ),
            source = "Test",
            captureMs = 4L,
            screenWidth = 1080,
            screenHeight = 2400
        )
        val fact = MemoryAndSkillMatcher.extractFactFromSnapshot("flipkart cover price check", productSnap)
        assertTrue(fact.contains("₹299"))
    }

    @Test
    fun numberedBadgesBargeInSmartVisionAndParallelLaunchWork() {
        val dupSnap = UiTreeSnapshot(
            packageName = "com.flipkart.android",
            nodes = listOf(
                UiNode(1, "Add to Cart", "", "", "Button", 10, 100, 300, 180, 155, 140, true, false, false, "[10,100][300,180]"),
                UiNode(2, "Add to Cart", "", "", "Button", 10, 400, 300, 480, 155, 440, true, false, false, "[10,400][300,480]"),
                UiNode(3, "Add to Cart", "", "", "Button", 10, 700, 300, 780, 155, 740, true, false, false, "[10,700][300,780]")
            ),
            source = "Test",
            captureMs = 2L,
            screenWidth = 1080,
            screenHeight = 2400
        )
        val badges = NumberedBadgeHelper.buildBadgesForSnapshot(dupSnap, includeAllInteractive = false)
        assertEquals(3, badges.size)
        assertEquals(440, NumberedBadgeHelper.resolveNumberedBadgeChoice("2 dabao", badges)?.centerY)
        assertEquals(440, NumberedBadgeHelper.resolveNumberedBadgeChoice("doosra", badges)?.centerY)
        assertEquals(140, NumberedBadgeHelper.resolveNumberedBadgeChoice("tap 1", badges)?.centerY)

        assertEquals(BargeInAction.STOP, VoiceBargeInMatcher.matchBargeIn("ruk ja"))
        assertEquals(BargeInAction.CORRECTION, VoiceBargeInMatcher.matchBargeIn("nahi doosra wala"))
        assertNull(VoiceBargeInMatcher.matchBargeIn("open youtube"))

        val emptySnap = dupSnap.copy(nodes = emptyList())
        val sparseSnap = dupSnap.copy(nodes = dupSnap.nodes.take(2))
        assertTrue(HybridAgentRouter.shouldTriggerVisionFallback(emptySnap, sameScreenCycles = 0))
        assertTrue(HybridAgentRouter.shouldTriggerVisionFallback(sparseSnap, sameScreenCycles = 0))
        assertFalse(HybridAgentRouter.shouldTriggerVisionFallback(dupSnap, sameScreenCycles = 0))
        assertTrue(HybridAgentRouter.shouldTriggerVisionFallback(dupSnap, sameScreenCycles = 1))

        val findOrScroll = FreefallDslParser.parseLine("find_or_scroll \"Battery usage\"")
        assertEquals("find_or_scroll", findOrScroll?.action)
        assertEquals("Battery usage", findOrScroll?.targetQuery)

        assertEquals("Flipkart", TaskMilestonePlanner.extractImmediateLaunchApp("Flipkart pe phone cover search kar"))
    }
}
