package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.tasks.TaskEntity as QueuedTaskEntity

@Composable
fun TasksScreen(viewModel: HomeViewModel, ui: AgentUiState, onOpenHome: () -> Unit) {
    val tasks by viewModel.tasks.collectAsState()
    val queued by viewModel.queuedTasks.collectAsState()
    val selectedSteps by viewModel.selectedSteps.collectAsState()
    var expandedId by remember { mutableLongStateOf(-1L) }
    var queueInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tasks & History",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (tasks.isNotEmpty()) {
                TextButton(onClick = viewModel::clearHistory) { Text("Clear history") }
            }
        }

        ui.dataNotice?.let { notice ->
            Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        // Persistent retry/backoff queue
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Persistent Task Queue", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Queue survives app restarts. Same active goal is deduplicated; failures retry with exponential backoff up to max attempts; " +
                        "interrupted running tasks are recovered on app start; completion/failure posts a local notification when allowed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = queueInput,
                    onValueChange = { queueInput = it },
                    label = { Text("Queue a task goal") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 1
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { viewModel.enqueueTask(queueInput); queueInput = "" },
                        enabled = queueInput.isNotBlank()
                    ) { Text("Enqueue") }
                    OutlinedButton(
                        onClick = viewModel::runNextQueuedTask,
                        enabled = queued.any { it.status == QueuedTaskEntity.STATUS_QUEUED } && !ui.thinking
                    ) { Text("Run next due") }
                    if (queued.isNotEmpty()) {
                        TextButton(onClick = viewModel::clearQueue) { Text("Clear queue") }
                    }
                }
                ui.queueNotice?.let { notice ->
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
                if (queued.isEmpty()) {
                    Text("No queued tasks.", style = MaterialTheme.typography.bodySmall)
                }
                queued.forEach { task ->
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("#${task.id} ${task.goal.take(80)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            Text(task.status, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = statusColor(task.status))
                        }
                        Text(
                            "Attempts ${task.attempts}/${task.maxAttempts} · priority ${task.priority}" +
                                if (task.nextRunAt > System.currentTimeMillis()) " · next retry in ${(task.nextRunAt - System.currentTimeMillis()) / 1000}s" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (task.errorMessage.isNotBlank()) {
                            Text("Last error: ${task.errorMessage}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (task.resultSummary.isNotBlank()) {
                            Text("Result: ${task.resultSummary}", style = MaterialTheme.typography.labelSmall)
                        }
                        if (task.status == QueuedTaskEntity.STATUS_QUEUED || task.status == QueuedTaskEntity.STATUS_RUNNING || task.status == QueuedTaskEntity.STATUS_BLOCKED) {
                            TextButton(onClick = { viewModel.cancelQueuedTask(task.id) }) { Text("Cancel task") }
                        }
                    }
                }
            }
        }

        if (tasks.isEmpty()) {
            Text("No command tasks yet.", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Send a command from Chat and its step-by-step timeline, verification, and outcome will appear here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onOpenHome) { Text("Go to Chat") }
        }

        tasks.forEach { task ->
            val expanded = expandedId == task.id
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            task.summary.ifBlank { task.command },
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            task.status,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor(task.status)
                        )
                    }
                    Text("Command: ${task.command}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Risk: ${task.riskLevel} · ${task.providerId}/${task.modelId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (task.outcome.isNotBlank()) {
                        Text("Outcome: ${task.outcome}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row {
                        TextButton(onClick = {
                            if (expanded) {
                                expandedId = -1L
                                viewModel.selectTask(null)
                            } else {
                                expandedId = task.id
                                viewModel.selectTask(task.id)
                            }
                        }) { Text(if (expanded) "Hide steps" else "Show steps") }
                        TextButton(onClick = {
                            if (expandedId == task.id) expandedId = -1L
                            viewModel.deleteTask(task.id)
                        }) { Text("Delete") }
                    }
                    if (expanded) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        if (selectedSteps.isEmpty()) {
                            Text("No step records.", style = MaterialTheme.typography.bodySmall)
                        } else {
                            selectedSteps.forEach { step -> StepRow(step) }
                        }
                    }
                }
            }
        }
    }
}
