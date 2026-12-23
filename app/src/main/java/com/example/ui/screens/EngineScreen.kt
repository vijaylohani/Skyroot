package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.ai.AppCheckDiagnostics
import com.example.ai.applyManualDebugToken
import com.example.model.AgentSettings
import com.example.model.CloudProvider
import com.example.model.ExecutionMode
import com.example.model.GeminiModelTier
import com.example.model.LocalModelPreset
import com.example.model.RoutingMode
import com.example.model.SystemHealth
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.LimeLocal
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SkyCloud
import com.example.ui.theme.SurfaceBorder
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.SurfaceElevated

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EngineScreen(
    settings: AgentSettings,
    health: SystemHealth,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onToggleWakeWord: () -> Unit,
    onRefreshHealth: () -> Unit,
    onAutoBootstrapRoot: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val termuxCmd = "./llama-server -m ~/models/${settings.localPreset.ggufFilename} --host 127.0.0.1 --port 8080 -c 2048 -t 4"

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                SectionCard(title = "1. Local Tiny LLM (Termux / llama.cpp)", accent = LimeLocal) {
                    Text(
                        text = "Run Qwen2.5 or SmolLM2 locally on your rooted phone for fast offline taps & safety checks.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LocalModelPreset.entries.forEach { preset ->
                            val selected = settings.localPreset == preset
                            Surface(
                                onClick = { onUpdateSettings { it.copy(localPreset = preset) } },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) SurfaceElevated else ObsidianBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) LimeLocal else SurfaceBorder
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("preset_${preset.name}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${preset.displayName} (${preset.quant})",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (selected) LimeLocal else MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = preset.note,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = preset.ramFootprint,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = CyanPulse
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = settings.localServerUrl,
                        onValueChange = { url -> onUpdateSettings { it.copy(localServerUrl = url) } },
                        label = { Text("Local OpenAI Endpoint") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = LimeLocal,
                            unfocusedBorderColor = SurfaceBorder
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("local_server_url_field")
                    )

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, SurfaceBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Termux Server Command",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanPulse
                            )
                            Text(
                                text = termuxCmd,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("llama-server", termuxCmd))
                                        Toast.makeText(context, "Termux command copied", Toast.LENGTH_SHORT).show()
                                    },
                                    border = BorderStroke(1.dp, CyanPulse),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("copy_termux_cmd_button")
                                ) {
                                    Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Copy Cmd")
                                }
                                Button(
                                    onClick = onRefreshHealth,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = LimeLocal,
                                        contentColor = ObsidianBg
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("ping_local_llm_button")
                                ) {
                                    Icon(Icons.Filled.NetworkPing, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Ping Local", fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(
                                text = "Status: ${health.localLlmInfo}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (health.localLlmOnline) LimeLocal else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                SectionCard(title = "2. Freefall Streaming Brain & Safety", accent = SkyCloud) {
                    Text(
                        text = "Execution Mode",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ExecutionMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.executionMode == mode,
                                onClick = { onUpdateSettings { it.copy(executionMode = mode) } },
                                label = { Text(mode.title) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = LimeLocal.copy(alpha = 0.2f),
                                    selectedLabelColor = LimeLocal
                                )
                            )
                        }
                    }
                    Text(
                        text = settings.executionMode.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(
                        text = "Routing Strategy",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RoutingMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.routingMode == mode,
                                onClick = { onUpdateSettings { it.copy(routingMode = mode) } },
                                label = { Text(mode.title) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = CyanPulse.copy(alpha = 0.2f),
                                    selectedLabelColor = CyanPulse
                                ),
                                modifier = Modifier.testTag("routing_mode_${mode.name}")
                            )
                        }
                    }

                    SettingToggleRow(
                        title = "XML-First, Vision-Second (540p)",
                        subtitle = "Stream compact UI nodes first; send 540p frame only if XML is empty",
                        checked = settings.xmlFirstVisionSecond,
                        testTag = "toggle_vision_fallback",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(xmlFirstVisionSecond = v) } }
                    )
                    SettingToggleRow(
                        title = "Change-Gated Capture",
                        subtitle = "Skip redundant cloud calls when screen UI tree/pixels did not change",
                        checked = settings.changeGatedCapture,
                        testTag = "toggle_change_gated",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(changeGatedCapture = v) } }
                    )
                    SettingToggleRow(
                        title = "Code-Level Safety Gate",
                        subtitle = "Pause and require confirmation before pay/send/delete/reset actions",
                        checked = settings.safetyGateEnabled,
                        testTag = "toggle_safety_gate",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(safetyGateEnabled = v) } }
                    )
                    SettingToggleRow(
                        title = "Spoken Replies & Earcons (TTS)",
                        subtitle = "Play subtle wake/tap/done sounds and short spoken completion replies",
                        checked = settings.voiceRepliesEnabled,
                        testTag = "toggle_voice_replies",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(voiceRepliesEnabled = v) } }
                    )
                    SettingToggleRow(
                        title = "Privacy Shield (Mask Passwords / UPI)",
                        subtitle = "Redact PIN/OTP/card numbers and block Vision screenshots on banking apps",
                        checked = settings.privacyShieldEnabled,
                        testTag = "toggle_privacy_shield",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(privacyShieldEnabled = v) } }
                    )

                    Text(
                        text = "Planner Backend",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CloudProvider.entries.forEach { provider ->
                            FilterChip(
                                selected = settings.cloudProvider == provider,
                                onClick = { onUpdateSettings { it.copy(cloudProvider = provider) } },
                                label = { Text(provider.title) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = SkyCloud.copy(alpha = 0.22f),
                                    selectedLabelColor = SkyCloud
                                ),
                                modifier = Modifier.testTag("cloud_provider_${provider.name}")
                            )
                        }
                    }

                    if (settings.cloudProvider == CloudProvider.GEMINI_FLASH) {
                        Text(
                            text = "Gemini Free-Tier Model",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GeminiModelTier.entries.forEach { tier ->
                                FilterChip(
                                    selected = settings.geminiModelTier == tier,
                                    onClick = { onUpdateSettings { it.copy(geminiModelTier = tier) } },
                                    label = { Text(tier.title) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = LimeLocal.copy(alpha = 0.2f),
                                        selectedLabelColor = LimeLocal
                                    ),
                                    modifier = Modifier.testTag("gemini_tier_${tier.name}")
                                )
                            }
                        }
                        Text(
                            text = "${settings.geminiModelTier.modelId} · ${settings.geminiModelTier.note}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "App Check: ${AppCheckDiagnostics.lastStatus}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (AppCheckDiagnostics.hasVerifiedDebugToken) LimeLocal else MaterialTheme.colorScheme.error
                        )
                        if (BuildConfig.DEBUG && !AppCheckDiagnostics.hasVerifiedDebugToken) {
                            var manualToken by remember { mutableStateOf("") }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = manualToken,
                                    onValueChange = { manualToken = it },
                                    label = { Text("Optional App Check Debug Token") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        val ok = applyManualDebugToken(context, manualToken)
                                        Toast.makeText(
                                            context,
                                            if (ok) "Debug token applied" else "Enter valid token",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        if (ok) {
                                            manualToken = ""
                                            onRefreshHealth()
                                        }
                                    },
                                    enabled = manualToken.isNotBlank(),
                                    modifier = Modifier.height(48.dp)
                                ) {
                                    Text("Apply")
                                }
                            }
                        }
                    } else if (settings.cloudProvider == CloudProvider.TERMUX_WS) {
                        OutlinedTextField(
                            value = settings.termuxWsUrl,
                            onValueChange = { v -> onUpdateSettings { it.copy(termuxWsUrl = v) } },
                            label = { Text("Termux / Laptop Python Brain WebSocket") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else if (settings.cloudProvider == CloudProvider.GROQ_OPENAI) {
                        OutlinedTextField(
                            value = settings.customCloudUrl,
                            onValueChange = { v -> onUpdateSettings { it.copy(customCloudUrl = v) } },
                            label = { Text("SSE Endpoint URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = settings.customCloudModel,
                            onValueChange = { v -> onUpdateSettings { it.copy(customCloudModel = v) } },
                            label = { Text("Model ID (e.g. llama-3.3-70b-versatile)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = settings.customCloudApiKey,
                            onValueChange = { v -> onUpdateSettings { it.copy(customCloudApiKey = v) } },
                            label = { Text("Optional API Key (stored locally)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            item {
                SectionCard(title = "3. Root Privileges, Touch Pause & HUD", accent = CyanPulse) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, SurfaceBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Do you need a rooted device?",
                                style = MaterialTheme.typography.labelMedium,
                                color = CyanPulse
                            )
                            Text(
                                text = "• Non-Rooted: Turn on Accessibility below for live UI reading, real gesture taps/swipes, typing, and Dry-Run/Guide overlays.\n" +
                                    "• Older Android / Samsung / MIUI / Vivo / Oppo: Skip Vision, Hearing, and Interaction — go to \"Installed apps\" / \"Downloaded services\" / \"More downloaded services\" → SkyRoot Fast UI Bridge → On → Allow.\n" +
                                    "• Restricted setting grayed out? Open App Info below → ⋮ → Allow restricted settings.\n" +
                                    "• Rooted (su): Unlocks 1-tap auto-setup, ultra-fast persistent su shell taps (~20ms), and /dev/input touch auto-pause.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Button(
                        onClick = onAutoBootstrapRoot,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LimeLocal,
                            contentColor = ObsidianBg
                        ),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("root_auto_bootstrap_button")
                    ) {
                        Icon(Icons.Filled.AdminPanelSettings, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Root Auto-Enable A11y + Overlay + Mic", fontWeight = FontWeight.Bold)
                    }

                    SettingToggleRow(
                        title = "Persistent su Shell Pipe",
                        subtitle = health.rootMessage,
                        checked = settings.usePersistentSuShell,
                        testTag = "toggle_persistent_su",
                        onCheckedChange = { v ->
                            onUpdateSettings { it.copy(usePersistentSuShell = v) }
                            onRefreshHealth()
                        }
                    )
                    SettingToggleRow(
                        title = "Touch-Intervene Auto-Pause",
                        subtitle = "Root /dev/input/event* listener pauses agent when you touch screen",
                        checked = settings.touchPauseEnabled,
                        testTag = "toggle_touch_pause",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(touchPauseEnabled = v) } }
                    )
                    SettingToggleRow(
                        title = "Volume-Down Double-Press Kill Switch",
                        subtitle = "Double-press Volume Down (Esc twice) to halt; hold 650ms for Voice",
                        checked = settings.volumeDoublePressStop,
                        testTag = "toggle_volume_trigger",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(volumeDoublePressStop = v) } }
                    )
                    SettingToggleRow(
                        title = "Glowing Edge Overlay",
                        subtitle = "Animated neon border around screen while agent is active",
                        checked = settings.glowingEdgeEnabled,
                        testTag = "toggle_glowing_edge",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(glowingEdgeEnabled = v) } }
                    )
                    SettingToggleRow(
                        title = "Compact HUD Status Dot",
                        subtitle = "Tiny pulsing indicator dot & stop button at top-right of screen",
                        checked = settings.liveBrainPillEnabled,
                        testTag = "toggle_brain_pill",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(liveBrainPillEnabled = v) } }
                    )
                    SettingToggleRow(
                        title = "Visible Touch Pointers & Swipe Arrows",
                        subtitle = "Show neon cursor dot, coordinate tags, tap rings & swipe trajectories",
                        checked = settings.tapRippleEnabled,
                        testTag = "toggle_tap_ripple",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(tapRippleEnabled = v) } }
                    )
                    SettingToggleRow(
                        title = "Top-Right Audiometer Mic Circle",
                        subtitle = if (health.micGranted) {
                            "Dark circle at top-right vibrates like an audiometer as you speak & runs commands directly · Tap = Dim · 10s dim = Hide"
                        } else {
                            "Tap to grant Microphone permission for the top-right audiometer listening circle"
                        },
                        checked = settings.wakeWordEnabled && health.micGranted,
                        testTag = "toggle_wake_word_chhotu",
                        onCheckedChange = { onToggleWakeWord() }
                    )
                    SettingToggleRow(
                        title = "Floating Mic Orb",
                        subtitle = "Persistent draggable mic orb over all apps",
                        checked = settings.floatingMicOrbEnabled,
                        testTag = "toggle_floating_mic",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(floatingMicOrbEnabled = v) } }
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                context.startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            },
                            border = BorderStroke(1.dp, CyanPulse),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_accessibility_settings_button")
                        ) {
                            Icon(Icons.Filled.AccessibilityNew, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (health.accessibilityEnabled) "A11y On" else "Accessibility")
                        }

                        OutlinedButton(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    "package:${context.packageName}".toUri()
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            },
                            border = BorderStroke(1.dp, SkyCloud),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_overlay_settings_button")
                        ) {
                            Icon(Icons.Filled.Layers, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (health.overlayGranted) "HUD Granted" else "Overlay")
                        }

                        OutlinedButton(
                            onClick = {
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    "package:${context.packageName}".toUri()
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(intent)
                            },
                            border = BorderStroke(1.dp, LimeLocal),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("open_app_info_button")
                        ) {
                            Text("App Info (Restricted)", color = LimeLocal)
                        }
                    }
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, SurfaceBorder),
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Filled.Terminal, null, tint = LimeLocal, modifier = Modifier.size(20.dp))
                        Text(
                            text = "SkyRoot · Freefall-Inspired Open-Source Rooted Android Agent (MIT)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    accent: Color,
    content: @Composable () -> Unit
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = accent
            )
            content()
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = ObsidianBg,
                checkedTrackColor = CyanPulse
            ),
            modifier = Modifier.testTag(testTag)
        )
    }
}
