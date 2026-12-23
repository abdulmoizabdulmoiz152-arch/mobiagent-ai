package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun HomeScreen(viewModel: HomeViewModel = viewModel()) {
    val assistantOn by viewModel.assistantOn.collectAsState()
    val status by viewModel.status.collectAsState()
    val apiKeySet by viewModel.apiKeySet.collectAsState()
    val taskProgress by viewModel.taskProgress.collectAsState()

    var command by remember { mutableStateOf("") }
    var showKeyDialog by remember { mutableStateOf(false) }
    var keyInput by remember { mutableStateOf("") }
    var showApproval by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("MobiAgent AI", style = MaterialTheme.typography.headlineMedium)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Assistant: ${if (assistantOn) "ON" else "OFF"}  ")
            Switch(checked = assistantOn, onCheckedChange = viewModel::toggleAssistant)
        }
        Text(status)
        Text("Gemini key: ${if (apiKeySet) "configured (encrypted)" else "not set"}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { showKeyDialog = true }) { Text(if (apiKeySet) "Replace key" else "Set Gemini key") }
            if (apiKeySet) Button(onClick = { viewModel.testConnection { /* result handled in status */ } }) { Text("Test connection") }
        }
        OutlinedTextField(
            value = command,
            onValueChange = { command = it },
            label = { Text("Type a command") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                viewModel.submitCommand(command)
                command = ""
            }) { Text("Send") }
            Button(onClick = { showApproval = true }) { Text("Approval gate demo") }
        }
        if (taskProgress.isNotBlank()) Text(taskProgress, style = MaterialTheme.typography.bodySmall)
        Text("P0 vertical slice: ON/OFF, text command, Gemini key (encrypted), tool registry, policy gate, Room task log, STT/TTS hooks pending device test.", style = MaterialTheme.typography.bodySmall)
    }

    if (showKeyDialog) {
        AlertDialog(
            onDismissRequest = { showKeyDialog = false },
            title = { Text("Gemini API key") },
            text = { OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, label = { Text("API key") }) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.saveApiKey(keyInput)
                    keyInput = ""
                    showKeyDialog = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showKeyDialog = false }) { Text("Cancel") } }
        )
    }

    if (showApproval) {
        AlertDialog(
            onDismissRequest = { showApproval = false },
            title = { Text("Approval required") },
            text = { Text("This is the policy/approval gate. High-risk actions require explicit confirmation before execution.") },
            confirmButton = { TextButton(onClick = { showApproval = false }) { Text("Approve") } },
            dismissButton = { TextButton(onClick = { showApproval = false }) { Text("Deny") } }
        )
    }
}