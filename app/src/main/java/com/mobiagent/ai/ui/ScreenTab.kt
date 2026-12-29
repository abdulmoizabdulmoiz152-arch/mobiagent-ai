package com.mobiagent.ai.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.screen.ScreenSharePolicy

@Composable
fun ScreenTab(viewModel: HomeViewModel, ui: AgentUiState) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        viewModel.onScreenConsentResult(result.resultCode, result.data)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Screen Share (separate, time-limited session)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Start only when needed. Android system consent is requested each time. Choose 2, 5, or 10 minutes; " +
                "the session warns at 15 seconds and stops automatically. Frames are analyzed transiently only while active.",
            style = MaterialTheme.typography.bodySmall
        )
        if (!ui.screenShareActive) {
            Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(120 to "2 min", 300 to "5 min", 600 to "10 min").forEach { (sec, label) ->
                    FilterChip(
                        selected = ui.screenDurationSec == sec,
                        onClick = { viewModel.setScreenDuration(sec) },
                        label = { Text(label) }
                    )
                }
            }
            Button(
                onClick = { launcher.launch(viewModel.startScreenShareConsentIntent()) },
                modifier = Modifier.padding(top = 8.dp)
            ) { Text("Start Screen Share") }
        } else {
            Card(modifier = Modifier.padding(top = 8.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Screen share ACTIVE", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Remaining: ${ScreenSharePolicy.formatRemaining(ui.screenSecondsRemaining)} " +
                            "(${ui.screenSecondsRemaining}s of ${ui.screenCurrentTotalSec}s)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (ui.screenWarning) {
                        Text("15 seconds remaining — session will stop automatically.", color = MaterialTheme.colorScheme.error)
                    }
                    if (ui.screenAnalyzing) {
                        Text("Analyzing frame with vision provider…", style = MaterialTheme.typography.bodySmall)
                    }
                    ui.screenAnalysisSummary?.let { summary ->
                        Text("Screen understanding: $summary", style = MaterialTheme.typography.bodySmall)
                    }
                    ui.screenNotice?.let { notice ->
                        Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ui.screenCurrentTotalSec < 300) {
                    OutlinedButton(onClick = { viewModel.extendScreenShare(300) }) { Text("Extend to 5 min") }
                }
                if (ui.screenCurrentTotalSec < 600) {
                    OutlinedButton(onClick = { viewModel.extendScreenShare(600) }) { Text("Extend to 10 min") }
                }
            }
            Button(onClick = viewModel::stopScreenShare) { Text("Stop Screen Share") }
        }
        ui.screenNotice?.let { notice ->
            if (!ui.screenShareActive) {
                Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
        Text(
            "Voice assistant remains active independently. Turning the assistant off does not grant screen access; " +
                "stopping screen share releases MediaProjection capture immediately.",
            modifier = Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
