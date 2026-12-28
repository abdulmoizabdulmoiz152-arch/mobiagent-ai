package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.apps.AppCatalog

@Composable
fun OnboardingScreen(
    appCatalog: AppCatalog,
    onFinish: () -> Unit
) {
    var step by remember { mutableStateOf(0) }
    val steps = listOf("Welcome", "App Allowlist", "Permissions", "Provider", "Voice", "Privacy", "Summary")
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("MobiAgent Setup (${step + 1}/${steps.size}): ${steps[step]}", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        when (step) {
            0 -> Text("Welcome to MobiAgent AI. This guide sets up permissions, app access, AI provider, voice and privacy. You can change everything later in Settings.")
            1 -> {
                val apps = remember { appCatalog.listLaunchable() }
                Text("Select apps MobiAgent may act within (allowlist):")
                apps.take(20).forEach { a ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Checkbox(checked = false, onCheckedChange = {})
                        Text(a.label)
                    }
                }
            }
            2 -> Text("Microphone, notification and (optional) screen-capture consent are requested only when you use those features. Screen capture is never automatic.")
            3 -> Text("Enter your AI provider API key in Settings → Provider. Keys are stored securely via Android Keystore-backed storage.")
            4 -> Text("Choose assistant voice identity (masculine/feminine) and language (Urdu/English).")
            5 -> Text("Memory is local-first and encrypted. Cloud sync is disabled by default and requires explicit opt-in.")
            6 -> Text("Setup summary: review settings in Settings tab. You can re-run this flow anytime.")
        }
        Spacer(Modifier.weight(1f))
        Row {
            if (step > 0) OutlinedButton(onClick = { step-- }) { Text("Back") }
            Spacer(Modifier.weight(1f))
            Button(onClick = {
                if (step < steps.lastIndex) step++ else onFinish()
            }) { Text(if (step < steps.lastIndex) "Next" else "Finish") }
        }
    }
}