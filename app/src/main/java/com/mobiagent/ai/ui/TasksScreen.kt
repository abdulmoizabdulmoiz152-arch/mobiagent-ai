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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun TasksScreen(viewModel: HomeViewModel, ui: AgentUiState, onOpenHome: () -> Unit) {
    val tasks by viewModel.tasks.collectAsState()
    val selectedSteps by viewModel.selectedSteps.collectAsState()
    var expandedId by remember { mutableStateOf<Long?>(null) }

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
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        if (tasks.isEmpty()) {
            Text("No tasks yet.", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Send a command from Home and its step-by-step timeline, verification, and outcome will appear here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onOpenHome) { Text("Go to Home") }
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
                                expandedId = null
                                viewModel.selectTask(null)
                            } else {
                                expandedId = task.id
                                viewModel.selectTask(task.id)
                            }
                        }) { Text(if (expanded) "Hide steps" else "Show steps") }
                        TextButton(onClick = {
                            if (expandedId == task.id) expandedId = null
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
