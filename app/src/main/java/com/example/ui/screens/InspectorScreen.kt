package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.AgentRunEntity
import com.example.data.AgentStepEntity
import com.example.data.AppSkillEntity
import com.example.data.UserMemoryEntity
import com.example.model.DiagnosticLogEntry
import com.example.model.UiTreeSnapshot
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralVision
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.LimeLocal
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.SkyCloud
import com.example.ui.theme.SurfaceBorder
import com.example.ui.theme.SurfaceDark
import com.example.ui.theme.SurfaceElevated
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun InspectorScreen(
    recentRuns: List<AgentRunEntity>,
    savedSkills: List<AppSkillEntity> = emptyList(),
    userMemories: List<UserMemoryEntity> = emptyList(),
    liveTree: UiTreeSnapshot?,
    diagnosticLogs: List<DiagnosticLogEntry>,
    observeSteps: (Long) -> Flow<List<AgentStepEntity>>,
    onCaptureLiveTree: () -> Unit,
    onReplayGoal: (String) -> Unit,
    onAddMemory: (alias: String, value: String, category: String) -> Unit = { _, _, _ -> },
    onDeleteMemory: (Long) -> Unit = {},
    onDeleteSkill: (Long) -> Unit = {},
    onClearHistory: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedRun by remember { mutableStateOf<AgentRunEntity?>(null) }

    if (selectedRun != null) {
        BackHandler { selectedRun = null }
        val steps by observeSteps(selectedRun!!.id).collectAsState(initial = emptyList())
        RunDetailInspector(
            run = selectedRun!!,
            steps = steps,
            onBack = { selectedRun = null },
            onReplay = {
                val g = selectedRun!!.goal
                selectedRun = null
                onReplayGoal(g)
            },
            modifier = modifier
        )
        return
    }

    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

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
                Card(
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, SurfaceBorder),
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Live Diagnostic Console (${diagnosticLogs.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = CyanPulse
                                )
                                Text(
                                    text = "Real-time Root su, Accessibility, Router & Execution logs.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = onClearLogs,
                                modifier = Modifier.testTag("clear_diag_logs_button")
                            ) {
                                Icon(Icons.Filled.DeleteOutline, "Clear logs", tint = AmberWarn)
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ObsidianBg,
                            border = BorderStroke(1.dp, SurfaceBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (diagnosticLogs.isEmpty()) {
                                    Text(
                                        text = "No logs recorded yet.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    diagnosticLogs.take(18).forEach { log ->
                                        val lvlColor = when (log.level) {
                                            "ERR" -> CoralVision
                                            "WARN" -> AmberWarn
                                            else -> LimeLocal
                                        }
                                        Text(
                                            text = "${timeFmt.format(Date(log.timestampMs))} [${log.tag}] ${log.message}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = lvlColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, SurfaceBorder),
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Live Stripped XML Inspector",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = CyanPulse
                                )
                                Text(
                                    text = "Zero-lag compact node tree sent to Local & Cloud models.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = onCaptureLiveTree,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CyanPulse,
                                    contentColor = ObsidianBg
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("dump_live_tree_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AccountTree,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Dump", fontWeight = FontWeight.Bold)
                            }
                        }

                        if (liveTree != null) {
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
                                        text = "${liveTree.source} · ${liveTree.captureMs}ms · ${liveTree.nodes.size} nodes",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = LimeLocal
                                    )
                                    Text(
                                        text = liveTree.toPromptPayload(maxNodes = 16),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                PersistentBrainCard(
                    savedSkills = savedSkills,
                    userMemories = userMemories,
                    onReplaySkill = onReplayGoal,
                    onDeleteSkill = onDeleteSkill,
                    onAddMemory = onAddMemory,
                    onDeleteMemory = onDeleteMemory
                )
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Automation Run History (${recentRuns.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (recentRuns.isNotEmpty()) {
                        IconButton(
                            onClick = onClearHistory,
                            modifier = Modifier.testTag("clear_history_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Clear run history",
                                tint = CoralVision,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            if (recentRuns.isEmpty()) {
                item {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, SurfaceBorder),
                        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = null,
                                tint = CyanPulse,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = "No Skydive Traces Yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Run a task from the Cockpit to inspect Local vs Cloud routing decisions, latency metrics, and DSL outputs.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(recentRuns, key = { it.id }) { run ->
                    RunHistoryCard(
                        run = run,
                        onClick = { selectedRun = run }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun RunHistoryCard(
    run: AgentRunEntity,
    onClick: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()) }
    val statusColor = when (run.status) {
        "COMPLETED", "FINISHED" -> LimeLocal
        "ERROR" -> CoralVision
        else -> CyanPulse
    }

    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorder),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("run_history_card_${run.id}")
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
                Text(
                    text = "${run.status} · ${run.routingMode}",
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
                Text(
                    text = formatter.format(Date(run.startedAtMs)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = run.goal,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "⚡ ${run.localSteps} Local",
                    style = MaterialTheme.typography.labelSmall,
                    color = LimeLocal
                )
                Text(
                    text = "☁️ ${run.cloudSteps} Cloud",
                    style = MaterialTheme.typography.labelSmall,
                    color = SkyCloud
                )
                if (run.visionSteps > 0) {
                    Text(
                        text = "👁️ ${run.visionSteps} Vision",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoralVision
                    )
                }
            }
        }
    }
}

@Composable
private fun RunDetailInspector(
    run: AgentRunEntity,
    steps: List<AgentStepEntity>,
    onBack: () -> Unit,
    onReplay: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("trace_detail_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to run list",
                                tint = CyanPulse
                            )
                        }
                        Text(
                            text = run.goal,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = onReplay,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LimeLocal,
                            contentColor = ObsidianBg
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("replay_run_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Re-run", fontWeight = FontWeight.Bold)
                    }
                }
            }

            items(steps, key = { it.id }) { step ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, SurfaceBorder),
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Step ${step.stepNumber} · ${step.brainSource}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = CyanPulse
                            )
                            Text(
                                text = "Exec ${step.executionMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = step.actionSummary,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        if (step.rawJson.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ObsidianBg,
                                border = BorderStroke(1.dp, SurfaceBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = step.rawJson,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LimeLocal,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = SurfaceElevated,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = step.uiTreeSnippet,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersistentBrainCard(
    savedSkills: List<AppSkillEntity>,
    userMemories: List<UserMemoryEntity>,
    onReplaySkill: (String) -> Unit,
    onDeleteSkill: (Long) -> Unit,
    onAddMemory: (alias: String, value: String, category: String) -> Unit,
    onDeleteMemory: (Long) -> Unit
) {
    var aliasInput by remember { mutableStateOf("") }
    var valueInput by remember { mutableStateOf("") }

    Card(
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, SurfaceBorder),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Persistent Brain · Skills (${savedSkills.size}) & Memory (${userMemories.size})",
                style = MaterialTheme.typography.titleMedium,
                color = LimeLocal
            )
            Text(
                text = "Cached macros replay with 0 cloud calls. Aliases (e.g. Ammi → Mom) are injected automatically.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = aliasInput,
                    onValueChange = { aliasInput = it },
                    label = { Text("Alias") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LimeLocal,
                        unfocusedBorderColor = SurfaceBorder
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("memory_alias_input")
                )
                OutlinedTextField(
                    value = valueInput,
                    onValueChange = { valueInput = it },
                    label = { Text("Value") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CyanPulse,
                        unfocusedBorderColor = SurfaceBorder
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("memory_value_input")
                )
            }

            Button(
                onClick = {
                    val a = aliasInput.trim()
                    val v = valueInput.trim()
                    if (a.isNotEmpty() && v.isNotEmpty()) {
                        onAddMemory(a, v, "ALIAS")
                        aliasInput = ""
                        valueInput = ""
                    }
                },
                enabled = aliasInput.isNotBlank() && valueInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LimeLocal,
                    contentColor = ObsidianBg
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("add_memory_button")
            ) {
                Text("Save Memory Alias", fontWeight = FontWeight.Bold)
            }

            if (userMemories.isNotEmpty()) {
                userMemories.take(6).forEach { mem ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, SurfaceBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${mem.aliasKey} → ${mem.resolvedValue}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CyanPulse,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { onDeleteMemory(mem.id) },
                                modifier = Modifier.testTag("delete_memory_${mem.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Delete memory",
                                    tint = CoralVision
                                )
                            }
                        }
                    }
                }
            }

            if (savedSkills.isNotEmpty()) {
                Text(
                    text = "Zero-LLM Saved Skills",
                    style = MaterialTheme.typography.labelMedium,
                    color = SkyCloud
                )
                savedSkills.take(5).forEach { skill ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ObsidianBg,
                        border = BorderStroke(1.dp, SurfaceBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = skill.rawGoalExample,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${skill.packageName.ifBlank { "multi-app" }} · ${skill.successCount}x hits",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LimeLocal
                                )
                            }
                            IconButton(
                                onClick = { onReplaySkill(skill.rawGoalExample) },
                                modifier = Modifier.testTag("replay_skill_${skill.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = "Replay skill",
                                    tint = LimeLocal
                                )
                            }
                            IconButton(
                                onClick = { onDeleteSkill(skill.id) },
                                modifier = Modifier.testTag("delete_skill_${skill.id}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = "Delete skill",
                                    tint = CoralVision
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

