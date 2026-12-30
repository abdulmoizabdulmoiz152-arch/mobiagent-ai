package com.mobiagent.ai.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mobiagent.ai.accessibility.AccessibilitySafety
import com.mobiagent.ai.accessibility.MobiAccessibilityService
import com.mobiagent.ai.apps.AppCatalog
import com.mobiagent.ai.data.PreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Guided first-run setup (Module 01). All writes complete before the wizard closes; failure is
 * shown instead of silently advancing. Every choice remains editable in Settings.
 */
@Composable
fun OnboardingScreen(
    appCatalog: AppCatalog,
    prefsStore: PreferencesStore,
    ui: AgentUiState,
    onSaveApiKey: (String) -> Boolean,
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(0) }
    val steps = listOf("Welcome", "App Allowlist", "Permissions", "AI Provider", "Voice & Language", "Privacy", "Summary")

    var selectedPackages by remember { mutableStateOf(emptySet<String>()) }

    var keyInput by remember { mutableStateOf("") }
    var keySaved by remember { mutableStateOf(ui.hasApiKey) }
    var keyError by remember { mutableStateOf<String?>(null) }
    var modelId by remember { mutableStateOf(ui.modelId) }

    var voiceIdentity by remember { mutableStateOf("neutral") }
    var languageTag by remember { mutableStateOf("en-US") }

    var memoryEnabled by remember { mutableStateOf(true) }
    var memoryLocalOnly by remember { mutableStateOf(true) }
    var cloudSyncOptIn by remember { mutableStateOf(false) }

    var micGranted by remember { mutableStateOf(false) }
    var notificationsGranted by remember { mutableStateOf(false) }
    var accessibilityEnabledInSettings by remember { mutableStateOf(false) }
    var accessibilityConnected by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    fun refreshPermissionStatuses() {
        micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        accessibilityEnabledInSettings = runCatching {
            val services = AndroidSettings.Secure.getString(context.contentResolver, AndroidSettings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val serviceClass = "${context.packageName}.accessibility.MobiAccessibilityService"
            AccessibilitySafety.isServiceEnabledInSettingString(services, context.packageName, serviceClass) ||
                services?.split(':')?.any { raw ->
                    runCatching { ComponentName.unflattenFromString(raw.trim()) == ComponentName(context.packageName, serviceClass) }.getOrDefault(false)
                } == true
        }.getOrDefault(false)
        accessibilityConnected = MobiAccessibilityService.instance != null
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshPermissionStatuses() }
    LaunchedEffect(step) { refreshPermissionStatuses() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshPermissionStatuses()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            "MobiAgent Setup (${step + 1}/${steps.size}): ${steps[step]}",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(12.dp))

        when (step) {
            0 -> {
                Text(
                    "Welcome to MobiAgent AI. This guided setup configures app access, permissions, provider key, " +
                        "voice identity, language and privacy. Everything can be changed later in Settings.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Screen capture is never automatic — it only runs when you explicitly start Screen Share and grant Android consent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            1 -> {
                Text("Choose which apps MobiAgent may open or act within (allowlist).", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "All user-launchable installed apps are listed below (no 40-app limit). " +
                        "Selecting an app does not grant Accessibility permission — that is configured in the next step.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                AppSelector(
                    appCatalog = appCatalog,
                    selectedPackages = selectedPackages,
                    onSelectionChange = { selectedPackages = it },
                    modifier = Modifier.fillMaxWidth(),
                    listModifier = Modifier.fillMaxWidth().height(380.dp),
                    showLaunchButton = false
                )
            }

            2 -> {
                Text("Permissions — what MobiAgent requests and when.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text("Microphone: ${if (micGranted) "GRANTED" else "not granted"} — requested only when you use voice input.")
                Text("Notifications: ${if (notificationsGranted) "GRANTED" else "not granted"} — task results and foreground status.")
                Text(
                    "Accessibility service: Settings=${if (accessibilityEnabledInSettings) "ENABLED" else "disabled"} · " +
                        "Connected=${if (accessibilityConnected) "YES" else "NO"} — required only for on-screen actions and foreground verification."
                )
                Text(
                    "Screen capture consent is shown by Android only when you start Screen Share. Contacts is optional (requested only if you enable saved-contact lookup in Settings). No location or storage permissions are requested.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                if (!micGranted || !notificationsGranted) {
                    Button(onClick = {
                        val toRequest = buildList {
                            if (!micGranted) add(Manifest.permission.RECORD_AUDIO)
                            if (!notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.toTypedArray()
                        if (toRequest.isNotEmpty()) permissionLauncher.launch(toRequest)
                    }) { Text("Grant Microphone & Notifications") }
                    Spacer(Modifier.height(8.dp))
                }
                OutlinedButton(
                    onClick = {
                        try {
                            val intent = Intent(
                                AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        } catch (_: Exception) { }
                    }
                ) { Text("Open Android App Settings") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        try {
                            context.startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } catch (_: Exception) { }
                    }
                ) { Text("Open Accessibility Settings") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { refreshPermissionStatuses() }) { Text("Refresh permission status") }
            }

            3 -> {
                Text("AI Provider — Google Gemini (optional at setup).", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "The key is stored with Android Keystore encryption and sent only to Gemini's API via header. " +
                        "You can skip this and add it later in Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Text(if (keySaved) "API key: configured" else "API key: not configured")
                OutlinedTextField(
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text(if (keySaved) "Replace Gemini API key (optional)" else "Gemini API key (optional)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            if (onSaveApiKey(keyInput)) {
                                keySaved = true
                                keyInput = ""
                                keyError = null
                            } else {
                                keyError = "Key was not saved. Check for spaces/non-ASCII characters or empty input."
                            }
                        },
                        enabled = keyInput.isNotBlank()
                    ) { Text("Save key") }
                    OutlinedButton(onClick = { keySaved = false; keyError = null }) { Text("Skip for now") }
                }
                keyError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Gemini model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Model capabilities (text, vision) are verified by the provider at runtime; results are shown in Settings diagnostics.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            4 -> {
                Text("Voice & Language — assistant voice identity and response language.", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Choose the grammatical identity for the assistant's own Urdu first-person responses. " +
                        "This is an assistant setting, not an assumption about you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Text("Voice identity", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = voiceIdentity == "neutral", onClick = { voiceIdentity = "neutral" }, label = { Text("Neutral") })
                    FilterChip(selected = voiceIdentity == "masculine", onClick = { voiceIdentity = "masculine" }, label = { Text("Masculine") })
                    FilterChip(selected = voiceIdentity == "feminine", onClick = { voiceIdentity = "feminine" }, label = { Text("Feminine") })
                }
                Spacer(Modifier.height(12.dp))
                Text("Response language", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = languageTag == "en-US", onClick = { languageTag = "en-US" }, label = { Text("English (US)") })
                    FilterChip(selected = languageTag == "ur-PK", onClick = { languageTag = "ur-PK" }, label = { Text("اردو (PK)") })
                }
            }

            5 -> {
                Text("Privacy — where your information is stored.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Memory and projects stay local-first on this device. Memory rows are encrypted with an Android Keystore key. " +
                        "High-sensitivity and credential-like content is never stored as memory or sent to cloud sync.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = memoryEnabled, onCheckedChange = { memoryEnabled = it })
                    Text("Enable local memory", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = memoryLocalOnly, onCheckedChange = { memoryLocalOnly = it })
                    Text("Keep memory local-only (recommended)", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = cloudSyncOptIn, onCheckedChange = { cloudSyncOptIn = it })
                    Text(
                        "Allow optional cloud sync for non-sensitive items (no backend is configured, so sync remains disabled)",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (cloudSyncOptIn) {
                    Text(
                        "Cloud sync is disabled in this build until an owner-approved backend is configured and tested. Your preference is not treated as consent to upload.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            6 -> {
                Text("Setup Summary", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text("Apps in allowlist: ${selectedPackages.size}")
                Text("API key: ${if (keySaved) "configured" else "not configured"}")
                Text("Model: $modelId")
                Text("Voice identity: $voiceIdentity")
                Text("Language: ${if (languageTag == "ur-PK") "اردو (PK)" else "English (US)"}")
                Text("Local memory: ${if (memoryEnabled) "enabled" else "disabled"} · local-only: $memoryLocalOnly")
                Text("Cloud sync requested: $cloudSyncOptIn (disabled until configured)")
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        }

        Spacer(Modifier.weight(1f))
        Spacer(Modifier.height(12.dp))
        Row {
            if (step > 0) {
                OutlinedButton(onClick = { step-- }, enabled = !saving) { Text("Back") }
            }
            Spacer(Modifier.weight(1f))
            if (step < steps.lastIndex) {
                Button(onClick = { step++ }, enabled = !saving) { Text("Next") }
            } else {
                Button(
                    enabled = !saving,
                    onClick = {
                        scope.launch {
                            saving = true
                            saveError = null
                            val outcome = runCatching {
                                withContext(Dispatchers.IO) {
                                    prefsStore.setAppAllowlist(selectedPackages.joinToString(","))
                                    prefsStore.setVoiceIdentity(voiceIdentity)
                                    prefsStore.setLanguageTag(languageTag)
                                    prefsStore.setMemoryEnabled(memoryEnabled)
                                    prefsStore.setMemoryLocalOnly(memoryLocalOnly)
                                    prefsStore.setCloudSyncOptIn(cloudSyncOptIn)
                                    prefsStore.setModelId(modelId.trim().ifBlank { "gemini-3.5-flash-lite" })
                                    prefsStore.setOnboardingCompleted(true)
                                }
                            }
                            saving = false
                            outcome.onSuccess { onFinish() }.onFailure { error ->
                                saveError = "Could not save setup preferences (${error.javaClass.simpleName}). Please try again."
                            }
                        }
                    }
                ) { Text(if (saving) "Saving…" else "Finish Setup") }
            }
        }
    }
}
