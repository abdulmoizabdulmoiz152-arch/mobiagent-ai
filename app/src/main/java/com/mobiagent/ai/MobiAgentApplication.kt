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
import kotlinx.coroutines.flow.first
import com.mobiagent.ai.accessibility.AccessibilityController
import com.mobiagent.ai.agents.AgentOrchestrator
import com.mobiagent.ai.external.ExternalToolRegistry
import com.mobiagent.ai.external.FreebuffAdapter
import com.mobiagent.ai.external.GoogleAIStudioAdapter
import com.mobiagent.ai.external.AntigravityAdapter
import com.mobiagent.ai.performance.PerformanceMonitor
import com.mobiagent.ai.project.ProjectBuilder
import com.mobiagent.ai.project.ProjectRepository
import com.mobiagent.ai.session.ConversationSessionManager
import com.mobiagent.ai.tools.CreateLocalNoteTool
import com.mobiagent.ai.tools.OpenAppTool
import com.mobiagent.ai.tools.OpenUriTool
import com.mobiagent.ai.tools.ShareTextTool
import com.mobiagent.ai.tools.SpeakResponseTool
import com.mobiagent.ai.tools.ToolRegistry
import com.mobiagent.ai.tools.WhatsAppSendTool
import com.mobiagent.ai.tools.WebSearchHandoffTool
import com.mobiagent.ai.tools.WebSearchResearchTool
import com.mobiagent.ai.tools.CreateProjectFileTool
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
    val projectRepository = ProjectRepository(app)
    val projectBuilder = ProjectBuilder(app, projectRepository)
    val registry = ToolRegistry().apply {
        register(SpeakResponseTool())
        register(OpenUriTool(app))
        register(OpenAppTool(app))
        register(WebSearchHandoffTool(app))
        register(CreateLocalNoteTool(db.localNoteDao()))
        register(ShareTextTool(app))
        register(WhatsAppSendTool(app))
        register(WebSearchResearchTool(context = app))
        register(CreateProjectFileTool(builder = projectBuilder))
    }
    val engine = AgentEngine(registry, policy, db, approvals)
    val voice = VoiceController(app)
    val accessibilityController = AccessibilityController(app, prefsStore)
    val screenCaptureController = com.mobiagent.ai.screen.ScreenCaptureController(app)
    val screenShareManager = com.mobiagent.ai.screen.ScreenShareManager(app, screenCaptureController)
    val agentOrchestrator = AgentOrchestrator(provider = provider, registry = registry)
    val performanceMonitor = PerformanceMonitor(app)
    val externalToolRegistry = ExternalToolRegistry().apply {
        register(FreebuffAdapter())
        register(GoogleAIStudioAdapter())
        register(AntigravityAdapter())
    }
    val conversationManager = ConversationSessionManager(
        context = app,
        stateStore = stateStore,
        secretStore = secretStore,
        modelIdProvider = {
            val configured = runCatching { kotlinx.coroutines.runBlocking { prefsStore.prefs.first().modelId } }.getOrDefault("gemini-3.5-flash-lite")
            if (configured.contains("live", ignoreCase = true)) configured else "gemini-live-1"
        },
        localeProvider = {
            runCatching { kotlinx.coroutines.runBlocking { prefsStore.prefs.first().responseLanguageTag } }.getOrDefault("en-US")
        }
    )
}

/** Holds the active AccessibilityController so MobiAccessibilityService can forward events. */
object AccessibilityServiceHolder {
    var controller: AccessibilityController? = null
}

class MobiAgentApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        AccessibilityServiceHolder.controller = container.accessibilityController
    }
}
