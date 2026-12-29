package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.apps.AppCatalog

@Composable
fun AppsTab(viewModel: HomeViewModel, ui: AgentUiState) {
    val context = LocalContext.current
    val catalog = remember { AppCatalog(context) }
    val apps = remember { catalog.listLaunchable() }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Installed apps (launchable)", style = MaterialTheme.typography.titleMedium)
        Text(
            "Only apps in your allowlist can be opened by MobiAgent tools or Accessibility actions. " +
                "You can toggle access here; changes are saved immediately.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
        LazyColumn(modifier = Modifier.padding(top = 8.dp)) {
            items(apps) { app ->
                val allowed = app.packageName in ui.appAllowlist
                Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${app.label} (${app.packageName})", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (allowed) "Allowlisted" else "Not allowlisted — automation and launch are blocked",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (allowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { catalog.launch(app.packageName) },
                                enabled = allowed
                            ) { Text("Open") }
                            OutlinedButton(onClick = {
                                val updated = if (allowed) ui.appAllowlist - app.packageName else ui.appAllowlist + app.packageName
                                viewModel.setAppAllowlist(updated)
                            }) { Text(if (allowed) "Remove from allowlist" else "Allow") }
                        }
                    }
                }
            }
        }
    }
}
