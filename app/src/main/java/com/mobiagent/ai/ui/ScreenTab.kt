package com.mobiagent.ai.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onScreenConsentResult(result.resultCode, result.data)
    }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("Screen Share (separate, time-limited session)", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        Text("Start only when needed. Android system consent required. Default 90 seconds.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        if (!ui.screenShareActive) {
            Button(onClick = { launcher.launch(viewModel.startScreenShareConsentIntent()) }, modifier = Modifier.padding(top = 12.dp)) {
                Text("Start Screen Share")
            }
        } else {
            Text("Active: ${ui.screenSecondsRemaining}s remaining", modifier = Modifier.padding(top = 8.dp))
            if (ui.screenWarning) Text("15 seconds remaining", color = androidx.compose.material3.MaterialTheme.colorScheme.error)
            Button(onClick = viewModel::stopScreenShare, modifier = Modifier.padding(top = 8.dp)) { Text("Stop Screen Share") }
        }
        Text("Voice assistant remains active independently.", modifier = Modifier.padding(top = 12.dp))
    }
}