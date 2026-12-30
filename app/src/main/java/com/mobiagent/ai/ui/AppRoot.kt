package com.mobiagent.ai.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.mobiagent.ai.data.PreferencesStore

@Composable
fun AppRoot(
    viewModel: HomeViewModel,
    prefsStore: PreferencesStore,
    appCatalog: com.mobiagent.ai.apps.AppCatalog
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val ui by viewModel.uiState.collectAsState()

    // Wait for persisted DataStore prefs before choosing Onboarding vs Home (prevents startup flash).
    val prefsOrNull by prefsStore.prefs.collectAsState(initial = null)
    val prefs = prefsOrNull
    if (prefs == null) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }
    val showOnboarding = !prefs.hasCompletedOnboarding

    if (showOnboarding) {
        OnboardingScreen(
            appCatalog = appCatalog,
            prefsStore = prefsStore,
            ui = ui,
            onSaveApiKey = viewModel::saveApiKey,
            onFinish = { /* completion is reflected via prefs.hasCompletedOnboarding */ }
        )
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Text("🎙") }, label = { Text("Chat") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Text("🖥") }, label = { Text("Screen") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 }, icon = { Text("📱") }, label = { Text("Apps") })
                NavigationBarItem(selected = tab == 3, onClick = { tab = 3 }, icon = { Text("🗂") }, label = { Text("Hub") })
                NavigationBarItem(selected = tab == 4, onClick = { tab = 4 }, icon = { Text("📋") }, label = { Text("Tasks") })
                NavigationBarItem(selected = tab == 5, onClick = { tab = 5 }, icon = { Text("⚙") }, label = { Text("Settings") })
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            when (tab) {
                0 -> HomeScreen(viewModel = viewModel, ui = ui, onOpenSettings = { tab = 5 }, onOpenTasks = { tab = 4 })
                1 -> ScreenTab(viewModel = viewModel, ui = ui)
                2 -> AppsTab(viewModel = viewModel, ui = ui)
                3 -> HubScreen(viewModel = viewModel, ui = ui)
                4 -> TasksScreen(viewModel = viewModel, ui = ui, onOpenHome = { tab = 0 })
                else -> SettingsScreen(viewModel = viewModel, ui = ui, prefsStore = prefsStore, appCatalog = appCatalog)
            }
        }
    }

    ui.pendingApproval?.let { pending ->
        ApprovalDialog(
            pending = pending,
            onConfirm = viewModel::approvePending,
            onCancel = viewModel::denyPending,
            onUpdateDraft = viewModel::updateApprovalDraft
        )
    }
}
