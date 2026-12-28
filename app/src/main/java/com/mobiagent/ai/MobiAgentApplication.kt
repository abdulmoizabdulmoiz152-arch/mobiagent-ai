package com.mobiagent.ai

import android.app.Application
import com.mobiagent.ai.agent.AgentEngine
import com.mobiagent.ai.agent.ApprovalCoordinator
import com.mobiagent.ai.data.AppDatabase
import com.mobiagent.ai.data.PreferencesStore
import com.mobiagent.ai.policy.PolicyEngine
import com.mobiagent.ai.providers.AiProvider
import com.mobiagent.ai.providers.GeminiProvider
import com.mobiagent.ai.security.SecretStore
import com.mobiagent.ai.tools.CreateLocalNoteTool
import com.mobiagent.ai.tools.OpenAppTool
import com.mobiagent.ai.tools.OpenUriTool
import com.mobiagent.ai.tools.ShareTextTool
import com.mobiagent.ai.tools.SpeakResponseTool
import com.mobiagent.ai.tools.ToolRegistry
import com.mobiagent.ai.tools.WebSearchHandoffTool
import com.mobiagent.ai.voice.VoiceController

/** Manual dependency container (single-module P0 slice). */
import com.mobiagent.ai.assistant.AssistantStateStore

class AppContainer(app: Application) {
    val stateStore = AssistantStateStore()
    val db: AppDatabase = AppDatabase.get(app)
    val secretStore = SecretStore(app)
    val prefsStore = PreferencesStore(app)
    val provider: AiProvider = GeminiProvider()
    val policy = PolicyEngine()
    val approvals = ApprovalCoordinator()
    val registry = ToolRegistry().apply {
        register(SpeakResponseTool())
        register(OpenUriTool(app))
        register(OpenAppTool(app))
        register(WebSearchHandoffTool(app))
        register(CreateLocalNoteTool(db.localNoteDao()))
        register(ShareTextTool(app))
    }
    val engine = AgentEngine(registry, policy, db, approvals)
    val voice = VoiceController(app)
}

class MobiAgentApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
