package com.mobiagent.ai.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

@Composable
fun SettingsScreen(viewModel: HomeViewModel, ui: AgentUiState) {
    val context = LocalContext.current
    var keyInput by remember { mutableStateOf("") }
    var modelInput by remember(ui.modelId) { mutableStateOf(ui.modelId) }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var settingsLaunchError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        ui.dataNotice?.let { notice ->
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        // AI Provider
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("AI Provider — Google Gemini (default)", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (ui.hasApiKey) "API key: configured and encrypted with Android Keystore"
                    else "API key: not configured",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text(if (ui.hasApiKey) "Replace Gemini API key" else "Gemini API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            if (viewModel.saveApiKey(keyInput)) {
                                keyInput = ""
                            }
                        },
                        enabled = keyInput.isNotBlank()
                    ) { Text("Save key") }
                    OutlinedButton(
                        onClick = viewModel::testConnection,
                        enabled = ui.hasApiKey && !ui.testing
                    ) { Text(if (ui.testing) "Testing…" else "Test connection") }
                }
                if (ui.hasApiKey) {
                    TextButton(onClick = viewModel::deleteApiKey) { Text("Delete key") }
                }
                ui.connectionResult?.let { result ->
                    Text(
                        result,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (result.startsWith("Connection OK")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = modelInput,
                    onValueChange = { modelInput = it },
                    label = { Text("Gemini model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = { viewModel.setModelId(modelInput.trim()) },
                    enabled = modelInput.trim().isNotBlank() && modelInput.trim() != ui.modelId
                ) { Text("Save model") }
                Text(
                    "Default: gemini-3.5-flash-lite. The key never appears in logs or source; it is stored encrypted in app-private storage. Like any client-side key, it can be extracted on a compromised device. Provider data terms: https://ai.google.dev/gemini-api/terms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Voice & language
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Voice & Language", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Speak responses (TTS)", modifier = Modifier.weight(1f))
                    Switch(checked = ui.ttsEnabled, onCheckedChange = viewModel::setTtsEnabled)
                }
                Text("Command and response language", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = ui.responseLanguageTag == "en-US",
                        onClick = { viewModel.setLanguage("en-US") },
                        label = { Text("English (US)") }
                    )
                    FilterChip(
                        selected = ui.responseLanguageTag == "ur-PK",
                        onClick = { viewModel.setLanguage("ur-PK") },
                        label = { Text("اردو (PK)") }
                    )
                }
                Text(
                    "Voice output depends on the device TTS engine. If the selected language voice is missing, text is shown and a fallback English voice is used where available.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Dark theme", modifier = Modifier.weight(1f))
                    Switch(checked = ui.darkTheme, onCheckedChange = viewModel::setDarkTheme)
                }
            }
        }

        // Permissions
        Card(modifier = Modifier.fillMaxWidth()) {
            val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Permissions", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Microphone: ${if (micGranted) "granted" else "not granted"} — requested only when you tap Push to talk. Text commands never require it.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Speech recognition available: ${if (ui.sttAvailable) "yes" else "no (use text input)"}. No accessibility, screen capture, contacts, or location permissions are requested.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = {
                    try {
                        val intent = Intent(
                            AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                        settingsLaunchError = null
                    } catch (e: Exception) {
                        settingsLaunchError = "Could not open Android app settings. Open Settings manually from your app launcher."
                    }
                }) { Text("Open Android app settings") }
                settingsLaunchError?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Privacy & data
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Privacy & Data", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Stored locally: task history (commands, step summaries, outcomes), approval records, and local notes. Chat messages stay in memory for this session only. No audio recordings or screen frames are stored.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::clearConversation) { Text("Clear conversation") }
                    TextButton(onClick = { showDeleteAllConfirm = true }) { Text("Delete all local data") }
                }
                Text(
                    "Deleting app data cannot erase data already sent to an external AI provider. Android system permissions (such as microphone) must be revoked in Android Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Diagnostics
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Diagnostics", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text("Registered tools: ${ui.toolIds.joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                Text(
                    "Listening: ${ui.isListening} · Speaking: ${ui.isSpeaking} · Thinking: ${ui.thinking}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Known P0 limits: Gemini text generation only (no Gemini Live realtime voice, no screen capture, no accessibility automation, no OpenRouter/Groq yet).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Text("MobiAgent AI 0.1.0 — P0 vertical slice", style = MaterialTheme.typography.bodySmall)
    }

    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text("Delete all local data?") },
            text = {
                Text("This stops the assistant, deletes task history, notes, approval records, and the stored API key, and resets preferences. This cannot be undone.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clearAllData()
                    showDeleteAllConfirm = false
                }) { Text("Delete all") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirm = false }) { Text("Cancel") }
            }
        )
    }
}
