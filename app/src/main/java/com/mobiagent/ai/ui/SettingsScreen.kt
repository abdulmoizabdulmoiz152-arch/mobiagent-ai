package com.mobiagent.ai.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mobiagent.ai.apps.AppCatalog
import com.mobiagent.ai.data.PreferencesStore
import com.mobiagent.ai.wake.WakeWordModelProvisioner

@Composable
fun SettingsScreen(
    viewModel: HomeViewModel,
    ui: AgentUiState,
    prefsStore: PreferencesStore,
    appCatalog: AppCatalog
) {
    val context = LocalContext.current
    var keyInput by remember { mutableStateOf("") }
    var modelInput by remember(ui.modelId) { mutableStateOf(ui.modelId) }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var settingsLaunchError by remember { mutableStateOf<String?>(null) }
    var screenDuration by remember(ui.screenDurationSec) { mutableStateOf(ui.screenDurationSec) }
    var voiceIdentity by remember(ui.voiceIdentity) { mutableStateOf(ui.voiceIdentity) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPermissionStatuses()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshPermissionStatuses()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val micGranted = ui.micGranted
    val notificationsGranted = ui.notificationsGranted
    val contactsGranted = ui.contactsGranted
    val voiceDiag by com.mobiagent.ai.voice.VoiceDiagnostics.snapshot.collectAsState()
    val clipboard = LocalClipboardManager.current
    var diagCopied by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        ui.dataNotice?.let { notice ->
            Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        // AI Provider & capability matrix
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("AI Provider — Google Gemini", style = MaterialTheme.typography.titleMedium)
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
                        onClick = { if (viewModel.saveApiKey(keyInput)) keyInput = "" },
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
                Text("Provider capability matrix & status", style = MaterialTheme.typography.labelLarge)
                if (ui.providerStatuses.isEmpty()) {
                    Text("No provider status loaded.", style = MaterialTheme.typography.bodySmall)
                } else {
                    ui.providerStatuses.forEach { status ->
                        Text("• ${status.summary()}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text(
                    "Fallback order uses only providers whose adapter is implemented and whose key is configured. " +
                        "Only Google Gemini has an implemented adapter in this build; auth/invalid-request errors never silently fall back. " +
                        "Provider changes never erase local memory, projects, or tasks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "The key never appears in logs or source; it is stored encrypted in app-private storage. Like any client-side key, it can be extracted on a compromised device. Provider data terms: https://ai.google.dev/gemini-api/terms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Voice & Language
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Voice & Language", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Speak responses (TTS)", modifier = Modifier.weight(1f))
                    Switch(checked = ui.ttsEnabled, onCheckedChange = viewModel::setTtsEnabled)
                }
                Text("Assistant voice identity", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = voiceIdentity == "neutral", onClick = { voiceIdentity = "neutral" }, label = { Text("Neutral") })
                    FilterChip(selected = voiceIdentity == "masculine", onClick = { voiceIdentity = "masculine" }, label = { Text("Masculine") })
                    FilterChip(selected = voiceIdentity == "feminine", onClick = { voiceIdentity = "feminine" }, label = { Text("Feminine") })
                }
                Text(
                    "Applied to Urdu grammatical agreement in generated chat text and spoken replies.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { viewModel.setVoiceIdentity(voiceIdentity) },
                    enabled = voiceIdentity != ui.voiceIdentity
                ) { Text(if (voiceIdentity == ui.voiceIdentity) "Voice identity saved" else "Save voice identity") }
                Spacer(Modifier.height(4.dp))
                Text("Command and response language", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = ui.responseLanguageTag == "en-US", onClick = { viewModel.setLanguage("en-US") }, label = { Text("English (US)") })
                    FilterChip(selected = ui.responseLanguageTag == "ur-PK", onClick = { viewModel.setLanguage("ur-PK") }, label = { Text("اردو (PK)") })
                }
                Text(
                    "Voice output depends on the device TTS engine. If the selected language voice is missing, text is shown and a fallback voice is used where available.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Dark theme", modifier = Modifier.weight(1f))
                    Switch(checked = ui.darkTheme, onCheckedChange = viewModel::setDarkTheme)
                }
            }
        }

        // Wake word model provisioning
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Wake Word (\"Hey Mobi\")", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Model: ${WakeWordModelProvisioner.SPEC.name} · license ${WakeWordModelProvisioner.SPEC.licenseName} — verified archive bundled in APK (auto-installed offline on first Assistant ON)",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Source: ${WakeWordModelProvisioner.SPEC.url}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Expected size: ${WakeWordModelProvisioner.SPEC.sizeBytes / (1024 * 1024)} MB · SHA-256 ${WakeWordModelProvisioner.SPEC.expectedSha256} · MD5 ${WakeWordModelProvisioner.SPEC.expectedMd5}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    if (ui.wakeModelInstalled) "Status: installed locally (offline Vosk wake word)"
                    else "Status: not yet extracted — will install automatically from bundled APK assets on Assistant ON (or tap below now)",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text("Wake engine mode", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = ui.wakeEngineMode == "auto",
                        onClick = { viewModel.setWakeEngineMode("auto") },
                        label = { Text("Auto") }
                    )
                    FilterChip(
                        selected = ui.wakeEngineMode == "vosk",
                        onClick = { viewModel.setWakeEngineMode("vosk") },
                        label = { Text("Vosk offline") }
                    )
                    FilterChip(
                        selected = ui.wakeEngineMode == "platform",
                        onClick = { viewModel.setWakeEngineMode("platform") },
                        label = { Text("Platform STT") }
                    )
                }
                Text(
                    "Auto uses offline Vosk first and falls back to Android SpeechRecognizer only if Vosk fails to load. Turn Assistant OFF and ON to apply changes.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (ui.wakeModelBusy) {
                    Text("Installing & verifying: ${ui.wakeModelProgress}", style = MaterialTheme.typography.bodySmall)
                }
                ui.wakeModelMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = viewModel::provisionWakeModel,
                        enabled = !ui.wakeModelBusy
                    ) { Text(if (ui.wakeModelInstalled) "Reinstall / verify model" else "Install model (offline bundle)") }
                    if (ui.wakeModelInstalled) {
                        OutlinedButton(onClick = viewModel::removeWakeModel, enabled = !ui.wakeModelBusy) { Text("Remove model") }
                    }
                }
                Text(
                    "Bundled offline install: extracted from APK assets → MD5/SHA-256 verification → safe ZIP extraction; manual reinstall can also download from source. " +
                        "The microphone is owned only by the active wake engine or conversation session, never both.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Accessibility
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Android App Control & Accessibility", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Enabled in Settings: ${if (ui.accessibilityEnabledInSettings) "YES" else "NO"} · " +
                        "Connected: ${if (ui.accessibilityConnected) "YES" else "NO"}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        ui.accessibilityConnected -> MaterialTheme.colorScheme.primary
                        ui.accessibilityEnabledInSettings -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.error
                    }
                )
                Text(
                    "Accessibility is a system-wide Android toggle; MobiAgent additionally restricts actions to its app allowlist and blocks banking/payment/credential apps. " +
                        "Available actions: read visible text, find/tap, type into a field, scroll, back. Taps and text entry require approval.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::openAccessibilitySettings) { Text("Open Accessibility Settings") }
                    OutlinedButton(onClick = viewModel::refreshPermissionStatuses) { Text("Refresh status") }
                }
            }
        }

        // Screen Sharing
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Screen Sharing", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Screen sharing is separate from the voice assistant, requires explicit Android consent each time, " +
                        "warns at 15 seconds and stops automatically when the timer expires.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text("Default duration", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(120 to "2 min", 300 to "5 min", 600 to "10 min").forEach { (sec, label) ->
                        FilterChip(
                            selected = screenDuration == sec,
                            onClick = { screenDuration = sec },
                            label = { Text(label) }
                        )
                    }
                }
                Button(
                    onClick = { viewModel.setScreenDuration(screenDuration) },
                    enabled = screenDuration != ui.screenDurationSec
                ) { Text("Save screen-share duration") }
            }
        }

        // Permissions
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Permissions", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Microphone: ${if (micGranted) "granted" else "not granted"} — requested only when you use voice input. Text commands never require it.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Notifications: ${if (notificationsGranted) "granted" else "not granted"} — used for foreground status and task completion.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Accessibility: Settings=${if (ui.accessibilityEnabledInSettings) "enabled" else "disabled"} · Connected=${if (ui.accessibilityConnected) "yes" else "no"} — required only for on-screen app actions and foreground verification.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Speech recognition available: ${if (ui.sttAvailable) "yes" else "no (use text input)"}.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Contacts (optional): ${if (contactsGranted) "granted" else "not granted"} — used only when you ask to message a saved contact by name (e.g., \"send a message to Mukarram\"). No location permissions are requested.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (!micGranted || !notificationsGranted) {
                    Button(onClick = {
                        val toRequest = buildList {
                            if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
                            if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.toTypedArray()
                        if (toRequest.isNotEmpty()) permissionLauncher.launch(toRequest)
                    }) { Text("Request missing permissions") }
                }
                if (!contactsGranted) {
                    OutlinedButton(onClick = {
                        permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
                    }) { Text("Allow Contacts (optional)") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    }) { Text("Android app settings") }
                    OutlinedButton(onClick = viewModel::refreshPermissionStatuses) { Text("Refresh") }
                }
                settingsLaunchError?.let { message ->
                    Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }

        // App Allowlist (all launchable apps, saved immediately)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("App Allowlist", style = MaterialTheme.typography.titleMedium)
                Text(
                    "MobiAgent only opens and acts within apps selected here. Changes save immediately. " +
                        "All user-launchable installed apps are listed below (no 40-app limit).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AppSelector(
                    appCatalog = appCatalog,
                    selectedPackages = ui.appAllowlist,
                    onSelectionChange = { updated -> viewModel.setAppAllowlist(updated) },
                    modifier = Modifier.fillMaxWidth(),
                    listModifier = Modifier.fillMaxWidth().height(360.dp),
                    showLaunchButton = false
                )
            }
        }

        // Privacy & Memory settings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Privacy & Data", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Stored locally: task history and steps, approval records, local notes, encrypted memory rows (Android Keystore AES/GCM), " +
                        "project workspace files, research history, and the optional wake-word model if you downloaded it. " +
                        "Chat messages stay in memory for the session. No audio recordings or screen frames are stored. " +
                        "Screen frames and memory context go to the AI provider for inference only when needed.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Enable local memory", modifier = Modifier.weight(1f))
                    Switch(checked = ui.memoryEnabled, onCheckedChange = viewModel::setMemoryEnabled)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Memory local-only (blocks cloud eligibility)", modifier = Modifier.weight(1f))
                    Switch(checked = ui.memoryLocalOnly, onCheckedChange = viewModel::setMemoryLocalOnly)
                }
                Text(
                    "Cloud sync is disabled in this build (no approved backend configured). Opt-in was not enabled; sensitive/high-sensitivity memories are never cloud-eligible.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Manage, edit, search, or export memory in the Hub tab.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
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

        // Performance, Storage & Battery
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Performance, Storage & Battery", style = MaterialTheme.typography.titleMedium)
                Text(
                    ui.performanceReport,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::refreshPerformance, enabled = !ui.performanceBusy) {
                        Text(if (ui.performanceBusy) "Measuring…" else "Refresh measurements")
                    }
                    OutlinedButton(onClick = viewModel::clearAppCache, enabled = !ui.performanceBusy) { Text("Clear app cache") }
                }
                ui.lastCacheFreed?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                Text(
                    "Cache cleanup touches only the app cache directory. Wake-word model storage is removed separately from the Wake Word section.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // External integrations
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("External AI Platforms", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Integration status is reported honestly. No credentials are stored for third-party platforms and no fabricated connection is shown.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ui.externalStatuses.forEach { info ->
                    Text(
                        "• ${info.name} [${info.type}] — ${if (info.available) "available" else "not configured"}: ${info.description}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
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
                    "Listening: ${ui.isListening} · Speaking: ${ui.isSpeaking} · Thinking: ${ui.thinking} · Screen share: ${ui.screenShareActive}",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Wake word: ${if (ui.wakeModelInstalled) "Vosk model installed (runtime unverified on this device)" else "SpeechRecognizer fallback (Vosk model not installed)"} · Accessibility: Settings=${if (ui.accessibilityEnabledInSettings) "enabled" else "disabled"}, Connected=${if (ui.accessibilityConnected) "yes" else "no"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "Version: 2.0.0 · Screen share: 2/5/10 min · Memory: local-first encrypted · Cloud sync: disabled/no backend",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Text("Live Voice Diagnostics (privacy-safe; no API keys or audio stored)", style = MaterialTheme.typography.labelLarge)
                Text(
                    voiceDiag.summaryReport(),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(voiceDiag.summaryReport()))
                        diagCopied = true
                    }) { Text(if (diagCopied) "Copied" else "Copy voice log") }
                    TextButton(onClick = {
                        viewModel.clearVoiceDiagnostics()
                        diagCopied = false
                    }) { Text("Clear log") }
                }
            }
        }

        Text("MobiAgent AI 2.0.0", style = MaterialTheme.typography.bodySmall)
    }

    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text("Delete all local data?") },
            text = {
                Text(
                    "This stops the assistant and screen sharing, deletes task history, steps, notes, approval records, " +
                        "encrypted memory, research history, project workspace files, persistent task queue, the optional wake-word model, " +
                        "local send-guard entries, and the stored API key, and resets preferences. This cannot be undone."
                )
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
