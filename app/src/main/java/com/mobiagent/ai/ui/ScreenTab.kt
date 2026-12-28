package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ScreenTab(viewModel: HomeViewModel, ui: AgentUiState) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Screen Share (separate, time-limited session)", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        Text("Start only when needed. Android system consent required. Default 90 seconds.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        Button(onClick = { /* consent flow wired via ScreenCaptureController */ }, modifier = Modifier.padding(top = 12.dp)) {
            Text("Start Screen Share")
        }
        Text("Status: ${ui.statusLine}", modifier = Modifier.padding(top = 8.dp))
    }
}