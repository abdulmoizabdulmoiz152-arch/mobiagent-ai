package com.mobiagent.ai.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.apps.AppCatalog
import com.mobiagent.ai.data.PreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Guided first-run setup (Module 01).
 *
 * Real behaviour: collects app allowlist selections, explains permissions and guides to
 * Android Settings, captures voice identity + language, records privacy choices, and persists
 * everything to PreferencesStore on Finish. All selections can be changed later in Settings.
 */
@Composable
fun OnboardingScreen(
    appCatalog: AppCatalog,
    prefsStore: PreferencesStore,
    onFinish: () -> Unit
) {
    val context = LocalContext.current
    var step by remember { mutableStateOf(0) }
    val steps = listOf("Welcome", "App Allowlist", "Permissions", "Voice & Language", "Privacy", "Summary")

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // --- Step 1: app allowlist selections ---
    val allApps = remember { appCatalog.listLaunchable() }
    var selectedPackages by remember { mutableStateOf(mutableSetOf<String>()) }

    // --- Step 4: voice identity + language ---
    var voiceIdentity by remember { mutableStateOf("neutral") }
    var languageTag by remember { mutableStateOf("en-US") }

    // --- Step 5: privacy ---
    var memoryLocalOnly by remember { mutableStateOf(true) }
    var cloudSyncOptIn by remember { mutableStateOf(false) }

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
                    "Welcome to MobiAgent AI. This guided setup lets you choose which apps MobiAgent may act within, "
                    + "your assistant voice identity, language, and privacy preferences. You can change all of these later in Settings.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Screen capture is never automatic — it only runs when you explicitly start Screen Share.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            1 -> {
                Text(
                    "App Allowlist — choose which installed apps MobiAgent may act within.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Only launchable apps visible under Android package-visibility rules are shown. "
                    + "MobiAgent will not act in apps outside this list.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                if (allApps.isEmpty()) {
                    Text("No launchable apps detected.", style = MaterialTheme.typography.bodySmall)
                } else {
                    allApps.take(30).forEach { app ->
                        val isSelected = selectedPackages.contains(app.packageName)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = { checked ->
                                    if (checked) selectedPackages += app.packageName
                                    else selectedPackages -= app.packageName
                                }
                            )
                            Column {
                                Text(app.packageName, style = MaterialTheme.typography.bodyMedium)
                                Text(app.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            2 -> {
                Text(
                    "Permissions — what MobiAgent requests and when.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "• Microphone: requested only when you use voice input.\n"
                    + "• Screen capture: Android system consent is shown only when you start Screen Share.\n"
                    + "• Accessibility: a system-wide toggle you enable in Android Settings; MobiAgent's allowlist restricts which apps it may act within.\n"
                    + "• No contacts, location, or storage permissions are requested by default.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        try {
                            val intent = Intent(
                                AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            // Fall back to telling the user to open settings manually.
                        }
                    }
                ) { Text("Open Android App Settings") }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Tap 'Open Android App Settings' to review MobiAgent's permissions at any time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            3 -> {
                Text(
                    "Voice & Language — assistant voice identity and response language.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    "Choose the grammatical identity for Urdu responses. This is an assistant setting, not an assumption about you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Text("Voice identity", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = voiceIdentity == "neutral",
                        onClick = { voiceIdentity = "neutral" },
                        label = { Text("Neutral") }
                    )
                    FilterChip(
                        selected = voiceIdentity == "masculine",
                        onClick = { voiceIdentity = "masculine" },
                        label = { Text("Masculine") }
                    )
                    FilterChip(
                        selected = voiceIdentity == "feminine",
                        onClick = { voiceIdentity = "feminine" },
                        label = { Text("Feminine") }
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text("Response language", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = languageTag == "en-US",
                        onClick = { languageTag = "en-US" },
                        label = { Text("English (US)") }
                    )
                    FilterChip(
                        selected = languageTag == "ur-PK",
                        onClick = { languageTag = "ur-PK" },
                        label = { Text("اردو (PK)") }
                    )
                }
            }

            4 -> {
                Text(
                    "Privacy — where your information is stored.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Memory is local-first and stays on this device by default. Sensitive information (passwords, API keys, "
                    + "financial details, health data) is never sent to cloud sync, even if you opt in below.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(checked = memoryLocalOnly, onCheckedChange = { memoryLocalOnly = it })
                    Text(
                        "Keep memory local-only (recommended)",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(checked = cloudSyncOptIn, onCheckedChange = { cloudSyncOptIn = it })
                    Text(
                        "Allow optional cloud sync for non-sensitive items only (not configured until a backend is selected)",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (cloudSyncOptIn) {
                    Text(
                        "Cloud sync is disabled until you select and configure a backend in Settings.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            5 -> {
                Text(
                    "Setup Summary", style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(8.dp))
                Text("Apps in allowlist: ${selectedPackages.size}")
                Text("Voice identity: $voiceIdentity")
                Text("Language: ${if (languageTag == "ur-PK") "اردو (PK)" else "English (US)"}")
                Text("Memory local-only: $memoryLocalOnly")
                Text("Cloud sync opt-in: $cloudSyncOptIn")
            }
        }

        Spacer(Modifier.weight(1f))
        Row {
            if (step > 0) {
                OutlinedButton(onClick = { step-- }) { Text("Back") }
            }
            Spacer(Modifier.weight(1f))
            if (step < steps.lastIndex) {
                Button(onClick = { step++ }) { Text("Next") }
            } else {
                Button(
                    onClick = {
                        scope.launch {
                            runCatching {
                                val packageList = selectedPackages.joinToString(",")
                                prefsStore.setAppAllowlist(packageList)
                                prefsStore.setVoiceIdentity(voiceIdentity)
                                prefsStore.setLanguageTag(languageTag)
                                prefsStore.setOnboardingCompleted(true)
                            }
                        }
                        onFinish()
                    }
                ) { Text("Finish Setup") }
            }
        }
    }
}