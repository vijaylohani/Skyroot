package com.example.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AgentSettings
import com.example.model.AgentStepTrace
import com.example.model.BrainSource
import com.example.model.ExecutionMode
import com.example.model.SystemHealth
import com.example.service.TopCircleMode
import com.example.service.WakeVoicePhase
import com.example.ui.AgentRunUiState
import com.example.ui.PendingSafetyPrompt
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralVision
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.LimeLocal
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SkyCloud
import com.example.ui.theme.SurfaceBorder
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.SurfaceElevated

private val QUICK_TASKS = listOf(
    "Open Settings",
    "Open Settings and check battery usage",
    "Scroll down and summarize screen",
    "Go Home and open Calculator"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CockpitScreen(
    health: SystemHealth,
    settings: AgentSettings,
    commandInput: String,
    runState: AgentRunUiState,
    pendingSafetyPrompt: PendingSafetyPrompt?,
    isListeningVoice: Boolean,
    wakePhase: WakeVoicePhase,
    topCircleMode: TopCircleMode,
    onCommandChange: (String) -> Unit,
    onSelectExecutionMode: (ExecutionMode) -> Unit,
    onRunAgent: (String) -> Unit,
    onStopAgent: () -> Unit,
    onVoiceTrigger: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onRefreshHealth: () -> Unit,
    onAutoBootstrapRoot: () -> Unit,
    onResolveSafety: (Boolean) -> Unit,
    onOpenEngineSetup: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isRunning = runState is AgentRunUiState.Running
    val steps = when (runState) {
        is AgentRunUiState.Running -> runState.steps
        is AgentRunUiState.Completed -> runState.steps
        is AgentRunUiState.Error -> runState.steps
        AgentRunUiState.Idle -> emptyList()
    }
    val bridgeMissingForDrive = settings.executionMode == ExecutionMode.DRIVE &&
        !health.persistentShellActive &&
        !health.accessibilityEnabled

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                HeroTelemetryCard(
                    health = health,
                    settings = settings,
                    wakePhase = wakePhase,
                    topCircleMode = topCircleMode,
                    onRefreshHealth = onRefreshHealth,
                    onToggleWakeWord = onToggleWakeWord,
                    onOpenEngineSetup = onOpenEngineSetup
                )
            }

            if (bridgeMissingForDrive) {
                item {
                    BridgeSetupAlertCard(
                        isRooted = health.isRooted,
                        onAutoBootstrapRoot = onAutoBootstrapRoot,
                        onOpenAccessibility = {
                            context.startActivity(
                                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        onSwitchDryRun = { onSelectExecutionMode(ExecutionMode.DRY_RUN) }
                    )
                }
            }

            if (pendingSafetyPrompt != null) {
                item {
                    SafetyGatePromptCard(
                        prompt = pendingSafetyPrompt,
                        onApprove = { onResolveSafety(true) },
                        onCancel = { onResolveSafety(false) }
                    )
                }
            }

            item {
                CommandLaunchCard(
                    commandInput = commandInput,
                    executionMode = settings.executionMode,
                    isRunning = isRunning,
                    isListeningVoice = isListeningVoice,
                    onCommandChange = onCommandChange,
                    onSelectExecutionMode = onSelectExecutionMode,
                    onRunAgent = { onRunAgent(commandInput) },
                    onStopAgent = onStopAgent,
                    onVoiceTrigger = onVoiceTrigger
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Quick Freefall Presets (Tap to run)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QUICK_TASKS.forEachIndexed { idx, preset ->
                            AssistChip(
                                onClick = {
                                    onCommandChange(preset)
                                    onRunAgent(preset)
                                },
                                label = {
                                    Text(
                                        text = preset,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Bolt,
                                        contentDescription = null,
                                        tint = LimeLocal,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                colors = AssistChipDefaults.assistChipColors(
                                    containerColor = SurfaceElevated,
                                    labelColor = MaterialTheme.colorScheme.onSurface
                                ),
                                border = BorderStroke(1.dp, SurfaceBorder),
                                modifier = Modifier.testTag("quick_preset_chip_$idx")
                            )
                        }
                    }
                }
            }

            item {
                RunStatusBanner(
                    runState = runState,
                    onOpenEngineSetup = onOpenEngineSetup
                )
            }

            if (steps.isNotEmpty()) {
                item {
                    Text(
                        text = "Streaming Execution Steps (${steps.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
                items(steps, key = { "${it.stepNumber}_${it.timestampMs}" }) { step ->
                    StepTraceCard(step = step)
                }
            } else if (runState is AgentRunUiState.Idle) {
                item {
                    ArchitectureSummaryCard()
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeroTelemetryCard(
    health: SystemHealth,
    settings: AgentSettings,
    wakePhase: WakeVoicePhase,
    topCircleMode: TopCircleMode,
    onRefreshHealth: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onOpenEngineSetup: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(1.dp, SurfaceBorder),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Image(
                painter = painterResource(id = R.drawable.img_hero_banner),
                contentDescription = "SkyRoot neural telemetry background",
                contentScale = ContentScale.Crop,
                alpha = 0.42f,
                modifier = Modifier.matchParentSize()
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                ObsidianBg.copy(alpha = 0.55f),
                                ObsidianBg.copy(alpha = 0.90f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SKYROOT · FREEFALL ANDROID",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanPulse
                        )
                        Text(
                            text = "Streaming Voice & Root Agent",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    IconButton(
                        onClick = onRefreshHealth,
                        modifier = Modifier.testTag("refresh_health_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = "Refresh subsystem health",
                            tint = CyanPulse,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(
                        label = if (health.persistentShellActive) "su ${health.suLatencyMs ?: 0}ms" else "Standard",
                        active = health.persistentShellActive || health.accessibilityEnabled,
                        activeColor = LimeLocal,
                        onClick = onOpenEngineSetup
                    )
                    StatusPill(
                        label = if (health.accessibilityEnabled) "Fast A11y On" else "A11y Off",
                        active = health.accessibilityEnabled,
                        activeColor = CyanPulse,
                        onClick = onOpenEngineSetup
                    )
                    StatusPill(
                        label = if (health.overlayGranted) "HUD Ready" else "HUD Off",
                        active = health.overlayGranted,
                        activeColor = SkyCloud,
                        onClick = onOpenEngineSetup
                    )
                    StatusPill(
                        label = if (health.localLlmOnline) "⚡ Local ${health.localLlmLatencyMs ?: 0}ms" else "Local Offline",
                        active = health.localLlmOnline,
                        activeColor = LimeLocal,
                        onClick = onOpenEngineSetup
                    )
                    StatusPill(
                        label = when {
                            !health.micGranted -> "Enable Mic Circle"
                            wakePhase == WakeVoicePhase.CAPTURING_COMMAND -> "✦ Command Caught"
                            !settings.wakeWordEnabled || topCircleMode == TopCircleMode.HIDDEN -> "Mic Circle: Off"
                            topCircleMode == TopCircleMode.DIM_IDLE -> "Mic Circle: Dim"
                            else -> "Mic Circle: Dark"
                        },
                        active = health.micGranted && settings.wakeWordEnabled && topCircleMode == TopCircleMode.LISTENING,
                        activeColor = CyanPulse,
                        onClick = onToggleWakeWord
                    )
                }

                Text(
                    text = "Mode: ${settings.executionMode.title} · Router: ${settings.routingMode.title} · Safety Gate ${if (settings.safetyGateEnabled) "On" else "Off"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BridgeSetupAlertCard(
    isRooted: Boolean,
    onAutoBootstrapRoot: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onSwitchDryRun: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.dp, AmberWarn),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Drive Mode Needs Root su or AccessibilityService",
                style = MaterialTheme.typography.titleMedium,
                color = AmberWarn
            )
            Text(
                text = "Screen taps cannot inject until Accessibility is enabled (or switch to Dry-Run Mode to preview Freefall target boxes safely anywhere).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ObsidianBg,
                border = BorderStroke(1.dp, SurfaceBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "• Pixel / Android 12+: Downloaded apps → SkyRoot Fast UI Bridge → On.\n" +
                        "• Older Android / Samsung / Xiaomi / Vivo / Oppo: Do NOT open Vision, Hearing, or Interaction! Open \"Installed apps\" (or \"Downloaded services\" / \"More downloaded services\") → SkyRoot Fast UI Bridge → Turn On → Allow.\n" +
                        "• Toggle grayed out? Tap App Info → ⋮ menu → Allow restricted settings.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (isRooted) {
                    Button(
                        onClick = onAutoBootstrapRoot,
                        colors = ButtonDefaults.buttonColors(containerColor = LimeLocal, contentColor = ObsidianBg),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Root Auto-Enable", fontWeight = FontWeight.Bold)
                    }
                }
                OutlinedButton(
                    onClick = onOpenAccessibility,
                    border = BorderStroke(1.dp, CyanPulse),
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Filled.AccessibilityNew, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Enable A11y")
                }
                OutlinedButton(
                    onClick = onSwitchDryRun,
                    border = BorderStroke(1.dp, LimeLocal),
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Use Dry-Run", color = LimeLocal)
                }
            }
        }
    }
}

@Composable
private fun SafetyGatePromptCard(
    prompt: PendingSafetyPrompt,
    onApprove: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.5.dp, AmberWarn),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Filled.Security, null, tint = AmberWarn)
                Text(
                    text = "Freefall Safety Gate",
                    style = MaterialTheme.typography.titleMedium,
                    color = AmberWarn
                )
            }
            Text(
                text = "${prompt.warningReason}\nAction: ${prompt.actionSummary}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onApprove,
                    colors = ButtonDefaults.buttonColors(containerColor = LimeLocal, contentColor = ObsidianBg),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Approve Step", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onCancel,
                    border = BorderStroke(1.dp, CoralVision),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Text("Cancel Run", color = CoralVision)
                }
            }
        }
    }
}

@Composable
private fun StatusPill(
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    val border = if (active) activeColor.copy(alpha = 0.65f) else AmberWarn.copy(alpha = 0.45f)
    val dot = if (active) activeColor else AmberWarn
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = ObsidianBg.copy(alpha = 0.78f),
        border = BorderStroke(1.dp, border)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dot)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommandLaunchCard(
    commandInput: String,
    executionMode: ExecutionMode,
    isRunning: Boolean,
    isListeningVoice: Boolean,
    onCommandChange: (String) -> Unit,
    onSelectExecutionMode: (ExecutionMode) -> Unit,
    onRunAgent: () -> Unit,
    onStopAgent: () -> Unit,
    onVoiceTrigger: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, SurfaceBorder),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ExecutionMode.entries.forEach { mode ->
                    FilterChip(
                        selected = executionMode == mode,
                        onClick = { onSelectExecutionMode(mode) },
                        label = { Text(mode.title) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyanPulse.copy(alpha = 0.22f),
                            selectedLabelColor = CyanPulse
                        ),
                        modifier = Modifier.testTag("exec_mode_${mode.name}")
                    )
                }
            }

            Text(
                text = when (executionMode) {
                    ExecutionMode.DRIVE -> "Live mode: actually opens apps, taps & swipes on your phone."
                    ExecutionMode.DRY_RUN -> "Preview only: draws boxes & pointers without tapping or opening real apps."
                    ExecutionMode.GUIDE -> "Guide only: shows target highlights for you to tap manually."
                    ExecutionMode.BACKGROUND -> "Background mode: triggers Accessibility clicks without touch gestures."
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (executionMode == ExecutionMode.DRIVE) LimeLocal else AmberWarn
            )

            OutlinedTextField(
                value = commandInput,
                onValueChange = onCommandChange,
                placeholder = {
                    Text(
                        text = stringResource(R.string.cmd_placeholder),
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                minLines = 2,
                maxLines = 4,
                trailingIcon = {
                    IconButton(
                        onClick = onVoiceTrigger,
                        modifier = Modifier.testTag("voice_trigger_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Mic,
                            contentDescription = stringResource(R.string.btn_voice_trigger),
                            tint = if (isListeningVoice) CoralVision else CyanPulse,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = CyanPulse,
                    unfocusedBorderColor = SurfaceBorder,
                    focusedContainerColor = ObsidianBg,
                    unfocusedContainerColor = ObsidianBg
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("command_input_field")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = if (isRunning) onStopAgent else onRunAgent,
                    enabled = isRunning || commandInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isRunning) CoralVision else CyanPulse,
                        contentColor = ObsidianBg
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag(if (isRunning) "stop_agent_button" else "run_agent_button")
                ) {
                    Icon(
                        imageVector = if (isRunning) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isRunning) stringResource(R.string.btn_stop_agent) else stringResource(R.string.btn_launch_agent),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun RunStatusBanner(
    runState: AgentRunUiState,
    onOpenEngineSetup: () -> Unit
) {
    when (runState) {
        AgentRunUiState.Idle -> Unit
        is AgentRunUiState.Running -> {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, CyanPulse.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        color = CyanPulse,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(22.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${runState.currentBrain.badgeText} · ${runState.goal}",
                            style = MaterialTheme.typography.titleMedium,
                            color = CyanPulse,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = runState.routerNote,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        is AgentRunUiState.Completed -> {
            val isPreview = runState.summary.startsWith("Preview only", ignoreCase = true) ||
                runState.steps.any { it.outcomeDetail.startsWith("[DRY-RUN]") || it.outcomeDetail.startsWith("[GUIDE]") }
            val hasFailedStep = runState.steps.any { !it.outcomeOk }
            val bannerAccent = when {
                hasFailedStep -> AmberWarn
                isPreview -> SkyCloud
                else -> LimeLocal
            }
            val bannerTitle = when {
                hasFailedStep -> "Finished with Warning (${runState.steps.size} steps)"
                isPreview -> "Preview Only — No Real Apps Opened"
                else -> "Executed (${runState.steps.size} steps)"
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, bannerAccent.copy(alpha = 0.70f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = bannerTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = bannerAccent
                    )
                    Text(
                        text = runState.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        is AgentRunUiState.Error -> {
            val isStuck = runState.message.startsWith("Stuck:", ignoreCase = true)
            val needsEngineSwitch = runState.message.contains("App Check", ignoreCase = true) ||
                runState.message.contains("quota", ignoreCase = true) ||
                runState.message.contains("Engine", ignoreCase = true)
            val needsA11y = runState.message.contains("Accessibility", ignoreCase = true) ||
                runState.message.contains("Enable A11y", ignoreCase = true)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceElevated,
                border = BorderStroke(1.dp, if (isStuck) AmberWarn else CoralVision),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (isStuck) "Agent Stuck" else "Execution Blocked / Error",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isStuck) AmberWarn else CoralVision
                    )
                    Text(
                        text = runState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (needsA11y) {
                        val ctx = LocalContext.current
                        OutlinedButton(
                            onClick = {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            },
                            border = BorderStroke(1.dp, LimeLocal),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("error_open_a11y_button")
                        ) {
                            Text("Enable Accessibility Service", color = LimeLocal)
                        }
                    }
                    if (needsEngineSwitch) {
                        OutlinedButton(
                            onClick = onOpenEngineSetup,
                            border = BorderStroke(1.dp, CyanPulse),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("error_open_engine_button")
                        ) {
                            Text("Open Engine Tab (Switch Backend / Model)", color = CyanPulse)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepTraceCard(step: AgentStepTrace) {
    val (accent, icon) = when {
        !step.outcomeOk -> CoralVision to Icons.Filled.ErrorOutline
        step.brainSource == BrainSource.LOCAL -> LimeLocal to Icons.Filled.Bolt
        step.brainSource == BrainSource.CLOUD -> SkyCloud to Icons.Filled.Cloud
        step.brainSource == BrainSource.VISION -> CoralVision to Icons.Filled.Visibility
        else -> CyanPulse to Icons.Filled.Terminal
    }
    Card(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (step.outcomeOk) SurfaceBorder else CoralVision.copy(alpha = 0.6f)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = step.brainSource.label,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Step ${step.stepNumber} · ${step.brainSource.badgeText}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = if (step.outcomeOk) Icons.Filled.CheckCircle else Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = if (step.outcomeOk) LimeLocal else CoralVision,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "${step.executionMs}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = step.outcomeDetail,
                style = MaterialTheme.typography.bodyLarge,
                color = if (step.outcomeOk) MaterialTheme.colorScheme.onSurface else CoralVision
            )
            Text(
                text = "DSL: ${step.action.rawJson.ifBlank { step.action.action }} · ${step.nodeCount} XML nodes",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ArchitectureSummaryCard() {
    Card(
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, SurfaceBorder),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Freefall Architecture on Rooted Android",
                style = MaterialTheme.typography.titleMedium,
                color = CyanPulse
            )
            Text(
                text = "• Streaming DSL: Actions (`open`, `find`, `tap`, `type`) execute line-by-line during generation.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "• Modes: Drive, Dry-Run (glowing target boxes), Guide, and Background Accessibility clicks.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "• Safety & Kill Switch: Risky-action gate + Volume-Down double-press + screen-touch auto-pause.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
