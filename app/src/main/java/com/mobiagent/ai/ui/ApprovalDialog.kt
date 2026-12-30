package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.agent.PendingApproval
import org.json.JSONObject

/**
 * Approval sheet for external side effects (R3). Binds to the exact tool, target and payload.
 * Editable draft fields (e.g., WhatsApp recipient/message) can be reviewed and edited before
 * approval; the displayed payload/hash update with the exact arguments that will execute once.
 */
@Composable
fun ApprovalDialog(
    pending: PendingApproval,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onUpdateDraft: (JSONObject) -> Boolean = { false }
) {
    val originalPayload = remember(pending.approvalId) {
        runCatching { JSONObject(pending.payloadSummary) }.getOrNull()
    }
    var draftValues by remember(pending.approvalId) {
        mutableStateOf(
            pending.editableKeys.associateWith { key -> originalPayload?.optString(key).orEmpty() }
        )
    }
    val isMessaging = pending.toolId == "whatsapp_send" ||
        pending.toolId == "whatsapp_prepare_message" ||
        pending.toolId == "share_text_to_app"

    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Confirm action") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(pending.toolName, style = MaterialTheme.typography.titleSmall)
                Text("Risk: ${pending.risk.name} — ${pending.risk.label}", style = MaterialTheme.typography.bodySmall)
                Text("Target: ${pending.target}", style = MaterialTheme.typography.bodySmall)
                Text("Why: ${pending.reason}", style = MaterialTheme.typography.bodySmall)

                if (pending.editableKeys.isNotEmpty()) {
                    Text("Review / edit draft before approving:", style = MaterialTheme.typography.labelLarge)
                    pending.editableKeys.forEach { key ->
                        val label = when (key) {
                            "recipient" -> "Recipient phone number"
                            "recipient_name" -> "Recipient contact name"
                            "text" -> "Message text"
                            else -> key
                        }
                        val isSingleLine = key == "recipient" || key == "recipient_name"
                        OutlinedTextField(
                            value = draftValues[key].orEmpty(),
                            onValueChange = { newValue ->
                                val updated = draftValues.toMutableMap()
                                updated[key] = newValue
                                draftValues = updated
                                onUpdateDraft(JSONObject().apply {
                                    updated.forEach { (k, v) -> put(k, v) }
                                })
                            },
                            label = { Text(label) },
                            singleLine = isSingleLine,
                            minLines = if (isSingleLine) 1 else 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Text("Exact payload to execute:", style = MaterialTheme.typography.labelLarge)
                Text(
                    pending.payloadSummary,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    "Binding hash: ${pending.payloadHash.take(16)}…",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
                if (isMessaging) {
                    Text(
                        "MobiAgent opens the destination app with this draft. Delivery is NOT confirmed — " +
                            "you must review and send inside the app, and MobiAgent cannot verify it was sent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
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
