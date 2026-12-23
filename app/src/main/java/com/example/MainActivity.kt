package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.HybridAgentRouter
import com.example.ai.WakeWordMatcher
import com.example.ai.configureAppCheck
import com.example.service.HudOverlayBus
import com.example.service.SkyRootAccessibilityService
import com.example.service.SkyRootOverlayService
import com.example.service.TopCircleMode
import com.example.ui.SkyRootViewModel
import com.example.ui.components.GlowingHudMirrorLayer
import com.example.ui.screens.CockpitScreen
import com.example.ui.screens.EngineScreen
import com.example.ui.screens.InspectorScreen
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.SurfaceElevated

private enum class SkyRootTab(
    val labelRes: Int,
    val icon: ImageVector,
    val testTag: String
) {
    COCKPIT(R.string.tab_control, Icons.Filled.RocketLaunch, "nav_tab_cockpit"),
    INSPECTOR(R.string.tab_inspector, Icons.Filled.AccountTree, "nav_tab_inspector"),
    ENGINE(R.string.tab_engine, Icons.Filled.Tune, "nav_tab_engine")
}

class MainActivity : ComponentActivity() {

    private val viewModel: SkyRootViewModel by viewModels()
    private val pendingVoiceTrigger = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check with launch intent before rendering UI or creating Firebase calls.
        configureAppCheck(this, intent)

        if (intent?.getBooleanExtra(SkyRootAccessibilityService.EXTRA_VOICE_TRIGGER, false) == true) {
            pendingVoiceTrigger.value = true
        }

        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                SkyRootAppShell(
                    viewModel = viewModel,
                    pendingVoiceTrigger = pendingVoiceTrigger.value,
                    onConsumeVoiceTrigger = { pendingVoiceTrigger.value = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.hasExtra("FIREBASE_APPCHECK_DEBUG_TOKEN")) {
            configureAppCheck(this, intent)
            viewModel.refreshHealth()
        }
        if (intent.getBooleanExtra(SkyRootAccessibilityService.EXTRA_VOICE_TRIGGER, false)) {
            pendingVoiceTrigger.value = true
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshHealth()
    }
}

@Composable
private fun SkyRootAppShell(
    viewModel: SkyRootViewModel,
    pendingVoiceTrigger: Boolean,
    onConsumeVoiceTrigger: () -> Unit
) {
    val context = LocalContext.current
    val health by viewModel.health.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val commandInput by viewModel.commandInput.collectAsStateWithLifecycle()
    val runState by viewModel.runState.collectAsStateWithLifecycle()
    val pendingSafetyPrompt by viewModel.pendingSafetyPrompt.collectAsStateWithLifecycle()
    val recentRuns by viewModel.recentRuns.collectAsStateWithLifecycle()
    val savedSkills by viewModel.savedSkills.collectAsStateWithLifecycle()
    val userMemories by viewModel.userMemories.collectAsStateWithLifecycle()
    val liveTree by viewModel.liveTreePreview.collectAsStateWithLifecycle()
    val diagnosticLogs by viewModel.diagnosticLogs.collectAsStateWithLifecycle()
    val isListeningVoice by viewModel.isListeningVoice.collectAsStateWithLifecycle()
    val hudState by HudOverlayBus.state.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(SkyRootTab.COCKPIT) }

    val speechRecognizer = remember {
        if (SpeechRecognizer.isRecognitionAvailable(context)) {
            SpeechRecognizer.createSpeechRecognizer(context)
        } else {
            null
        }
    }

    DisposableEffect(speechRecognizer) {
        onDispose {
            speechRecognizer?.destroy()
        }
    }

