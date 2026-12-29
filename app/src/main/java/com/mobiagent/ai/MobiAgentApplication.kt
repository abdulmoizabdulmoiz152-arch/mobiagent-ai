package com.mobiagent.ai

import android.app.Application
import com.mobiagent.ai.accessibility.AccessibilityController
import com.mobiagent.ai.agent.AgentEngine
import com.mobiagent.ai.agent.ApprovalCoordinator
import com.mobiagent.ai.agents.AgentOrchestrator
import com.mobiagent.ai.assistant.AssistantStateStore
import com.mobiagent.ai.data.AppDatabase
import com.mobiagent.ai.data.PreferencesStore
import com.mobiagent.ai.external.AntigravityAdapter
import com.mobiagent.ai.external.ExternalToolRegistry
import com.mobiagent.ai.external.FreebuffAdapter
import com.mobiagent.ai.external.GoogleAIStudioAdapter
import com.mobiagent.ai.memory.MemoryDatabase
import com.mobiagent.ai.memory.MemoryRepository
import com.mobiagent.ai.performance.PerformanceMonitor
import com.mobiagent.ai.policy.PolicyEngine
import com.mobiagent.ai.project.ProjectBuilder
import com.mobiagent.ai.project.ProjectRepository
import com.mobiagent.ai.providers.AiProvider
import com.mobiagent.ai.providers.GeminiProvider
import com.mobiagent.ai.providers.ProviderManager
import com.mobiagent.ai.research.ResearchEngine
import com.mobiagent.ai.research.ResearchRepository
import com.mobiagent.ai.screen.ScreenUnderstandingManager
import com.mobiagent.ai.security.SecretStore
import com.mobiagent.ai.session.ConversationSessionManager
import com.mobiagent.ai.tasks.TaskQueueManager
import com.mobiagent.ai.tools.CreateLocalNoteTool
import com.mobiagent.ai.tools.CreateProjectFileTool
import com.mobiagent.ai.tools.OpenAppTool
import com.mobiagent.ai.tools.OpenUriTool
import com.mobiagent.ai.tools.ReadScreenTool
import com.mobiagent.ai.tools.ScrollScreenTool
import com.mobiagent.ai.tools.ShareTextTool
import com.mobiagent.ai.tools.SpeakResponseTool
import com.mobiagent.ai.tools.TapScreenTool
import com.mobiagent.ai.tools.ToolRegistry
import com.mobiagent.ai.tools.TypeTextTool
import com.mobiagent.ai.tools.WebSearchHandoffTool
import com.mobiagent.ai.tools.WebSearchResearchTool
import com.mobiagent.ai.tools.WhatsAppSendTool
import com.mobiagent.ai.voice.VoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Manual dependency container (single-module P0 slice). */
class AppContainer(app: Application) {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val stateStore = AssistantStateStore()
    val db: AppDatabase = AppDatabase.get(app)
    val secretStore = SecretStore(app)
    val prefsStore = PreferencesStore(app)
    val memoryRepository = MemoryRepository(app)
    val researchRepository = ResearchRepository(app)
    val researchEngine = ResearchEngine()
    val provider: AiProvider = GeminiProvider()
    val providerManager = ProviderManager(listOf(provider)) { _ ->
        if (secretStore.has("gemini_key")) setOf("gemini") else emptySet()
    }
    val policy = PolicyEngine()
    val approvals = ApprovalCoordinator()
    val projectRepository = ProjectRepository(app)
    val projectBuilder = ProjectBuilder(app, projectRepository)
    val taskQueueManager = TaskQueueManager(app)
    val accessibilityController = AccessibilityController(app, prefsStore)
    val registry = ToolRegistry().apply {
        register(SpeakResponseTool())
        register(OpenUriTool(app))
        register(OpenAppTool(app, prefsStore))
        register(WebSearchHandoffTool(app))
        register(CreateLocalNoteTool(db.localNoteDao()))
        register(ShareTextTool(app))
        register(WhatsAppSendTool(app, prefsStore))
        register(WebSearchResearchTool(context = app))
        register(CreateProjectFileTool(builder = projectBuilder))
        register(ReadScreenTool(accessibilityController))
        register(TapScreenTool(accessibilityController))
        register(TypeTextTool(accessibilityController))
        register(ScrollScreenTool(accessibilityController))
    }
    val engine = AgentEngine(
        registry = registry,
        policy = policy,
        db = db,
        approvals = approvals,
        memoryContextProvider = { query ->
            runCatching { memoryRepository.contextFor(query) }.getOrDefault("")
        },
        voiceIdentityProvider = { currentPrefs().voiceIdentity }
    )
    val voice = VoiceController(app)
    val screenCaptureController = com.mobiagent.ai.screen.ScreenCaptureController(app)
    val screenShareManager = com.mobiagent.ai.screen.ScreenShareManager(app, screenCaptureController)
    val screenUnderstandingManager = ScreenUnderstandingManager(provider = provider)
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
            val configured = currentPrefs().modelId
            // Live-capable model IDs are user-configurable; fall back to a documented Live model.
            if (configured.contains("live", ignoreCase = true)) configured else DEFAULT_LIVE_MODEL_ID
        },
        localeProvider = { currentPrefs().responseLanguageTag },
        voiceIdentityProvider = { currentPrefs().voiceIdentity },
        memoryRepository = memoryRepository
    )

    init {
        appScope.launch { runCatching { memoryRepository.migrateLegacyIfNeeded() } }
        appScope.launch { runCatching { taskQueueManager.recoverInterrupted() } }
    }

    private fun currentPrefs() = runCatching {
        kotlinx.coroutines.runBlocking { prefsStore.prefs.first() }
    }.getOrDefault(com.mobiagent.ai.data.UserPrefs())

    companion object {
        const val DEFAULT_LIVE_MODEL_ID = "gemini-2.0-flash-live-001"
    }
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
        if (com.mobiagent.ai.accessibility.MobiAccessibilityService.instance != null) {
            container.accessibilityController.checkServiceEnabled()
        }
    }
}
