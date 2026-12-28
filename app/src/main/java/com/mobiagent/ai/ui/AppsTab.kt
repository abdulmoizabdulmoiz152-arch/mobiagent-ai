package com.mobiagent.ai.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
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
        Text("Installed apps (launchable)", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        LazyColumn(modifier = Modifier.padding(top = 8.dp)) {
            items(apps) { app ->
                Button(onClick = { catalog.launch(app.packageName) }, modifier = Modifier.padding(vertical = 4.dp)) {
                    Text("${app.label} (${app.packageName})")
                }
            }
        }
    }
}