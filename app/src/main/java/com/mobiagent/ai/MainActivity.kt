package com.mobiagent.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.mobiagent.ai.ui.AppRoot
import com.mobiagent.ai.ui.HomeViewModel
import com.mobiagent.ai.agent.AppForegroundState
import com.mobiagent.ai.ui.theme.MobiAgentTheme

class MainActivity : ComponentActivity() {
    private val viewModel: HomeViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        AppForegroundState.isVisible = true
        viewModel.refreshPermissionStatuses()
    }

    override fun onPause() {
        AppForegroundState.isVisible = false
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val ui by viewModel.uiState.collectAsState()
            val app = applicationContext as MobiAgentApplication
            MobiAgentTheme(darkTheme = ui.darkTheme) {
                AppRoot(
                    viewModel = viewModel,
                    prefsStore = app.container.prefsStore,
                    appCatalog = com.mobiagent.ai.apps.AppCatalog(app)
                )
            }
        }
    }
}