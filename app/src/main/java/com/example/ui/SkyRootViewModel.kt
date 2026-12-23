package com.example.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.agent.AgentExecutionEngine
import com.example.agent.ScreenChangeDetector
import com.example.ai.CloudAiClient
import com.example.ai.HybridAgentRouter
import com.example.ai.LocalLlamaClient
import com.example.ai.MemoryAndSkillMatcher
import com.example.ai.NumberedBadgeHelper
import com.example.ai.PrivacyGuard
import com.example.ai.SafetyGate
import com.example.ai.TaskMilestonePlanner
import com.example.data.AgentDatabase
import com.example.data.AgentRunEntity
import com.example.data.AgentStepEntity
import com.example.data.AppSkillEntity
import com.example.data.SettingsRepository
import com.example.data.TelemetryRepository
import com.example.data.UserMemoryEntity
import com.example.model.AgentAction
import com.example.model.AgentSettings
import com.example.model.AgentStepTrace
import com.example.model.BrainSource
import com.example.model.DiagnosticLogEntry
import com.example.model.ExecutionMode
import com.example.model.RoutingMode
import com.example.model.SystemHealth
import com.example.model.UiTreeSnapshot
import com.example.root.PersistentRootShell
import com.example.service.Earcon
import com.example.service.HudCommand
import com.example.service.HudOverlayBus
import com.example.service.SkyRootAccessibilityService
import com.example.service.SkyRootOverlayService
import com.example.service.VoiceFeedbackManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "SkyRootViewModel"

sealed interface AgentRunUiState {
    data object Idle : AgentRunUiState
    data class Running(
        val goal: String,
        val currentBrain: BrainSource,
        val routerNote: String,
        val steps: List<AgentStepTrace>
    ) : AgentRunUiState

    data class Completed(
        val goal: String,
        val summary: String,
        val steps: List<AgentStepTrace>
    ) : AgentRunUiState

    data class Error(
        val message: String,
        val steps: List<AgentStepTrace>
    ) : AgentRunUiState
}

data class PendingSafetyPrompt(
    val actionSummary: String,
    val warningReason: String,
    val decision: CompletableDeferred<Boolean>
)

class SkyRootViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepo = SettingsRepository(appContext)
    private val db = AgentDatabase.getInstance(appContext)
    private val telemetryRepo = TelemetryRepository(db.agentRunDao(), db.appSkillDao(), db.userMemoryDao())
    private val voiceFeedback = VoiceFeedbackManager(appContext)

    private val localClient = LocalLlamaClient()
    private val cloudClient = CloudAiClient()
    private val router = HybridAgentRouter(localClient, cloudClient)
    private val engine = AgentExecutionEngine(appContext)
    private val changeDetector = ScreenChangeDetector()

    val settings: StateFlow<AgentSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AgentSettings())

    val recentRuns: StateFlow<List<AgentRunEntity>> = telemetryRepo.recentRuns
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val savedSkills: StateFlow<List<AppSkillEntity>> = telemetryRepo.savedSkills
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val userMemories: StateFlow<List<UserMemoryEntity>> = telemetryRepo.userMemories
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _health = MutableStateFlow(SystemHealth())
    val health: StateFlow<SystemHealth> = _health.asStateFlow()

    private val _runState = MutableStateFlow<AgentRunUiState>(AgentRunUiState.Idle)
    val runState: StateFlow<AgentRunUiState> = _runState.asStateFlow()

    private val _liveTreePreview = MutableStateFlow<UiTreeSnapshot?>(null)
    val liveTreePreview: StateFlow<UiTreeSnapshot?> = _liveTreePreview.asStateFlow()

    private val _commandInput = MutableStateFlow("")
    val commandInput: StateFlow<String> = _commandInput.asStateFlow()

    private val _isListeningVoice = MutableStateFlow(false)
    val isListeningVoice: StateFlow<Boolean> = _isListeningVoice.asStateFlow()

    private val _diagnosticLogs = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val diagnosticLogs: StateFlow<List<DiagnosticLogEntry>> = _diagnosticLogs.asStateFlow()

    private val _pendingSafetyPrompt = MutableStateFlow<PendingSafetyPrompt?>(null)
    val pendingSafetyPrompt: StateFlow<PendingSafetyPrompt?> = _pendingSafetyPrompt.asStateFlow()

    private var activeAgentJob: Job? = null

    private data class TurnMemory(
        val goal: String,
        val packageName: String,
        val lastAction: String,
        val lastExtractedFact: String = "",
        val timestampMs: Long
    )

    private val memoryRetentionMs = 30 * 60_000L
    private val sessionMemory = ArrayDeque<TurnMemory>(8)

    private fun formatSessionContext(): String {
        val now = System.currentTimeMillis()
        val recent = sessionMemory.filter { now - it.timestampMs <= memoryRetentionMs }.takeLast(4)
        if (recent.isEmpty()) return ""
        val latestFact = recent.lastOrNull { it.lastExtractedFact.isNotBlank() }?.let { t ->
            "\nWORKING_FACT (from ${t.packageName}): ${t.lastExtractedFact}"
        }.orEmpty()
        return recent.joinToString("\n") { t ->
            "- In ${t.packageName.ifBlank { "screen" }}, user said \"${t.goal}\" -> ${t.lastAction}"
        } + latestFact
    }

    private fun resolveContextualGoal(rawGoal: String): String {
        val clean = rawGoal.trim()
        val lower = clean.lowercase()
        val followUps = setOf(
            "more", "aur", "thoda aur", "again", "do it again", "repeat",
            "continue", "next", "same", "ek aur", "ek aur baar"
        )
        if (lower in followUps) {
            val prev = sessionMemory.lastOrNull()
            if (prev != null && (System.currentTimeMillis() - prev.timestampMs) <= memoryRetentionMs) {
                val actLower = prev.lastAction.lowercase()
                return when {
                    "scroll down" in actLower -> "scroll down (follow-up: $clean)"
                    "scroll up" in actLower -> "scroll up (follow-up: $clean)"
                    "swipe" in actLower -> "repeat last swipe: ${prev.lastAction} (follow-up: $clean)"
                    else -> "$clean (continue previous action in ${prev.packageName}: ${prev.lastAction})"
                }
            }
        }
        return clean
    }

    init {
        viewModelScope.launch {
            settingsRepo.settingsFlow.distinctUntilChanged().collect { s ->
                SkyRootAccessibilityService.volumeVoiceTriggerEnabled = s.volumeDoublePressStop
                SkyRootAccessibilityService.volumeDoublePressStopEnabled = s.volumeDoublePressStop
                voiceFeedback.setEnabled(s.voiceRepliesEnabled)
                HudOverlayBus.updateHudFlags(
                    glowingEdge = s.glowingEdgeEnabled,
                    brainPill = s.liveBrainPillEnabled,
                    tapRipple = s.tapRippleEnabled,
                    floatingMicOrb = s.floatingMicOrbEnabled,
                    wakeWordEnabled = s.wakeWordEnabled,
                    voiceFeedbackEnabled = s.voiceRepliesEnabled
                )
                SkyRootOverlayService.syncService(
                    appContext,
                    shouldRun = s.floatingMicOrbEnabled || s.wakeWordEnabled || HudOverlayBus.state.value.isHudVisible
                )
            }
        }
        viewModelScope.launch {
            SkyRootAccessibilityService.isConnected.collect { connected ->
                _health.value = _health.value.copy(accessibilityEnabled = connected)
                if (connected) {
                    appendLog("A11y", "INFO", "Fast UI Bridge connected (in-memory node tree ready)")
                }
            }
        }
        viewModelScope.launch {
            HudOverlayBus.commands.collect { cmd ->
                when (cmd) {
                    HudCommand.STOP_AGENT -> {
                        appendLog("KillSwitch", "WARN", "Emergency stop triggered")
                        stopAgent()
                    }
                    HudCommand.HIDE_TOP_CIRCLE -> {
                        updateSettings { it.copy(wakeWordEnabled = false) }
                        appendLog("MicCircle", "INFO", "Top circle dimmed 10s untouched -> auto-hidden")
                    }
                    HudCommand.VOICE_TRIGGER -> Unit
                }
            }
        }
        viewModelScope.launch {
            HudOverlayBus.spokenCommands.collect { spokenGoal ->
                appendLog("Chhotu", "INFO", "Wake command heard: \"$spokenGoal\"")
                _commandInput.value = spokenGoal
                startAgent(spokenGoal)
            }
        }
        viewModelScope.launch {
            HudOverlayBus.voiceDiagnostics.collect { (level, msg) ->
                appendLog("VoiceVAD", level, msg)
            }
        }
        viewModelScope.launch {
            HudOverlayBus.bargeInEvents.collect { transcript ->
                appendLog("BargeIn", "WARN", "Voice interruption heard: \"$transcript\"")
                stopAgent(reason = "Stopped by voice: \"$transcript\"")
                voiceFeedback.speak("Okay, ruk gaya")
                showFloatingNotice("Barge-In Stop", "Okay, ruk gaya (\"$transcript\")", isError = false)
            }
        }
        refreshHealth()
    }

    override fun onCleared() {
        voiceFeedback.release()
        super.onCleared()
    }

    private fun appendLog(tag: String, level: String, message: String) {
        val entry = DiagnosticLogEntry(tag = tag, level = level, message = message)
        _diagnosticLogs.value = (listOf(entry) + _diagnosticLogs.value).take(80)
        if (level == "ERR") Log.e(TAG, "[$tag] $message") else Log.d(TAG, "[$tag] $message")
    }

    fun clearDiagnosticLogs() {
        _diagnosticLogs.value = emptyList()
    }

    fun updateCommandInput(value: String) {
        _commandInput.value = value
    }

    fun setVoiceListening(listening: Boolean) {
        _isListeningVoice.value = listening
    }

    fun updateSettings(transform: (AgentSettings) -> AgentSettings) {
        viewModelScope.launch {
            settingsRepo.updateSettings(transform)
        }
    }

    fun observeStepsForRun(runId: Long): Flow<List<AgentStepEntity>> = telemetryRepo.stepsForRun(runId)

    fun clearHistory() {
        viewModelScope.launch { telemetryRepo.clearHistory() }
    }

    fun addUserMemory(alias: String, value: String, category: String = "FACT") {
        viewModelScope.launch {
            telemetryRepo.upsertMemory(alias, value, category)
            appendLog("Memory", "INFO", "Saved memory \"$alias\" -> \"$value\"")
        }
    }

    fun deleteUserMemory(id: Long) {
        viewModelScope.launch { telemetryRepo.deleteMemory(id) }
    }

    fun deleteSkill(id: Long) {
        viewModelScope.launch { telemetryRepo.deleteSkill(id) }
    }

    fun resolveSafetyPrompt(approved: Boolean) {
        val current = _pendingSafetyPrompt.value ?: return
        _pendingSafetyPrompt.value = null
        current.decision.complete(approved)
    }

    fun refreshHealth() {
        viewModelScope.launch {
            val currentSettings = settingsRepo.settingsFlow.first()
            val overlayOk = Settings.canDrawOverlays(appContext)
            val micOk = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val a11yOk = SkyRootAccessibilityService.isConnected.value

            appendLog("AppCheck", "INFO", com.example.ai.AppCheckDiagnostics.lastStatus)

            val rootRes = if (currentSettings.usePersistentSuShell) {
                PersistentRootShell.connect()
            } else {
                com.example.root.RootCheckResult(false, false, null, "Root shell disabled in settings")
            }
            appendLog("Root", if (rootRes.isRooted) "INFO" else "WARN", rootRes.message)

            val pingRes = localClient.ping(currentSettings.localServerUrl)
            appendLog("LocalLLM", if (pingRes.online) "INFO" else "WARN", pingRes.info)

            _health.value = SystemHealth(
                isRooted = rootRes.isRooted,
                persistentShellActive = rootRes.persistentActive,
                suLatencyMs = rootRes.latencyMs,
                rootMessage = rootRes.message,
                accessibilityEnabled = a11yOk,
                overlayGranted = overlayOk,
                micGranted = micOk,
                localLlmOnline = pingRes.online,
                localLlmLatencyMs = pingRes.latencyMs,
                localLlmInfo = pingRes.info
            )
            if (currentSettings.wakeWordEnabled || currentSettings.floatingMicOrbEnabled || HudOverlayBus.state.value.isHudVisible) {
                SkyRootOverlayService.syncService(appContext, true)
            }
        }
    }

    fun autoBootstrapViaRoot() {
        viewModelScope.launch {
            appendLog("RootSetup", "INFO", "Attempting root privilege auto-bootstrap...")
            val res = PersistentRootShell.autoEnablePrivileges(
                packageName = appContext.packageName,
                serviceClassName = SkyRootAccessibilityService::class.java.name
            )
            appendLog("RootSetup", if (res.accessibilityEnabled) "INFO" else "ERR", res.log)
            delay(350)
            refreshHealth()
        }
    }

    fun inspectActiveUiTree() {
        viewModelScope.launch {
            val snap = engine.captureUiTree(settings.value)
            _liveTreePreview.value = snap
            appendLog("Dump", "INFO", "${snap.source}: ${snap.nodes.size} nodes in ${snap.captureMs}ms (${snap.packageName})")
        }
    }

    fun startAgent(rawGoal: String = _commandInput.value) {
        val typedGoal = rawGoal.trim()
        if (typedGoal.isEmpty()) return
        val goal = resolveContextualGoal(typedGoal)
        val sessionCtx = formatSessionContext()

        activeAgentJob?.cancel()
        changeDetector.reset()

        activeAgentJob = viewModelScope.launch {
            val cfg = settings.value
            val traces = mutableListOf<AgentStepTrace>()
            val recentSummary = mutableListOf<String>()
            var localCount = 0
            var cloudCount = 0
            var visionCount = 0

            appendLog("Run", "INFO", "Starting \"$goal\" [mode=${cfg.executionMode.title}, router=${cfg.routingMode.title}]")

            // Only invoke root bootstrap if su binary actually exists & is active
            if (cfg.usePersistentSuShell && !SkyRootAccessibilityService.isConnected.value) {
                val rootConn = PersistentRootShell.connect()
                if (rootConn.isRooted) {
                    val boot = PersistentRootShell.autoEnablePrivileges(
                        appContext.packageName,
                        SkyRootAccessibilityService::class.java.name
                    )
                    appendLog("RootSetup", "INFO", "Auto-bootstrap before run: ${boot.log}")
                    delay(400)
                }
            }

            if (cfg.executionMode == ExecutionMode.DRIVE &&
                !PersistentRootShell.isAlive &&
                SkyRootAccessibilityService.instance == null
            ) {
                val errMsg = "Accessibility is OFF (and this device is non-rooted). Tap 'Enable A11y' above to allow tapping & UI reading, or switch to Dry-Run Mode to preview touch pointers."
                _runState.value = AgentRunUiState.Error(
                    message = errMsg,
                    steps = emptyList()
                )
                showFloatingNotice("Enable Accessibility", "Turn on SkyRoot Accessibility to run spoken tasks", isError = true)
                return@launch
            }

            if (cfg.executionMode == ExecutionMode.DRIVE && cfg.touchPauseEnabled && PersistentRootShell.isAlive) {
                PersistentRootShell.startTouchInterveneMonitor {
                    appendLog("TouchPause", "WARN", "Human touch detected -> pausing SkyRoot")
                    stopAgent(reason = "Paused: screen touched by user")
                }
            }

            val runId = telemetryRepo.startRun(goal, "${cfg.executionMode.title} · ${cfg.routingMode.title}")

            if (Settings.canDrawOverlays(appContext)) {
                SkyRootOverlayService.syncService(appContext, true)
            }

            // 0A. Zero-LLM Numbered Overlay Badge Commands ("show numbers" / "hide numbers" / "2 dabao")
            if (NumberedBadgeHelper.isShowNumbersRequest(typedGoal)) {
                val snap = engine.captureUiTree(cfg)
                val badges = NumberedBadgeHelper.buildBadgesForSnapshot(snap, includeAllInteractive = true)
                HudOverlayBus.emitNumberedBadges(badges)
                val msg = if (badges.isEmpty()) "No labeled clickable buttons found." else "Showing ${badges.size} numbers. Say e.g. '2 dabao'."
                voiceFeedback.playEarcon(Earcon.DONE)
                voiceFeedback.speak(msg)
                showFloatingNotice("Numbered Badges", msg, isError = badges.isEmpty())
                _runState.value = AgentRunUiState.Completed(goal = typedGoal, summary = msg, steps = emptyList())
                telemetryRepo.finishRun(runId, "COMPLETED", 0, 0, 0, 0)
                return@launch
            }
            if (NumberedBadgeHelper.isClearNumbersRequest(typedGoal)) {
                HudOverlayBus.clearNumberedBadges()
                val msg = "Numbered badges cleared."
                voiceFeedback.playEarcon(Earcon.TAP)
                _runState.value = AgentRunUiState.Completed(goal = typedGoal, summary = msg, steps = emptyList())
                telemetryRepo.finishRun(runId, "COMPLETED", 0, 0, 0, 0)
                return@launch
            }
            val chosenBadge = NumberedBadgeHelper.resolveNumberedBadgeChoice(
                typedGoal,
                HudOverlayBus.state.value.numberedBadges
            )
            if (chosenBadge != null) {
                HudOverlayBus.clearNumberedBadges()
                val snap = engine.captureUiTree(cfg)
                val tapAction = AgentAction(
                    action = "tap",
                    x = chosenBadge.centerX,
                    y = chosenBadge.centerY,
                    reason = "Badge #${chosenBadge.number}: ${chosenBadge.label}",
                    rawJson = "tap ${chosenBadge.centerX} ${chosenBadge.centerY}"
                )
                val outcome = engine.executeAction(
                    action = tapAction,
                    snapshot = snap,
                    settings = cfg,
                    onTargetBox = { HudOverlayBus.emitTargetBox(it) },
                    onPointerMove = { x, y, lbl -> HudOverlayBus.emitPointerMove(x, y, BrainSource.LOCAL, lbl) },
                    onTapHighlight = { x, y, lbl -> HudOverlayBus.emitTapRipple(x, y, BrainSource.LOCAL, lbl) },
                    onSwipeHighlight = { x1, y1, x2, y2, lbl -> HudOverlayBus.emitSwipeTrail(x1, y1, x2, y2, BrainSource.LOCAL, lbl) }
                )
                voiceFeedback.playEarcon(if (outcome.success) Earcon.TAP else Earcon.ERROR)
                voiceFeedback.speak(if (outcome.success) "Tapped ${chosenBadge.number}" else "Tap failed")
                val trace = AgentStepTrace(1, BrainSource.LOCAL, tapAction, outcome.success, outcome.summary, 0L, outcome.executionMs, snap.nodes.size, snap.packageName, false)
                _runState.value = AgentRunUiState.Completed(goal = typedGoal, summary = outcome.summary, steps = listOf(trace))
                telemetryRepo.finishRun(runId, if (outcome.success) "COMPLETED" else "ERROR", 1, 1, 0, 0)
                return@launch
            }

            try {
                val relevantMemories = MemoryAndSkillMatcher.selectTopRelevantMemories(
                    goal = typedGoal,
                    memories = telemetryRepo.getAllMemories(),
                    topK = 5
                )
                val userMemoryContext = MemoryAndSkillMatcher.formatUserMemoryPromptBlock(relevantMemories)

                // 0B. App-Skill / Macro Cache (Zero-LLM Replay of previously verified multi-step tasks)
                if (cfg.executionMode == ExecutionMode.DRIVE && MemoryAndSkillMatcher.isReusableSkillGoal(typedGoal)) {
                    val matchedSkill = MemoryAndSkillMatcher.findBestMatchingSkill(
                        goal = typedGoal,
                        skills = telemetryRepo.getAllSkills()
                    )
                    if (matchedSkill != null) {
                        val cachedActions = MemoryAndSkillMatcher.deserializeActionsFromJson(matchedSkill.actionSequenceJson)
                        if (cachedActions.isNotEmpty()) {
                            appendLog("SkillCache", "INFO", "Replaying cached skill \"${matchedSkill.rawGoalExample}\" (${cachedActions.size} steps, 0 LLM calls)")
                            HudOverlayBus.setAgentStatus(true, BrainSource.LOCAL, "Replaying saved skill (${cachedActions.size} steps)...")
                            var replayOk = true
                            var replaySnap = engine.captureUiTree(cfg)
                            for ((idx, cachedAct) in cachedActions.withIndex()) {
                                val beforeChange = SkyRootAccessibilityService.lastUiChangeUptimeMs
                                val outcome = engine.executeAction(
                                    action = cachedAct,
                                    snapshot = replaySnap,
                                    settings = cfg,
                                    onTargetBox = { HudOverlayBus.emitTargetBox(it) },
                                    onPointerMove = { x, y, lbl -> HudOverlayBus.emitPointerMove(x, y, BrainSource.LOCAL, lbl) },
                                    onTapHighlight = { x, y, lbl -> HudOverlayBus.emitTapRipple(x, y, BrainSource.LOCAL, lbl) },
                                    onSwipeHighlight = { x1, y1, x2, y2, lbl -> HudOverlayBus.emitSwipeTrail(x1, y1, x2, y2, BrainSource.LOCAL, lbl) }
                                )
                                localCount++
                                traces.add(
                                    AgentStepTrace(
                                        stepNumber = idx + 1,
                                        brainSource = BrainSource.LOCAL,
                                        action = cachedAct,
                                        outcomeOk = outcome.success,
                                        outcomeDetail = "[Skill] ${outcome.summary}",
                                        inferenceMs = 0L,
                                        executionMs = outcome.executionMs,
                                        nodeCount = replaySnap.nodes.size,
                                        packageName = replaySnap.packageName,
                                        usedVisionFallback = false
                                    )
                                )
                                if (!outcome.success) {
                                    replayOk = false
                                    appendLog("SkillCache", "WARN", "Cached step ${idx + 1} missed (${outcome.summary}); falling back to live planner")
                                    break
                                }
                                voiceFeedback.playEarcon(Earcon.TAP)
                                SkyRootAccessibilityService.awaitUiChange(
                                    afterUptimeMs = beforeChange,
                                    timeoutMs = if (cachedAct.action == "open_app") 1400L else 420L
                                )
                                delay(80L)
                                replaySnap = engine.captureUiTree(cfg)
                            }
                            if (replayOk) {
                                telemetryRepo.touchSkillUsed(matchedSkill)
                                val summary = "Replayed saved skill (${cachedActions.size} steps, 0 cloud calls)."
                                telemetryRepo.finishRun(runId, "COMPLETED", traces.size, localCount, 0, 0)
                                _runState.value = AgentRunUiState.Completed(goal = goal, summary = summary, steps = traces.toList())
                                voiceFeedback.playEarcon(Earcon.DONE)
                                voiceFeedback.speak("Done")
                                showFloatingNotice("Skill Replayed ⚡", summary, isError = false)
                                val fact = MemoryAndSkillMatcher.extractFactFromSnapshot(typedGoal, replaySnap)
                                if (sessionMemory.size >= 7) sessionMemory.removeFirst()
                                sessionMemory.addLast(
                                    TurnMemory(
                                        goal = typedGoal,
                                        packageName = replaySnap.packageName,
                                        lastAction = "skill: ${matchedSkill.rawGoalExample}",
                                        lastExtractedFact = fact,
                                        timestampMs = System.currentTimeMillis()
                                    )
                                )
                                return@launch
                            }
                            traces.clear()
                            localCount = 0
                        }
                    }
                }

                val ping = localClient.ping(cfg.localServerUrl)
                val localOnline = ping.online
                _health.value = _health.value.copy(
                    localLlmOnline = ping.online,
                    localLlmLatencyMs = ping.latencyMs,
                    localLlmInfo = ping.info
                )

                val useCloudForPlanning = cfg.routingMode != RoutingMode.LOCAL_FIRST || !localOnline
                val immediateLaunchApp = if (cfg.executionMode == ExecutionMode.DRIVE) {
                    TaskMilestonePlanner.extractImmediateLaunchApp(typedGoal)
                } else null

                // Parallel App Launch + Milestone Planning (saves 1.5–2s on multi-step commands)
                val milestones: List<String>
                var preLaunchedApp = false
                if (immediateLaunchApp != null) {
                    appendLog("Speed", "INFO", "Parallel launch \"$immediateLaunchApp\" while planning milestones")
                    milestones = coroutineScope {
                        val planDeferred = async {
                            TaskMilestonePlanner.planMilestones(goal, allowCloud = useCloudForPlanning)
                        }
                        val launchSnap = engine.captureUiTree(cfg)
                        val beforeLaunch = SkyRootAccessibilityService.lastUiChangeUptimeMs
                        val launchOut = engine.executeAction(
                            action = AgentAction(action = "open_app", appName = immediateLaunchApp, reason = "Parallel launch $immediateLaunchApp"),
                            snapshot = launchSnap,
                            settings = cfg,
                            onTargetBox = { HudOverlayBus.emitTargetBox(it) },
                            onPointerMove = { x, y, lbl -> HudOverlayBus.emitPointerMove(x, y, BrainSource.LOCAL, lbl) },
                            onTapHighlight = { x, y, lbl -> HudOverlayBus.emitTapRipple(x, y, BrainSource.LOCAL, lbl) },
                            onSwipeHighlight = { x1, y1, x2, y2, lbl -> HudOverlayBus.emitSwipeTrail(x1, y1, x2, y2, BrainSource.LOCAL, lbl) }
                        )
                        if (launchOut.success) {
                            preLaunchedApp = true
                            SkyRootAccessibilityService.awaitUiChange(afterUptimeMs = beforeLaunch, timeoutMs = 1500L)
                            appendLog("Speed", "INFO", "Parallel launch ready: ${launchOut.summary}")
                        }
                        planDeferred.await()
                    }
                } else {
                    milestones = TaskMilestonePlanner.planMilestones(goal, allowCloud = useCloudForPlanning)
                }

                var currentMilestoneIdx = if (
                    preLaunchedApp && milestones.size > 1 && milestones.first().lowercase().startsWith("open ")
                ) 1 else 0
                if (milestones.size > 1) {
                    appendLog(
                        "Milestones",
                        "INFO",
                        "Planned ${milestones.size} milestones: ${milestones.mapIndexed { i, m -> "${i + 1}.$m" }.joinToString(" -> ")}"
                    )
                    showFloatingNotice(
                        title = "Chhotu Plan (${milestones.size} Steps)",
                        message = "${currentMilestoneIdx + 1}/${milestones.size}: ${milestones[currentMilestoneIdx]}",
                        isError = false
                    )
                }

                _runState.value = AgentRunUiState.Running(
                    goal = goal,
                    currentBrain = BrainSource.ROUTER,
                    routerNote = if (milestones.size > 1) {
                        "Milestone 1/${milestones.size}: ${milestones.first()}"
                    } else {
                        "Reading live UI tree (${cfg.executionMode.title})..."
                    },
                    steps = emptyList()
                )
                HudOverlayBus.setAgentStatus(
                    true,
                    BrainSource.ROUTER,
                    if (milestones.size > 1) "1/${milestones.size}: ${milestones.first()}" else "Capturing UI tree..."
                )

                val maxCycles = if (milestones.size > 1) 18 else 12
                var finished = false
                var isQuietNoop = false
                var finishReason = "Completed $goal"
                var stepCounter = 0
                var inAppActionsCount = 0
                var milestoneActionsCount = 0
                var prevScreenSig = ""
                var sameScreenCycles = 0
                var lastSnapshot: UiTreeSnapshot? = null

                for (cycle in 1..maxCycles) {
                    var snapshot = engine.captureUiTree(cfg)
                    _liveTreePreview.value = snapshot
                    lastSnapshot = snapshot

                    if (cfg.changeGatedCapture && cycle > 1) {
                        val changed = changeDetector.hasUiChanged(snapshot, null)
                        if (!changed) {
                            appendLog("ChangeGate", "INFO", "Screen unchanged on cycle $cycle; waiting for UI event")
                            SkyRootAccessibilityService.awaitUiChange(timeoutMs = 420L)
                            snapshot = engine.captureUiTree(cfg)
                            _liveTreePreview.value = snapshot
                            lastSnapshot = snapshot
                        }
                    }

                    // Auto-show numbered badges when duplicate buttons appear (e.g., 3x "Add to Cart")
                    val dupBadges = NumberedBadgeHelper.buildBadgesForSnapshot(snapshot, includeAllInteractive = false)
                    if (dupBadges.size >= 2) {
                        HudOverlayBus.emitNumberedBadges(dupBadges)
                    } else if (HudOverlayBus.state.value.numberedBadges.isNotEmpty()) {
                        HudOverlayBus.clearNumberedBadges()
                    }

                    if (cfg.privacyShieldEnabled && PrivacyGuard.isSensitiveBankingApp(snapshot.packageName)) {
                        appendLog("Privacy", "WARN", "Banking/UPI screen detected (${snapshot.packageName}) — Vision screenshots blocked")
                    }

                    val screenSig = "${snapshot.packageName}:${snapshot.toPromptPayload(35).hashCode()}"
                    if (cycle > 1 && screenSig == prevScreenSig && snapshot.nodes.isNotEmpty()) {
                        sameScreenCycles++
                    } else {
                        sameScreenCycles = 0
                    }
                    prevScreenSig = screenSig

                    if (sameScreenCycles >= 3 && cfg.executionMode == ExecutionMode.DRIVE) {
                        if (inAppActionsCount >= 2 && isPlaybackConfirmed(goal, snapshot)) {
                            finished = true
                            finishReason = "Playback confirmed on ${snapshot.packageName}."
                            appendLog("Verify", "INFO", finishReason)
                            break
                        }
                        throw IllegalStateException(
                            buildStuckReport(
                                reason = "Screen did not change for 3 consecutive cycles on ${snapshot.packageName}",
                                snapshot = snapshot,
                                traces = traces
                            )
                        )
                    }

                    val previewBrain = if (snapshot.nodes.isEmpty() && cfg.xmlFirstVisionSecond) {
                        BrainSource.VISION
                    } else if (localOnline && cfg.routingMode != RoutingMode.CLOUD_ONLY) {
                        BrainSource.LOCAL
                    } else {
                        BrainSource.CLOUD
                    }
                    val milestoneBadge = if (milestones.size > 1) {
                        "[${currentMilestoneIdx + 1}/${milestones.size}] ${milestones[currentMilestoneIdx]}"
                    } else {
                        "Streaming plan (cycle $cycle)..."
                    }
                    HudOverlayBus.setAgentStatus(true, previewBrain, milestoneBadge)

                    var stopStreamingNow = false
                    var lastFatalFailure: String? = null
                    var lastFailedOutcome: String? = null

                    val milestoneCtx = TaskMilestonePlanner.formatPromptContext(milestones, currentMilestoneIdx)

                    val plan = router.routeAndStream(
                        settings = cfg,
                        goal = goal,
                        snapshot = snapshot,
                        recentHistory = recentSummary,
                        localReachable = localOnline,
                        milestoneContext = milestoneCtx,
                        sessionContext = sessionCtx,
                        userMemoryContext = userMemoryContext,
                        sameScreenCycles = sameScreenCycles,
                        capture540pFallback = { engine.capture540pFallback(cfg) },
                        onStreamingAction = { brain, action ->
                            if (stopStreamingNow) return@routeAndStream

                            // Freefall Code-Level Safety Gate
                            if (cfg.safetyGateEnabled) {
                                val riskMsg = SafetyGate.evaluateRisk(action, snapshot)
                                if (riskMsg != null) {
                                    HudOverlayBus.setAgentStatus(true, BrainSource.SAFETY, riskMsg)
                                    appendLog("SafetyGate", "WARN", riskMsg)
                                    val deferred = CompletableDeferred<Boolean>()
                                    _pendingSafetyPrompt.value = PendingSafetyPrompt(
                                        actionSummary = action.reason.ifBlank { action.rawJson },
                                        warningReason = riskMsg,
                                        decision = deferred
                                    )
                                    val approved = deferred.await()
                                    if (!approved) {
                                        stopStreamingNow = true
                                        finishReason = "Cancelled at Safety Gate: $riskMsg"
                                        return@routeAndStream
                                    }
                                }
                            }

                            stepCounter++
                            when (brain) {
                                BrainSource.LOCAL -> localCount++
                                BrainSource.CLOUD -> cloudCount++
                                BrainSource.VISION -> visionCount++
                                else -> Unit
                            }

                            HudOverlayBus.setAgentStatus(
                                active = true,
                                brain = brain,
                                text = action.reason.ifBlank { action.action }
                            )

                            val beforeActionChange = SkyRootAccessibilityService.lastUiChangeUptimeMs
                            val outcome = engine.executeAction(
                                action = action,
                                snapshot = snapshot,
                                settings = cfg,
                                onTargetBox = { box -> HudOverlayBus.emitTargetBox(box) },
                                onPointerMove = { x, y, lbl -> HudOverlayBus.emitPointerMove(x, y, brain, lbl) },
                                onTapHighlight = { x, y, lbl -> HudOverlayBus.emitTapRipple(x, y, brain, lbl) },
                                onSwipeHighlight = { x1, y1, x2, y2, lbl ->
                                    HudOverlayBus.emitSwipeTrail(x1, y1, x2, y2, brain, lbl)
                                }
                            )
                            if (outcome.success && action.action in listOf("tap", "find", "find_or_scroll", "enter")) {
                                voiceFeedback.playEarcon(Earcon.TAP)
                            }

                            appendLog(
                                "Exec",
                                if (outcome.success) "INFO" else "ERR",
                                "Step $stepCounter [${brain.badgeText}] ${outcome.summary}"
                            )

                            val stepTrace = AgentStepTrace(
                                stepNumber = stepCounter,
                                brainSource = brain,
                                action = action,
                                outcomeOk = outcome.success,
                                outcomeDetail = outcome.summary,
                                inferenceMs = 0L,
                                executionMs = outcome.executionMs,
                                nodeCount = snapshot.nodes.size,
                                packageName = snapshot.packageName,
                                usedVisionFallback = brain == BrainSource.VISION
                            )
                            traces.add(stepTrace)
                            recentSummary.add("${action.action}: ${outcome.summary}")

                            telemetryRepo.recordStep(
                                AgentStepEntity(
                                    runId = runId,
                                    stepNumber = stepCounter,
                                    brainSource = brain.badgeText,
                                    actionType = action.action,
                                    actionSummary = outcome.summary,
                                    rawJson = action.rawJson,
                                    uiTreeSnippet = snapshot.toPromptPayload(maxNodes = 25),
                                    inferenceMs = 0L,
                                    executionMs = outcome.executionMs,
                                    nodeCount = snapshot.nodes.size,
                                    packageName = snapshot.packageName,
                                    timestampMs = stepTrace.timestampMs
                                )
                            )

                            _runState.value = AgentRunUiState.Running(
                                goal = goal,
                                currentBrain = brain,
                                routerNote = "${outcome.summary} · streaming...",
                                steps = traces.toList()
                            )

                            if (action.action == "stuck") {
                                lastFatalFailure = buildStuckReport(outcome.summary, snapshot, traces)
                                stopStreamingNow = true
                            } else if (action.action == "noop") {
                                finished = true
                                isQuietNoop = true
                                finishReason = outcome.summary
                                stopStreamingNow = true
                                appendLog("Context", "INFO", "Quiet no-op: ${outcome.summary}")
                            } else if (!outcome.success) {
                                lastFailedOutcome = outcome.summary
                                if (action.action == "open_app") {
                                    lastFatalFailure = buildStuckReport(outcome.summary, snapshot, traces)
                                    stopStreamingNow = true
                                } else if (
                                    cfg.executionMode == ExecutionMode.DRIVE &&
                                    !PersistentRootShell.isAlive &&
                                    SkyRootAccessibilityService.instance == null &&
                                    action.action in listOf("tap", "find", "swipe", "scroll", "back", "home")
                                ) {
                                    lastFatalFailure =
                                        "Cannot inject \"${action.action}\": both Root su and AccessibilityService are inactive. " +
                                            "Enable Accessibility in Engine tab (or switch to Dry-Run Mode)."
                                    stopStreamingNow = true
                                }
                            } else {
                                if (action.action in listOf("tap", "find", "type", "enter", "swipe", "scroll", "long_press")) {
                                    inAppActionsCount++
                                    milestoneActionsCount++
                                }
                                if (action.action == "open_app") {
                                    lastFailedOutcome = null
                                    milestoneActionsCount++
                                    if (isSimpleLaunchOnlyGoal(goal) &&
                                        cfg.executionMode != ExecutionMode.DRY_RUN &&
                                        cfg.executionMode != ExecutionMode.GUIDE
                                    ) {
                                        finished = true
                                        finishReason = outcome.summary
                                        stopStreamingNow = true
                                    } else if (milestones.size > 1 &&
                                        currentMilestoneIdx < milestones.lastIndex &&
                                        milestones[currentMilestoneIdx].lowercase().startsWith("open ")
                                    ) {
                                        val doneName = milestones[currentMilestoneIdx]
                                        currentMilestoneIdx++
                                        milestoneActionsCount = 0
                                        sameScreenCycles = 0
                                        appendLog("Milestones", "INFO", "Completed $currentMilestoneIdx/${milestones.size}: $doneName")
                                    }
                                }
                            }

                            if (!stopStreamingNow && action.action == "milestone_done") {
                                if (currentMilestoneIdx < milestones.lastIndex) {
                                    val completedLabel = milestones[currentMilestoneIdx]
                                    currentMilestoneIdx++
                                    milestoneActionsCount = 0
                                    sameScreenCycles = 0
                                    val nextLabel = milestones[currentMilestoneIdx]
                                    appendLog("Milestones", "INFO", "✓ $completedLabel -> Next (${currentMilestoneIdx + 1}/${milestones.size}): $nextLabel")
                                    showFloatingNotice(
                                        title = "Step $currentMilestoneIdx/${milestones.size} ✓",
                                        message = "Next: $nextLabel",
                                        isError = false
                                    )
                                } else if (cfg.executionMode != ExecutionMode.DRIVE || inAppActionsCount > 0 || milestones.size <= 1) {
                                    finished = true
                                    finishReason = action.reason.ifBlank { "All ${milestones.size} milestones completed." }
                                    stopStreamingNow = true
                                }
                            } else if (!stopStreamingNow && action.action == "done") {
                                val hasRemainingMilestones =
                                    milestones.size > 1 &&
                                        currentMilestoneIdx < milestones.lastIndex &&
                                        !isPlaybackConfirmed(goal, snapshot) &&
                                        cfg.executionMode == ExecutionMode.DRIVE
                                val hasUnfinishedMultiStep =
                                    !isSimpleLaunchOnlyGoal(goal) &&
                                        inAppActionsCount == 0 &&
                                        cfg.executionMode == ExecutionMode.DRIVE
                                if (lastFailedOutcome != null) {
                                    lastFatalFailure = buildStuckReport(lastFailedOutcome!!, snapshot, traces)
                                    stopStreamingNow = true
                                } else if (hasRemainingMilestones) {
                                    val completedLabel = milestones[currentMilestoneIdx]
                                    currentMilestoneIdx++
                                    milestoneActionsCount = 0
                                    sameScreenCycles = 0
                                    val nextLabel = milestones[currentMilestoneIdx]
                                    appendLog(
                                        "Milestones",
                                        "INFO",
                                        "Advanced past premature 'done' ($completedLabel) -> (${currentMilestoneIdx + 1}/${milestones.size}): $nextLabel"
                                    )
                                    showFloatingNotice(
                                        title = "Step $currentMilestoneIdx/${milestones.size} ✓",
                                        message = "Next: $nextLabel",
                                        isError = false
                                    )
                                    delay(350)
                                } else if (hasUnfinishedMultiStep) {
                                    appendLog(
                                        "Verify",
                                        "WARN",
                                        "Double-check rejected premature 'done' — app just opened; continuing remaining steps on ${snapshot.packageName}"
                                    )
                                    delay(500)
                                } else {
                                    finished = true
                                    finishReason = action.reason.ifBlank { "Task completed." }
                                    stopStreamingNow = true
                                }
                            } else if (!stopStreamingNow && action.action == "open_app") {
                                SkyRootAccessibilityService.awaitUiChange(afterUptimeMs = beforeActionChange, timeoutMs = 1500L)
                                delay(80L)
                            } else if (!stopStreamingNow) {
                                SkyRootAccessibilityService.awaitUiChange(afterUptimeMs = beforeActionChange, timeoutMs = 350L)
                                delay(50L)
                            }
                        }
                    )

                    appendLog("Router", "INFO", plan.routerNote)

                    if (lastFatalFailure != null) {
                        throw IllegalStateException(lastFatalFailure)
                    }
                    if (finished || stopStreamingNow) {
                        break
                    }
                    SkyRootAccessibilityService.awaitUiChange(timeoutMs = 360L)
                }

                if (!finished && cfg.executionMode == ExecutionMode.DRIVE) {
                    if (inAppActionsCount >= 2 && isPlaybackConfirmed(goal, lastSnapshot)) {
                        finished = true
                        finishReason = "Playback confirmed on ${lastSnapshot?.packageName ?: "app"}."
                        appendLog("Verify", "INFO", finishReason)
                    } else {
                        throw IllegalStateException(
                            buildStuckReport(
                                reason = "Stopped after $maxCycles cycles without confirming the full goal finished",
                                snapshot = lastSnapshot,
                                traces = traces
                            )
                        )
                    }
                }

                val isPreviewMode = cfg.executionMode == ExecutionMode.DRY_RUN || cfg.executionMode == ExecutionMode.GUIDE
                val displaySummary = if (isPreviewMode) {
                    "Preview only (${cfg.executionMode.title} mode) — pointers shown without opening real apps or tapping. Switch to Drive mode to run on your phone."
                } else {
                    finishReason
                }
                val finalStatus = if (finished) "COMPLETED" else "FINISHED"
                telemetryRepo.finishRun(
                    runId = runId,
                    status = finalStatus,
                    totalSteps = traces.size,
                    localSteps = localCount,
                    cloudSteps = cloudCount,
                    visionSteps = visionCount
                )
                _runState.value = AgentRunUiState.Completed(
                    goal = goal,
                    summary = displaySummary,
                    steps = traces.toList()
                )
                val extractedFact = MemoryAndSkillMatcher.extractFactFromSnapshot(typedGoal, lastSnapshot)
                val meaningfulSteps = traces.filter {
                    it.outcomeOk && it.action.action !in listOf("done", "milestone_done", "noop", "wait")
                }
                val meaningfulStep = meaningfulSteps.lastOrNull()
                if (meaningfulStep != null) {
                    if (sessionMemory.size >= 7) sessionMemory.removeFirst()
                    sessionMemory.addLast(
                        TurnMemory(
                            goal = typedGoal,
                            packageName = lastSnapshot?.packageName.orEmpty(),
                            lastAction = "${meaningfulStep.action.action}: ${meaningfulStep.outcomeDetail}",
                            lastExtractedFact = extractedFact,
                            timestampMs = System.currentTimeMillis()
                        )
                    )
                    if (extractedFact.isNotBlank()) {
                        appendLog("Memory", "INFO", "Carried working fact: $extractedFact")
                    }
                }
                if (!isPreviewMode && !isQuietNoop && finished &&
                    meaningfulSteps.size >= 2 &&
                    MemoryAndSkillMatcher.isReusableSkillGoal(typedGoal) &&
                    !PrivacyGuard.isSensitiveBankingApp(lastSnapshot?.packageName.orEmpty())
                ) {
                    val seqJson = MemoryAndSkillMatcher.serializeActionsToJson(meaningfulSteps.map { it.action })
                    telemetryRepo.saveSkill(
                        goalPattern = MemoryAndSkillMatcher.normalizeGoalPattern(typedGoal),
                        rawGoalExample = typedGoal,
                        packageName = lastSnapshot?.packageName.orEmpty(),
                        actionSequenceJson = seqJson
                    )
                    appendLog("SkillCache", "INFO", "Saved reusable skill (${meaningfulSteps.size} steps) for zero-LLM replay")
                }
                if (!isPreviewMode && !isQuietNoop) {
                    voiceFeedback.playEarcon(Earcon.DONE)
                    voiceFeedback.speak(displaySummary.take(110))
                    showFloatingNotice(
                        title = "Chhotu Done ✓",
                        message = displaySummary.take(90),
                        isError = false
                    )
                }
            } catch (e: CancellationException) {
                telemetryRepo.finishRun(
                    runId = runId,
                    status = "STOPPED",
                    totalSteps = traces.size,
                    localSteps = localCount,
                    cloudSteps = cloudCount,
                    visionSteps = visionCount
                )
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage ?: "Agent run failed."
                val isAppCheckErr = msg.contains("App Check", ignoreCase = true)
                val isQuotaErr = com.example.ai.GeminiQuotaTracker.isQuotaError(e)
                val displayMsg = when {
                    isAppCheckErr ->
                        "$msg (${com.example.ai.AppCheckDiagnostics.lastStatus}). Relaunch from AI Studio preview, or switch Planner Backend to Local Tiny LLM / Termux WS / Custom SSE in the Engine tab."
                    isQuotaErr ->
                        "Free-tier quota exhausted across Gemini tiers (3.5 Flash-Lite, 3.8 Flash, 4 Hydrogen). Switch to Groq / Custom SSE or Local Termux WS in the Engine tab — basic commands (Open App, Scroll, Back, Home) still work offline."
                    else -> msg
                }
                appendLog("Agent", "ERR", displayMsg)
                telemetryRepo.finishRun(
                    runId = runId,
                    status = "ERROR",
                    totalSteps = traces.size,
                    localSteps = localCount,
                    cloudSteps = cloudCount,
                    visionSteps = visionCount
                )
                _runState.value = AgentRunUiState.Error(
                    message = displayMsg,
                    steps = traces.toList()
                )
                val shortPopup = displayMsg.lineSequence().firstOrNull().orEmpty().take(96)
                voiceFeedback.playEarcon(Earcon.ERROR)
                voiceFeedback.speak(shortPopup.ifBlank { "Task failed" })
                showFloatingNotice(
                    title = if (displayMsg.startsWith("Stuck:", ignoreCase = true)) "SkyRoot Stuck" else "SkyRoot Notice",
                    message = shortPopup.ifBlank { "Task could not complete." },
                    isError = true
                )
            } finally {
                _pendingSafetyPrompt.value = null
                PersistentRootShell.stopTouchInterveneMonitor()
                HudOverlayBus.emitTargetBox(null)
                HudOverlayBus.setAgentStatus(false, BrainSource.ROUTER, "Standby")
                val keepService = settings.value.floatingMicOrbEnabled || settings.value.wakeWordEnabled
                if (!keepService) {
                    SkyRootOverlayService.syncService(appContext, false)
                }
            }
        }
    }

    fun stopAgent(reason: String = "Stopped by user") {
        _pendingSafetyPrompt.value?.decision?.complete(false)
        _pendingSafetyPrompt.value = null
        activeAgentJob?.cancel()
        activeAgentJob = null
        PersistentRootShell.stopTouchInterveneMonitor()
        HudOverlayBus.emitTargetBox(null)
        HudOverlayBus.setAgentStatus(false, BrainSource.ROUTER, reason)
        if (_runState.value is AgentRunUiState.Running) {
            val running = _runState.value as AgentRunUiState.Running
            _runState.value = AgentRunUiState.Completed(
                goal = running.goal,
                summary = "$reason after ${running.steps.size} steps.",
                steps = running.steps
            )
        }
    }

    private fun buildStuckReport(
        reason: String,
        snapshot: UiTreeSnapshot?,
        traces: List<AgentStepTrace>
    ): String {
        val pkg = snapshot?.packageName?.takeIf { it.isNotBlank() } ?: "unknown"
        val errorHints = snapshot?.nodes
            ?.map { it.bestLabel().trim() }
            ?.filter { lbl ->
                val l = lbl.lowercase()
                "400" in l || "error" in l || "wrong" in l || "offline" in l ||
                    "retry" in l || "connection" in l || "couldn't" in l || "failed" in l
            }
            ?.distinct()
            ?.take(2)
            .orEmpty()
        val lastStepText = traces.lastOrNull()?.outcomeDetail
        return buildString {
            append("Stuck: $reason")
            append("\nScreen: $pkg")
            if (errorHints.isNotEmpty()) {
                append("\nVisible on screen: ${errorHints.joinToString(" | ")}")
            }
            if (!lastStepText.isNullOrBlank() && lastStepText != reason) {
                append("\nLast step: $lastStepText")
            }
        }
    }

    private fun isSimpleLaunchOnlyGoal(goal: String): Boolean =
        HybridAgentRouter.extractSimpleAppLaunchTarget(goal) != null

    private fun isPlaybackConfirmed(goal: String, snapshot: UiTreeSnapshot?): Boolean {
        if (snapshot == null || snapshot.nodes.isEmpty()) return false
        val g = goal.lowercase()
        val wantsPlayback = listOf("play", "song", "gaana", "music", "video", "chalo", "chalao", "bajao", "bajaao", "watch")
            .any { it in g }
        if (!wantsPlayback) return false
        val labels = snapshot.nodes.map { it.bestLabel().lowercase() }.filter { it.isNotBlank() }
        val hasError = labels.any { lbl ->
            "400" in lbl || "something went wrong" in lbl || "no connection" in lbl ||
                "retry" in lbl || "error" in lbl
        }
        if (hasError) return false
        return labels.any { lbl ->
            "pause" in lbl || "miniplayer" in lbl || "seek" in lbl ||
                "next video" in lbl || "previous video" in lbl || "skip ad" in lbl
        }
    }

    private fun showFloatingNotice(title: String, message: String, isError: Boolean) {
        HudOverlayBus.emitNotice(title = title, message = message, isError = isError)
        if (!Settings.canDrawOverlays(appContext)) {
            Toast.makeText(appContext, "$title: $message", Toast.LENGTH_LONG).show()
        }
    }
}