    fun startVoiceCapture() {
        val sr = speechRecognizer
        if (sr == null) {
            Toast.makeText(context, "Speech recognition unavailable on this device", Toast.LENGTH_SHORT).show()
            return
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = viewModel.setVoiceListening(true)
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = viewModel.setVoiceListening(false)
            override fun onError(error: Int) {
                viewModel.setVoiceListening(false)
                Toast.makeText(context, "Voice capture ended ($error)", Toast.LENGTH_SHORT).show()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .trim()
                if (partial.isNotEmpty()) {
                    viewModel.updateCommandInput(partial)
                    val fastApp = HybridAgentRouter.extractSimpleAppLaunchTarget(partial)
                    if (fastApp != null) {
                        HudOverlayBus.emitVoiceDiagnostic("INFO", "Speculative fast-path ready: open \"$fastApp\"")
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                viewModel.setVoiceListening(false)
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val rawSpoken = matches?.firstOrNull().orEmpty().trim()
                val wakeCheck = WakeWordMatcher.inspect(rawSpoken)
                val spoken = if (wakeCheck.detected && wakeCheck.commandAfterWake.isNotBlank()) {
                    wakeCheck.commandAfterWake
                } else {
                    rawSpoken
                }
                if (spoken.isNotEmpty()) {
                    viewModel.updateCommandInput(spoken)
                    viewModel.startAgent(spoken)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Talk, it clicks...")
        }
        sr.startListening(recIntent)
    }

    var startDirectAfterMicGrant by remember { mutableStateOf(true) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshHealth()
        if (granted) {
            viewModel.updateSettings { it.copy(wakeWordEnabled = true) }
            HudOverlayBus.setTopCircleMode(TopCircleMode.LISTENING)
            SkyRootOverlayService.syncService(context, true)
            if (startDirectAfterMicGrant) {
                startVoiceCapture()
            } else {
                Toast.makeText(context, "Top Mic Circle (Dark) listening enabled!", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "Microphone permission denied for Voice Trigger", Toast.LENGTH_SHORT).show()
        }
    }

    fun triggerVoiceWithPermission() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startVoiceCapture()
        } else {
            startDirectAfterMicGrant = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun toggleWakeWordWithPermission() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            startDirectAfterMicGrant = false
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            val next = !settings.wakeWordEnabled || hudState.topCircleMode == TopCircleMode.HIDDEN
            viewModel.updateSettings { it.copy(wakeWordEnabled = next) }
            HudOverlayBus.setTopCircleMode(if (next) TopCircleMode.LISTENING else TopCircleMode.HIDDEN)
            Toast.makeText(
                context,
                if (next) "Top Mic Circle On (Dark = Listening)" else "Top Mic Circle Off",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    LaunchedEffect(pendingVoiceTrigger) {
        if (pendingVoiceTrigger) {
            onConsumeVoiceTrigger()
            triggerVoiceWithPermission()
        }
    }

    LaunchedEffect(Unit) {
        SkyRootAccessibilityService.hardwareVoiceTriggers.collect {
            triggerVoiceWithPermission()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                containerColor = ObsidianBg,
                contentWindowInsets = WindowInsets.safeDrawing,
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(
                            containerColor = SurfaceDark,
                            modifier = Modifier.navigationBarsPadding()
                        ) {
                            SkyRootTab.entries.forEach { tab ->
                                val label = stringResource(tab.labelRes)
                                NavigationBarItem(
                                    selected = currentTab == tab,
                                    onClick = { currentTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = label) },
                                    label = { Text(label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = CyanPulse,
                                        selectedTextColor = CyanPulse,
                                        indicatorColor = SurfaceElevated,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    if (useRail) {
                        NavigationRail(containerColor = SurfaceDark) {
                            SkyRootTab.entries.forEach { tab ->
                                val label = stringResource(tab.labelRes)
                                NavigationRailItem(
                                    selected = currentTab == tab,
                                    onClick = { currentTab = tab },
                                    icon = { Icon(tab.icon, contentDescription = label) },
                                    label = { Text(label) },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = CyanPulse,
                                        selectedTextColor = CyanPulse,
                                        indicatorColor = SurfaceElevated,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    ),
                                    modifier = Modifier.testTag(tab.testTag)
                                )
                            }
                        }
                    }

                    when (currentTab) {
                        SkyRootTab.COCKPIT -> CockpitScreen(
                            health = health,
                            settings = settings,
                            commandInput = commandInput,
                            runState = runState,
                            pendingSafetyPrompt = pendingSafetyPrompt,
                            isListeningVoice = isListeningVoice,
                            wakePhase = hudState.wakePhase,
                            topCircleMode = hudState.topCircleMode,
                            onCommandChange = viewModel::updateCommandInput,
                            onSelectExecutionMode = { mode ->
                                viewModel.updateSettings { it.copy(executionMode = mode) }
                            },
                            onRunAgent = { viewModel.startAgent(it) },
                            onStopAgent = { viewModel.stopAgent() },
                            onVoiceTrigger = { triggerVoiceWithPermission() },
                            onToggleWakeWord = { toggleWakeWordWithPermission() },
                            onRefreshHealth = viewModel::refreshHealth,
                            onAutoBootstrapRoot = viewModel::autoBootstrapViaRoot,
                            onResolveSafety = viewModel::resolveSafetyPrompt,
                            onOpenEngineSetup = { currentTab = SkyRootTab.ENGINE },
                            modifier = Modifier.weight(1f)
                        )

                        SkyRootTab.INSPECTOR -> InspectorScreen(
                            recentRuns = recentRuns,
                            savedSkills = savedSkills,
                            userMemories = userMemories,
                            liveTree = liveTree,
                            diagnosticLogs = diagnosticLogs,
                            observeSteps = viewModel::observeStepsForRun,
                            onCaptureLiveTree = viewModel::inspectActiveUiTree,
                            onReplayGoal = { goal ->
                                currentTab = SkyRootTab.COCKPIT
                                viewModel.updateCommandInput(goal)
                                viewModel.startAgent(goal)
                            },
                            onAddMemory = viewModel::addUserMemory,
                            onDeleteMemory = viewModel::deleteUserMemory,
                            onDeleteSkill = viewModel::deleteSkill,
                            onClearHistory = viewModel::clearHistory,
                            onClearLogs = viewModel::clearDiagnosticLogs,
                            modifier = Modifier.weight(1f)
                        )

                        SkyRootTab.ENGINE -> EngineScreen(
                            settings = settings,
                            health = health,
                            onUpdateSettings = viewModel::updateSettings,
                            onToggleWakeWord = { toggleWakeWordWithPermission() },
                            onRefreshHealth = viewModel::refreshHealth,
                            onAutoBootstrapRoot = viewModel::autoBootstrapViaRoot,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        GlowingHudMirrorLayer(
            hud = hudState,
            showInAppTopCircle = !health.overlayGranted && health.micGranted,
            onStopHud = {
                viewModel.stopAgent()
                HudOverlayBus.setPreviewActive(false)
            }
        )
    }
}
