package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.apps.AppCatalog

@Composable
fun AppsTab(viewModel: HomeViewModel, ui: AgentUiState) {
    val context = LocalContext.current
    val catalog = remember { AppCatalog(context) }
    var launchError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Installed Apps & Allowlist", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Select which installed apps MobiAgent may open or automate. Selections save immediately. " +
                "Selecting an app does not grant Android Accessibility permission — that is a separate system toggle below.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Accessibility: Settings=${if (ui.accessibilityEnabledInSettings) "ENABLED" else "off"} · " +
                        "Connected=${if (ui.accessibilityConnected) "YES" else "NO"}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = when {
                        ui.accessibilityConnected -> MaterialTheme.colorScheme.primary
                        ui.accessibilityEnabledInSettings -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.error
                    }
                )
                Text(
                    when {
                        ui.accessibilityConnected -> "Ready to verify active apps and perform approved on-screen actions in allowlisted apps."
                        ui.accessibilityEnabledInSettings -> "Enabled in Settings, waiting to connect. Toggle it off and on in Android Settings if this persists."
                        else -> "Not enabled. Launching allowlisted apps works, but on-screen actions and foreground verification need Accessibility."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = viewModel::openAccessibilitySettings) { Text("Accessibility Settings") }
                    OutlinedButton(onClick = viewModel::refreshPermissionStatuses) { Text("Refresh") }
                }
            }
        }
        launchError?.let { err ->
            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        AppSelector(
            appCatalog = catalog,
            selectedPackages = ui.appAllowlist,
            onSelectionChange = { updated ->
                launchError = null
                viewModel.setAppAllowlist(updated)
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            listModifier = Modifier.weight(1f).fillMaxWidth(),
            showLaunchButton = true,
            onLaunchError = { launchError = it }
        )
    }
}
