package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.agent.PendingApproval

/** Approval sheet for external side effects (R3). Binds to the exact tool, target and payload. */
@Composable
fun ApprovalDialog(pending: PendingApproval, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Confirm action") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(pending.toolName, style = MaterialTheme.typography.titleSmall)
                Text("Risk: ${pending.risk.name} — ${pending.risk.label}", style = MaterialTheme.typography.bodySmall)
                Text("Target: ${pending.target}", style = MaterialTheme.typography.bodySmall)
                Text("Why: ${pending.reason}", style = MaterialTheme.typography.bodySmall)
                Text("Exact payload:", style = MaterialTheme.typography.labelLarge)
                Text(
                    pending.payloadSummary,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
                Text(
                    "This is an external side effect. Confirm executes exactly this payload once. Cancel does nothing.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } }
    )
}
