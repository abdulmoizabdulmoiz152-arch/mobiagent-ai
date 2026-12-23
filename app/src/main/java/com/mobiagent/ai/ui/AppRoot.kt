package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

@Composable
fun AppRoot(viewModel: HomeViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val ui by viewModel.uiState.collectAsState()

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Text("🎙") },
                    label = { Text("Home") }
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Text("📋") },
                    label = { Text("Tasks") }
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Text("⚙") },
                    label = { Text("Settings") }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            when (tab) {
                0 -> HomeScreen(
                    viewModel = viewModel,
                    ui = ui,
                    onOpenSettings = { tab = 2 },
                    onOpenTasks = { tab = 1 }
                )
                1 -> TasksScreen(viewModel = viewModel, ui = ui, onOpenHome = { tab = 0 })
                else -> SettingsScreen(viewModel = viewModel, ui = ui)
            }
        }
    }

    ui.pendingApproval?.let { pending ->
        ApprovalDialog(
            pending = pending,
            onConfirm = viewModel::approvePending,
            onCancel = viewModel::denyPending
        )
    }
}
