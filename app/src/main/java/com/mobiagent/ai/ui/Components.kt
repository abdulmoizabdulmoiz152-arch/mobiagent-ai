package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.data.TaskStepEntity

@Composable
fun StepRow(step: TaskStepEntity) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("•", color = statusColor(step.state))
            Text("${step.toolId} — ${step.state}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = statusColor(step.state))
        }
        if (step.resultSummary.isNotBlank()) {
            Text("  ${step.resultSummary}", style = MaterialTheme.typography.bodySmall)
        }
        if (step.verification.isNotBlank()) {
            Text("  Verified: ${step.verification}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!step.errorCode.isNullOrBlank()) {
            Text("  Error: ${step.errorCode}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
fun statusColor(status: String): Color = when (status.uppercase()) {
    "SUCCEEDED", "APPROVED" -> MaterialTheme.colorScheme.primary
    "FAILED", "OUTCOME_UNKNOWN", "DENIED" -> MaterialTheme.colorScheme.error
    "CANCELED", "CANCELLED", "AWAITING_APPROVAL" -> Color(0xFFE0A64B)
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}
