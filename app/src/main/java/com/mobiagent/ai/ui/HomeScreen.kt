package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    ui: AgentUiState,
    onOpenSettings: () -> Unit,
    onOpenTasks: () -> Unit
) {
    val tasks by viewModel.tasks.collectAsState()
    val steps by viewModel.latestSteps.collectAsState()
    val voiceDiag by com.mobiagent.ai.voice.VoiceDiagnostics.snapshot.collectAsState()
    val context = LocalContext.current

    val assistantPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted) viewModel.toggleAssistant(true) else viewModel.onMicDenied()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        Column {
            Text("MobiAgent AI", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "Google Gemini · ${ui.modelId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Approved central circular Assistant ON/OFF control
        val busyState = ui.assistantState == com.mobiagent.ai.assistant.AssistantState.STARTING ||
            ui.assistantState == com.mobiagent.ai.assistant.AssistantState.INITIALIZING ||
            ui.assistantState == com.mobiagent.ai.assistant.AssistantState.RETURNING_TO_LISTENING ||
            ui.assistantState == com.mobiagent.ai.assistant.AssistantState.STOPPING
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Button(
                        onClick = {
                            val turningOn = !ui.assistantOn
                            val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                            val notifMissing = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                                PackageManager.PERMISSION_GRANTED
                            if (turningOn && (!micGranted || notifMissing)) {
                                val permissions = buildList {
                                    if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
                                    if (notifMissing) add(Manifest.permission.POST_NOTIFICATIONS)
                                }.toTypedArray()
                                assistantPermissionLauncher.launch(permissions)
                            } else {
                                viewModel.toggleAssistant(turningOn)
                            }
                        },
                        modifier = Modifier.size(200.dp),
                        shape = CircleShape,
                        contentPadding = PaddingValues(12.dp),
                        colors = when {
                            ui.assistantState == com.mobiagent.ai.assistant.AssistantState.ERROR ||
                                ui.assistantState == com.mobiagent.ai.assistant.AssistantState.PERMISSION_REQUIRED ->
                                ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            ui.assistantOn -> ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                            else -> ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (busyState) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(40.dp),
                                    strokeWidth = 4.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.height(8.dp))
                            }
                            Text(
                                when {
                                    busyState -> if (ui.assistantOn) "STARTING" else "STOPPING"
                                    ui.assistantState == com.mobiagent.ai.assistant.AssistantState.ERROR -> "ERROR"
                                    ui.assistantState == com.mobiagent.ai.assistant.AssistantState.PERMISSION_REQUIRED -> "PERMISSION"
                                    ui.assistantOn -> "ON"
                                    else -> "OFF"
                                },
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (ui.assistantOn) "Tap to stop" else "Tap to start",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
                Text(
                    ui.statusLine,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        ui.assistantState == com.mobiagent.ai.assistant.AssistantState.ERROR ||
                            ui.assistantState == com.mobiagent.ai.assistant.AssistantState.PERMISSION_REQUIRED ->
                            MaterialTheme.colorScheme.error
                        ui.assistantOn -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (ui.assistantState == com.mobiagent.ai.assistant.AssistantState.LISTENING_FOR_WAKE_WORD) {
                    Text(
                        "Say \"Hey Mobi\" — then speak your question. No buttons needed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Mic: ${voiceDiag.audioSource} · ${voiceDiag.engineMode} · level=${"%.2f".format(voiceDiag.lastRms)}" +
                            if (voiceDiag.lastWakeTranscript.isNotBlank()) " · heard: \"${voiceDiag.lastWakeTranscript}\"" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (ui.assistantState == com.mobiagent.ai.assistant.AssistantState.ERROR && voiceDiag.lastError.isNotBlank()) {
                    Text(
                        voiceDiag.lastError,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (ui.thinking || ui.voiceCommandRunning) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Planning and executing…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        if (!ui.hasApiKey) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "Setup needed",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        "Add a Gemini API key in Settings to send commands. Microphone and text controls remain available.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    TextButton(onClick = onOpenSettings) { Text("Open Settings") }
                }
            }
        }

        // Active / latest task card
        val latest = tasks.firstOrNull()
        if (latest != null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Latest task",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            latest.status,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor(latest.status)
                        )
                    }
                    Text(
                        latest.summary.ifBlank { latest.command },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "Risk ${latest.riskLevel} · ${latest.providerId}/${latest.modelId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (latest.outcome.isNotBlank()) {
                        Text("Outcome: ${latest.outcome}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (steps.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        steps.forEach { step -> StepRow(step) }
                    }
                    TextButton(onClick = onOpenTasks) { Text("View all tasks") }
                }
            }
        }

        // Quick action chips (prefill the command field)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(
                onClick = { viewModel.onCommandChange("Search the web for ") },
                label = { Text("Search") }
            )
            AssistChip(
                onClick = { viewModel.onCommandChange("Open app ") },
                label = { Text("Open app") }
            )
            AssistChip(
                onClick = { viewModel.onCommandChange("Create a local note: ") },
                label = { Text("New note") }
            )
        }

        // Conversation
        if (ui.messages.isEmpty()) {
            Text(
                if (ui.assistantOn) "Hands-free is active — say \"Hey Mobi\", or type below." else "Turn Assistant ON to begin. Voice requires microphone permission; text mode never does.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        ui.messages.forEach { message ->
            MessageBubble(message = message, onSpeak = { viewModel.speakMessage(message.text) })
        }

        if (ui.isSpeaking) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Speaking…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = viewModel::stopSpeaking) { Text("Stop speaking") }
            }
        }

        // Input area
        OutlinedTextField(
            value = ui.draftCommand,
            onValueChange = viewModel::onCommandChange,
            label = { Text(if (ui.isListening) "Listening — transcript (editable)" else "Type a command or edit transcript") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            enabled = !ui.thinking
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = viewModel::submitCommand,
                enabled = !ui.thinking && !ui.voiceCommandRunning && ui.draftCommand.isNotBlank()
            ) { Text(if (ui.thinking || ui.voiceCommandRunning) "Working…" else "Send") }
            if (ui.thinking || ui.voiceCommandRunning || ui.isSpeaking || ui.isListening) {
                TextButton(onClick = viewModel::stopTask) { Text("Stop") }
            }
        }

        ui.voiceNotice?.let { notice ->
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun MessageBubble(message: ChatMessage, onSpeak: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (message.fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth(0.9f)
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    if (message.fromUser) "You" else "MobiAgent",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (message.fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!message.fromUser) {
                    TextButton(onClick = onSpeak) { Text("Speak") }
                }
            }
        }
    }
}
