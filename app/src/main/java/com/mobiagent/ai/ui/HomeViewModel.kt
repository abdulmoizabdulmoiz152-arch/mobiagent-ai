package com.mobiagent.ai.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.mobiagent.ai.AppContainer
import com.mobiagent.ai.MobiAgentApplication
import com.mobiagent.ai.agent.PendingApproval
import com.mobiagent.ai.data.TaskEntity
import com.mobiagent.ai.data.TaskStepEntity
import com.mobiagent.ai.data.deleteTaskCascade
import com.mobiagent.ai.external.ExternalToolInfo
import com.mobiagent.ai.memory.MemoryEntity
import com.mobiagent.ai.memory.MemoryExtraction
import com.mobiagent.ai.project.ProjectFile
import com.mobiagent.ai.project.ProjectImportResult
import com.mobiagent.ai.providers.ProviderResult
import com.mobiagent.ai.providers.ProviderStatus
import com.mobiagent.ai.research.ResearchEngine
import com.mobiagent.ai.research.ResearchEntity
import com.mobiagent.ai.research.ResearchSummarizer
import com.mobiagent.ai.screen.ScreenAnalysisResult
import com.mobiagent.ai.screen.ScreenSharePolicy
import com.mobiagent.ai.tasks.QueueExecutionOutcome
import com.mobiagent.ai.tasks.TaskQueueExecution
import com.mobiagent.ai.tasks.TaskQueuePolicy
import com.mobiagent.ai.voice.UrduVoiceIdentity
import com.mobiagent.ai.wake.WakeWordModelDownloader
import com.mobiagent.ai.wake.WakeWordModelProvisioner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class AgentUiState(
    val assistantOn: Boolean = false,
    val assistantState: com.mobiagent.ai.assistant.AssistantState = com.mobiagent.ai.assistant.AssistantState.OFF,
    val statusLine: String = "OFF — assistant inactive",
    val hasApiKey: Boolean = false,
    val modelId: String = "gemini-3.5-flash-lite",
    val testing: Boolean = false,
    val connectionResult: String? = null,
    val dataNotice: String? = null,
    val thinking: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val draftCommand: String = "",
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val voiceNotice: String? = null,
    val responseLanguageTag: String = "en-US",
    val voiceIdentity: String = "neutral",
    val ttsEnabled: Boolean = true,
    val darkTheme: Boolean = true,
    val memoryEnabled: Boolean = true,
    val memoryLocalOnly: Boolean = true,
    val cloudSyncOptIn: Boolean = false,
    val appAllowlist: Set<String> = emptySet(),
    val pendingApproval: PendingApproval? = null,
    val toolIds: List<String> = emptyList(),
    val sttAvailable: Boolean = true,
    val screenShareActive: Boolean = false,
    val screenSecondsRemaining: Int = 0,
    val screenWarning: Boolean = false,
    val screenDurationSec: Int = 120,
    val screenCurrentTotalSec: Int = 120,
    val screenAnalyzing: Boolean = false,
    val screenAnalysisSummary: String? = null,
    val screenNotice: String? = null,
    val wakeModelInstalled: Boolean = false,
    val wakeModelBusy: Boolean = false,
    val wakeModelProgress: String = "",
    val wakeModelMessage: String? = null,
    val accessibilityEnabled: Boolean = false,
    val accessibilityEnabledInSettings: Boolean = false,
    val accessibilityConnected: Boolean = false,
    val micGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
    val contactsGranted: Boolean = false,
    val wakeEngineMode: String = "auto",
    val voiceCommandRunning: Boolean = false,
    val performanceReport: String = "Tap Refresh to measure current memory, storage and battery.",
    val performanceBusy: Boolean = false,
    val lastCacheFreed: String? = null,
    val providerStatuses: List<ProviderStatus> = emptyList(),
    val externalStatuses: List<ExternalToolInfo> = emptyList(),
    val queueNotice: String? = null,
    val projectMessage: String? = null,
    val projectImportNeedsOverwrite: Boolean = false,
    val researchSummary: String? = null,
    val researchBusy: Boolean = false,
    val orchestratorReport: String? = null,
    val orchestratorRunning: Boolean = false,
    val memoryNotice: String? = null
)

/**
 * Runs a suspending operation and converts ordinary failures into [Result.failure],
 * while letting coroutine cancellation propagate unchanged.
 */
internal suspend fun <T> runCancellableCatching(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}

internal fun readableFailure(error: Throwable): String = when (error) {
    is java.net.SocketTimeoutException,
    is java.io.InterruptedIOException -> "Request timed out — check your connection and try again."
    is java.net.UnknownHostException,
    is java.net.ConnectException,
    is java.net.NoRouteToHostException -> "Network unavailable — check your connection and try again."
    else -> "Unexpected error (${error.javaClass.simpleName}). Please try again."
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val container: AppContainer =
        (app.applicationContext as MobiAgentApplication).container

    private val _uiState = MutableStateFlow(
        AgentUiState(
            hasApiKey = runCatching { container.secretStore.has(KEY_NAME) }.getOrDefault(false),
            toolIds = container.registry.all().map { it.descriptor.id },
            sttAvailable = container.voice.sttAvailable
        )
    )
    val uiState: StateFlow<AgentUiState> = _uiState

    val tasks: StateFlow<List<TaskEntity>> = container.db.taskDao().observeRecent()
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val latestSteps: StateFlow<List<TaskStepEntity>> = tasks
        .map { it.firstOrNull()?.id ?: -1L }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id < 0) flowOf(emptyList()) else container.db.taskStepDao().observeForTask(id)
        }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val queuedTasks: StateFlow<List<com.mobiagent.ai.tasks.TaskEntity>> =
        container.taskQueueManager.observeAll()
            .catch { emit(emptyList()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val selectedTaskId = MutableStateFlow<Long?>(null)

    val selectedSteps: StateFlow<List<TaskStepEntity>> = selectedTaskId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else container.db.taskStepDao().observeForTask(id)
        }
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _memories = MutableStateFlow<List<MemoryEntity>>(emptyList())
    val memories: StateFlow<List<MemoryEntity>> = _memories

    private val _projectFiles = MutableStateFlow<List<ProjectFile>>(emptyList())
    val projectFiles: StateFlow<List<ProjectFile>> = _projectFiles

    private val _researchHistory = MutableStateFlow<List<ResearchEntity>>(emptyList())
    val researchHistory: StateFlow<List<ResearchEntity>> = _researchHistory

    private var activeTaskJob: Job? = null
    private var taskGeneration = 0L
    private var nextMessageId = 1L
    private var pendingImportUri: Uri? = null

    /**
     * Launches a background UI-state coroutine whose unexpected failure must be shown
     * in-app rather than crashing the main looper. Cancellation is always propagated.
     */
    private fun launchSafely(
        onError: ((Throwable) -> Unit)? = null,
        block: suspend () -> Unit
    ) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val onErrorHandler = onError
                if (onErrorHandler != null) {
                    onErrorHandler(e)
                } else {
                    _uiState.update {
                        it.copy(dataNotice = "A background update failed. Please try again.")
                    }
                }
            }
        }
    }

    init {
        launchSafely(
            onError = {
                _uiState.update {
                    it.copy(dataNotice = "Could not load saved preferences. Defaults are in use.")
                }
            }
        ) {
            container.prefsStore.prefs.collect { prefs ->
                _uiState.update {
                    it.copy(
                        darkTheme = prefs.darkTheme,
                        ttsEnabled = prefs.ttsEnabled,
                        responseLanguageTag = prefs.responseLanguageTag,
                        modelId = prefs.modelId,
                        voiceIdentity = prefs.voiceIdentity,
                        memoryEnabled = prefs.memoryEnabled,
                        memoryLocalOnly = prefs.memoryLocalOnly,
                        cloudSyncOptIn = prefs.cloudSyncOptIn,
                        appAllowlist = prefs.allowedPackages,
                        wakeEngineMode = prefs.wakeEngineMode,
                        screenDurationSec = if (it.screenShareActive) it.screenDurationSec else prefs.screenShareDurationSec
                    )
                }
            }
        }
        launchSafely {
            container.voice.transcript.collect { text ->
                if (text.isNotBlank()) {
                    _uiState.update { it.copy(draftCommand = text) }
                }
            }
        }
        launchSafely {
            container.voice.isListening.collect { listening ->
                _uiState.update { it.copy(isListening = listening) }
            }
        }
        launchSafely {
            container.voiceCommandBusy.collect { busy ->
                _uiState.update { it.copy(voiceCommandRunning = busy) }
            }
        }
        launchSafely {
            container.voice.speaking.collect { speaking ->
                _uiState.update { it.copy(isSpeaking = speaking) }
            }
        }
        launchSafely {
            container.voice.voiceNotice.collect { notice ->
                _uiState.update { it.copy(voiceNotice = notice) }
            }
        }
        container.screenContextProvider = { _uiState.value.screenAnalysisSummary.orEmpty() }
        launchSafely {
            container.stateStore.state.collect { state ->
                _uiState.update { current ->
                    current.copy(
                        assistantState = state,
                        assistantOn = when (state) {
                            com.mobiagent.ai.assistant.AssistantState.STARTING,
                            com.mobiagent.ai.assistant.AssistantState.INITIALIZING,
                            com.mobiagent.ai.assistant.AssistantState.LISTENING_FOR_WAKE_WORD,
                            com.mobiagent.ai.assistant.AssistantState.WAKE_WORD_DETECTED,
                            com.mobiagent.ai.assistant.AssistantState.CAPTURING_USER_SPEECH,
                            com.mobiagent.ai.assistant.AssistantState.TRANSCRIBING,
                            com.mobiagent.ai.assistant.AssistantState.PROCESSING_AI_REQUEST,
                            com.mobiagent.ai.assistant.AssistantState.SPEAKING_RESPONSE,
                            com.mobiagent.ai.assistant.AssistantState.RETURNING_TO_LISTENING -> true
                            else -> false
                        },
                        statusLine = statusLineForState(state)
                    )
                }
            }
        }
        launchSafely {
            container.voiceEvents.collect { event ->
                when (event) {
                    is com.mobiagent.ai.session.VoiceUiEvent.UserSaid -> {
                        _uiState.update {
                            it.copy(
                                messages = it.messages + ChatMessage(
                                    id = nextMessageId++,
                                    fromUser = true,
                                    text = event.text
                                ),
                                draftCommand = ""
                            )
                        }
                    }
                    is com.mobiagent.ai.session.VoiceUiEvent.AssistantSaid -> {
                        _uiState.update {
                            it.copy(
                                messages = it.messages + ChatMessage(
                                    id = nextMessageId++,
                                    fromUser = false,
                                    text = event.text
                                )
                            )
                        }
                    }
                    is com.mobiagent.ai.session.VoiceUiEvent.Notice -> {
                        _uiState.update { it.copy(voiceNotice = event.text) }
                    }
                }
            }
        }
        launchSafely {
            container.approvals.pending.collect { pending ->
                _uiState.update { it.copy(pendingApproval = pending) }
            }
        }
        launchSafely {
            container.accessibilityController.isEnabled.collect { enabled ->
                _uiState.update { it.copy(accessibilityEnabled = enabled) }
            }
        }
        launchSafely {
            container.accessibilityController.isEnabledInSettings.collect { inSettings ->
                _uiState.update { it.copy(accessibilityEnabledInSettings = inSettings) }
            }
        }
        launchSafely {
            container.accessibilityController.isConnected.collect { connected ->
                _uiState.update { it.copy(accessibilityConnected = connected) }
            }
        }
        // Initial local status loading (non-network).
        refreshWakeStatus()
        refreshProviderStatuses()
        refreshPermissionStatuses()
        launchSafely {
            _uiState.update {
                it.copy(externalStatuses = container.externalToolRegistry.list())
            }
        }
        refreshMemories()
        refreshProjectFiles()
        refreshResearchHistory()
    }

    fun toggleAssistant(on: Boolean) {
        if (on) {
            // Never start a microphone foreground service without runtime permission: on
            // Android 12 that crashes with ForegroundServiceDidNotStartInTimeException.
            if (androidx.core.content.ContextCompat.checkSelfPermission(
                    getApplication(),
                    android.Manifest.permission.RECORD_AUDIO
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                container.stateStore.set(com.mobiagent.ai.assistant.AssistantState.PERMISSION_REQUIRED)
                _uiState.update {
                    it.copy(
                        assistantOn = false,
                        statusLine = "PERMISSION REQUIRED — allow microphone access, then tap Turn ON"
                    )
                }
                return
            }
            val current = container.stateStore.get()
            if (current != com.mobiagent.ai.assistant.AssistantState.OFF &&
                current != com.mobiagent.ai.assistant.AssistantState.ERROR &&
                current != com.mobiagent.ai.assistant.AssistantState.PERMISSION_REQUIRED
            ) return
            val status = "STARTING — activating assistant"
            container.stateStore.set(com.mobiagent.ai.assistant.AssistantState.STARTING)
            val intent = android.content.Intent(getApplication(), com.mobiagent.ai.service.AssistantForegroundService::class.java)
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    getApplication<android.app.Application>().startForegroundService(intent)
                } else {
                    getApplication<android.app.Application>().startService(intent)
                }
            } catch (e: Exception) {
                container.stateStore.set(com.mobiagent.ai.assistant.AssistantState.ERROR)
                _uiState.update { it.copy(assistantOn = false, statusLine = "ERROR — could not start assistant service") }
                return
            }
            _uiState.update { it.copy(assistantOn = true, statusLine = status) }
        } else {
            val wasThinking = _uiState.value.thinking
            taskGeneration++
            activeTaskJob?.cancel()
            activeTaskJob = null
            container.approvals.cancelPending()
            container.voice.cancelListening()
            container.voice.stopSpeaking()
            container.conversationManager.stop()
            try {
                getApplication<android.app.Application>().stopService(android.content.Intent(getApplication(), com.mobiagent.ai.service.AssistantForegroundService::class.java))
            } catch (_: Exception) { }
            container.stateStore.set(com.mobiagent.ai.assistant.AssistantState.OFF)
            _uiState.update {
                it.copy(
                    assistantOn = false,
                    thinking = false,
                    statusLine = "OFF — assistant inactive",
                    isListening = false,
                    messages = if (wasThinking) {
                        it.messages + ChatMessage(id = nextMessageId++, fromUser = false, text = "Stopped.")
                    } else it.messages
                )
            }
        }
    }

    fun startScreenShareConsentIntent(): android.content.Intent =
        container.screenCaptureController.createConsentIntent()

    fun onScreenConsentResult(resultCode: Int, data: android.content.Intent?) {
        if (resultCode != android.app.Activity.RESULT_OK || data == null) return
        val duration = ScreenSharePolicy.normalizeDurationSeconds(_uiState.value.screenDurationSec)
        container.screenUnderstandingManager.setSessionActive(true)
        val started = container.screenShareManager.startSession(
            resultCode = resultCode,
            data = data,
            durationSec = duration,
            onFrame = { jpeg -> handleScreenFrame(jpeg) },
            onTick = { remaining -> handleScreenTick(remaining) },
            onWarning = {
                _uiState.update { it.copy(screenWarning = true) }
            },
            onComplete = { handleScreenComplete() },
            onError = { message ->
                container.screenUnderstandingManager.setSessionActive(false)
                _uiState.update {
                    it.copy(
                        screenShareActive = false,
                        screenSecondsRemaining = 0,
                        screenWarning = false,
                        screenNotice = message
                    )
                }
            }
        )
        if (!started) {
            container.screenUnderstandingManager.setSessionActive(false)
            _uiState.update { it.copy(screenNotice = "A screen-share session is already active or could not start.") }
            return
        }
        _uiState.update {
            it.copy(
                screenShareActive = true,
                screenWarning = false,
                screenCurrentTotalSec = duration,
                screenSecondsRemaining = duration,
                screenAnalysisSummary = null,
                screenNotice = null
            )
        }
    }

    private fun handleScreenFrame(jpeg: ByteArray) {
        container.conversationManager.onScreenFrame(jpeg)
        if (!_uiState.value.screenShareActive) return
        if (_uiState.value.screenAnalyzing) return
        if (!container.screenUnderstandingManager.shouldAnalyze()) return
        val key = runCatching { container.secretStore.load(KEY_NAME)?.reveal() }.getOrNull()
        val model = _uiState.value.modelId
        _uiState.update { it.copy(screenAnalyzing = true) }
        viewModelScope.launch {
            val result = try {
                container.screenUnderstandingManager.analyze(jpeg, key, model)
            } catch (e: CancellationException) {
                _uiState.update { it.copy(screenAnalyzing = false) }
                throw e
            } catch (e: Exception) {
                ScreenAnalysisResult.Failure("Screen analysis failed (${e.javaClass.simpleName}).")
            }
            _uiState.update { state ->
                when (result) {
                    is ScreenAnalysisResult.Success -> state.copy(
                        screenAnalyzing = false,
                        screenAnalysisSummary = result.description,
                        screenNotice = null
                    )
                    is ScreenAnalysisResult.Failure -> state.copy(
                        screenAnalyzing = false,
                        screenNotice = if (state.screenShareActive) result.message else null
                    )
                    is ScreenAnalysisResult.Skipped -> state.copy(screenAnalyzing = false)
                }
            }
        }
    }

    private fun handleScreenTick(remaining: Int) {
        _uiState.update {
            it.copy(
                screenShareActive = true,
                screenSecondsRemaining = remaining,
                screenWarning = remaining <= ScreenSharePolicy.WARNING_AT_SEC
            )
        }
    }

    private fun handleScreenComplete() {
        container.screenUnderstandingManager.setSessionActive(false)
        _uiState.update {
            it.copy(
                screenShareActive = false,
                screenSecondsRemaining = 0,
                screenWarning = false,
                screenAnalyzing = false,
                screenAnalysisSummary = null
            )
        }
    }

    fun extendScreenShare(newTotalSec: Int) {
        if (newTotalSec !in ScreenSharePolicy.ALLOWED_DURATIONS) return
        val extended = container.screenShareManager.extendSession(
            newTotalSec = newTotalSec,
            onTick = { remaining -> handleScreenTick(remaining) },
            onWarning = { _uiState.update { it.copy(screenWarning = true) } },
            onComplete = { handleScreenComplete() }
        )
        if (extended) {
            _uiState.update { it.copy(screenCurrentTotalSec = newTotalSec, screenWarning = false) }
        } else {
            _uiState.update { it.copy(screenNotice = "Only an active session can be extended to a longer allowed duration.") }
        }
    }

    fun stopScreenShare() {
        container.screenShareManager.stop()
        handleScreenComplete()
        _uiState.update { it.copy(screenNotice = null) }
    }

    fun setScreenDuration(seconds: Int) {
        val v = ScreenSharePolicy.normalizeDurationSeconds(seconds)
        _uiState.update { it.copy(screenDurationSec = v) }
        savePreference("Could not save the screen-share duration.") {
            container.prefsStore.setScreenShareDurationSec(v)
        }
    }

    fun onCommandChange(text: String) {
        _uiState.update { it.copy(draftCommand = text) }
    }

    fun saveApiKey(input: String): Boolean {
        val key = input.trim()
        if (key.isEmpty()) return false
        if (key.any { it.code !in 0x21..0x7e }) {
            _uiState.update {
                it.copy(connectionResult = "API key contains unsupported characters (spaces, line breaks, or non-ASCII characters). Paste the key again.")
            }
            return false
        }
        return try {
            container.secretStore.save(KEY_NAME, key)
            _uiState.update {
                it.copy(
                    hasApiKey = true,
                    connectionResult = null,
                    statusLine = if (it.assistantOn) statusLineForState(it.assistantState) else "Gemini key saved (encrypted)"
                )
            }
            refreshProviderStatuses()
            true
        } catch (e: Exception) {
            _uiState.update {
                it.copy(connectionResult = "Could not save the API key securely on this device. Please try again.")
            }
            false
        }
    }

    fun deleteApiKey() {
        try {
            container.secretStore.delete(KEY_NAME)
        } catch (e: Exception) {
            _uiState.update { it.copy(connectionResult = "Could not delete the stored API key. Please try again.") }
            return
        }
        _uiState.update {
            it.copy(
                hasApiKey = false,
                connectionResult = null,
                statusLine = if (it.assistantOn) "SETUP NEEDED — add a Gemini API key in Settings" else "OFF — assistant inactive"
            )
        }
        refreshProviderStatuses()
    }

    fun testConnection() {
        val key = try {
            container.secretStore.load(KEY_NAME)?.reveal()
        } catch (e: Exception) {
            _uiState.update { it.copy(connectionResult = "Could not read the saved API key. Save it again in Settings.") }
            return
        }
        if (key.isNullOrBlank()) {
            _uiState.update { it.copy(connectionResult = "No API key saved.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(testing = true, connectionResult = "Testing connection…") }
            try {
                val outcome = runCancellableCatching { container.provider.validateKey(key) }
                val message = outcome.fold(
                    onSuccess = { result ->
                        when (result) {
                            is ProviderResult.Success -> "Connection OK — Gemini accepted the key."
                            is ProviderResult.Failure -> "Failed (${result.error.code}): ${result.error.message}"
                        }
                    },
                    onFailure = { error -> "Connection test failed: ${readableFailure(error)}" }
                )
                _uiState.update { it.copy(testing = false, connectionResult = message) }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(testing = false, connectionResult = null) }
                throw e
            }
        }
    }

    private fun refreshProviderStatuses() {
        launchSafely {
            _uiState.update {
                it.copy(providerStatuses = container.providerManager.statuses(), externalStatuses = container.externalToolRegistry.list())
            }
        }
    }

    fun setFallbackProvider(providerId: String) {
        savePreference("Could not save the fallback provider preference.") {
            container.prefsStore.setFallbackProviderId(providerId.trim())
        }
    }

    fun submitCommand() {
        val text = _uiState.value.draftCommand.trim()
        if (text.isEmpty() || _uiState.value.thinking || _uiState.value.voiceCommandRunning) return
        val key = try {
            container.secretStore.load(KEY_NAME)?.reveal()
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    statusLine = "Could not read the saved API key. Save it again in Settings.",
                    messages = it.messages + ChatMessage(
                        id = nextMessageId++,
                        fromUser = false,
                        text = "Could not read the saved API key securely. Open Settings and save it again."
                    )
                )
            }
            return
        }
        if (key.isNullOrBlank()) {
            _uiState.update {
                it.copy(
                    statusLine = "No Gemini API key configured. Open Settings to add one.",
                    messages = it.messages + ChatMessage(
                        id = nextMessageId++,
                        fromUser = false,
                        text = "No API key configured yet. Add your Gemini API key in Settings to start."
                    )
                )
            }
            return
        }
        val model = _uiState.value.modelId
        val locale = _uiState.value.responseLanguageTag
        val screenContext = _uiState.value.screenAnalysisSummary.orEmpty()
        _uiState.update {
            it.copy(
                draftCommand = "",
                thinking = true,
                statusLine = "THINKING — planning your request…",
                messages = it.messages + ChatMessage(id = nextMessageId++, fromUser = true, text = text)
            )
        }
        // Conservative memory extraction for explicit preferences/facts in the user's own text.
        if (_uiState.value.memoryEnabled) {
            MemoryExtraction.extract(text)?.let { candidate ->
                launchSafely {
                    runCatching { container.memoryRepository.saveExtracted(candidate) }
                    refreshMemories()
                }
            }
        }
        val generation = ++taskGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val accessibilityContext = runCatching {
                    val (snapshot, _) = container.accessibilityController.snapshot()
                    if (snapshot != null && snapshot.text.isNotBlank()) {
                        "Active app: ${snapshot.packageName}\nVisible UI text (untrusted observation):\n${snapshot.text}"
                    } else ""
                }.getOrDefault("")
                val combinedContext = listOf(screenContext, accessibilityContext)
                    .filter { it.isNotBlank() }
                    .joinToString("\n\n")
                val outcome = runCancellableCatching {
                    container.engine.executeCommand(
                        command = text,
                        provider = container.provider,
                        apiKey = key,
                        modelId = model,
                        localeTag = locale,
                        additionalContext = combinedContext,
                        onReply = { reply ->
                            if (taskGeneration != generation) return@executeCommand
                            val formatted = UrduVoiceIdentity.fromPreference(_uiState.value.voiceIdentity)
                                .transformIfNeeded(reply)
                            val shouldSpeak = reply != "Stopped." &&
                                _uiState.value.ttsEnabled &&
                                _uiState.value.assistantOn
                            _uiState.update {
                                it.copy(messages = it.messages + ChatMessage(id = nextMessageId++, fromUser = false, text = formatted))
                            }
                            if (shouldSpeak) {
                                container.voice.speak(formatted, locale)
                            }
                        }
                    )
                }
                outcome.onFailure { error ->
                    if (taskGeneration != generation) return@onFailure
                    val errorText = "Something went wrong while handling that command: ${readableFailure(error)}"
                    _uiState.update {
                        it.copy(
                            messages = it.messages + ChatMessage(
                                id = nextMessageId++,
                                fromUser = false,
                                text = errorText
                            )
                        )
                    }
                }
            } finally {
                if (taskGeneration == generation) {
                    activeTaskJob = null
                    _uiState.update { state ->
                        if (!state.thinking) {
                            state
                        } else {
                            state.copy(
                                thinking = false,
                                statusLine = statusLineForState(state.assistantState)
                            )
                        }
                    }
                }
            }
        }
        activeTaskJob = job
        job.start()
    }

    fun startListening() {
        if (!_uiState.value.assistantOn) {
            _uiState.update { it.copy(statusLine = "Turn Assistant ON to use the microphone.") }
            return
        }
        container.voice.startListening(_uiState.value.responseLanguageTag)
    }

    fun stopListening() {
        container.voice.stopListening()
    }

    fun onMicDenied() {
        _uiState.update {
            it.copy(
                statusLine = "Microphone permission denied — text commands still work.",
                voiceNotice = "Microphone permission denied. You can still type commands."
            )
        }
    }

    fun stopSpeaking() {
        container.voice.stopSpeaking()
    }

    fun speakMessage(text: String) {
        container.voice.speak(text, _uiState.value.responseLanguageTag)
    }

    fun approvePending() {
        val pending = _uiState.value.pendingApproval ?: return
        container.approvals.resolve(pending.approvalId, approved = true)
    }

    fun denyPending() {
        val pending = _uiState.value.pendingApproval ?: return
        container.approvals.resolve(pending.approvalId, approved = false)
    }

    fun updateApprovalDraft(updatedArguments: JSONObject): Boolean {
        val pending = _uiState.value.pendingApproval ?: return false
        return runCatching { container.approvals.updateDraft(pending.approvalId, updatedArguments) }.getOrDefault(false)
    }

    fun stopTask() {
        val wasThinking = _uiState.value.thinking
        taskGeneration++
        activeTaskJob?.cancel()
        activeTaskJob = null
        container.approvals.cancelPending()
        container.voice.stopSpeaking()
        container.voice.cancelListening()
        _uiState.update {
            it.copy(
                thinking = false,
                isListening = false,
                statusLine = statusLineForState(it.assistantState),
                messages = if (wasThinking) {
                    it.messages + ChatMessage(id = nextMessageId++, fromUser = false, text = "Stopped.")
                } else it.messages
            )
        }
    }

    private fun savePreference(errorText: String, block: suspend () -> Unit) {
        launchSafely(
            onError = {
                _uiState.update { it.copy(dataNotice = errorText) }
            }
        ) {
            block()
            _uiState.update { it.copy(dataNotice = null) }
        }
    }

    fun setTtsEnabled(enabled: Boolean) {
        savePreference("Could not save the voice preference. Please try again.") {
            container.prefsStore.setTtsEnabled(enabled)
        }
    }

    fun setDarkTheme(enabled: Boolean) {
        savePreference("Could not save the theme preference. Please try again.") {
            container.prefsStore.setDarkTheme(enabled)
        }
    }

    fun setLanguage(tag: String) {
        savePreference("Could not save the language preference. Please try again.") {
            container.prefsStore.setLanguageTag(tag)
        }
    }

    fun setVoiceIdentity(identity: String) {
        val normalized = com.mobiagent.ai.data.PreferencesStore.normalizeVoiceIdentity(identity)
        _uiState.update { it.copy(voiceIdentity = normalized) }
        savePreference("Could not save the voice identity preference.") {
            container.prefsStore.setVoiceIdentity(normalized)
        }
    }

    fun setMemoryEnabled(enabled: Boolean) {
        savePreference("Could not save the memory preference.") {
            container.prefsStore.setMemoryEnabled(enabled)
        }
    }

    fun setMemoryLocalOnly(localOnly: Boolean) {
        savePreference("Could not save the local-only preference.") {
            container.prefsStore.setMemoryLocalOnly(localOnly)
        }
    }

    fun setModelId(modelId: String) {
        savePreference("Could not save the model preference. Please try again.") {
            container.prefsStore.setModelId(modelId.trim())
        }
    }

    fun setAppAllowlist(packages: Set<String>) {
        savePreference("Could not save the app allowlist.") {
            container.prefsStore.setAppAllowlist(packages.joinToString(","))
        }
    }

    fun setWakeEngineMode(mode: String) {
        val normalized = com.mobiagent.ai.data.PreferencesStore.normalizeWakeEngineMode(mode)
        _uiState.update { it.copy(wakeEngineMode = normalized) }
        savePreference("Could not save the wake engine mode.") {
            container.prefsStore.setWakeEngineMode(normalized)
        }
    }

    fun clearVoiceDiagnostics() {
        com.mobiagent.ai.voice.VoiceDiagnostics.clear()
    }

    // --- Memory ---

    fun refreshMemories(query: String = "") {
        launchSafely(
            onError = { _uiState.update { it.copy(memoryNotice = "Could not load memory.") } }
        ) {
            val list = if (query.isBlank()) container.memoryRepository.all() else container.memoryRepository.search(query)
            _memories.value = list
        }
    }

    fun addMemory(category: String, content: String, pinned: Boolean = false) {
        val clean = content.trim()
        if (clean.isEmpty()) return
        launchSafely(
            onError = { _uiState.update { it.copy(memoryNotice = "Could not save memory.") } }
        ) {
            val id = container.memoryRepository.save(
                category = category.trim().ifBlank { "fact" },
                content = clean,
                sensitivity = com.mobiagent.ai.memory.MemoryPolicy.classifySensitivity(clean),
                source = "manual",
                confidence = 1f,
                pinned = pinned
            )
            _uiState.update {
                it.copy(
                    memoryNotice = if (id != null) {
                        "Saved encrypted local memory."
                    } else {
                        "Not saved: empty, too long, or credential-like content is rejected."
                    }
                )
            }
            _memories.value = container.memoryRepository.all()
        }
    }

    fun updateMemory(id: Long, content: String) {
        launchSafely(
            onError = { _uiState.update { it.copy(memoryNotice = "Could not update memory.") } }
        ) {
            val ok = container.memoryRepository.updateContent(id, content)
            _uiState.update {
                it.copy(memoryNotice = if (ok) "Memory updated." else "Update rejected (empty, too long, or credential-like).")
            }
            _memories.value = container.memoryRepository.all()
        }
    }

    fun setMemoryPinned(memory: MemoryEntity, pinned: Boolean) {
        launchSafely(
            onError = { _uiState.update { it.copy(memoryNotice = "Could not change pin.") } }
        ) {
            container.memoryRepository.setPinned(memory.id, pinned)
            _memories.value = container.memoryRepository.all()
        }
    }

    fun deleteMemory(id: Long) {
        launchSafely(
            onError = { _uiState.update { it.copy(memoryNotice = "Could not delete memory.") } }
        ) {
            container.memoryRepository.delete(id)
            _memories.value = container.memoryRepository.all()
        }
    }

    fun exportMemoriesToUri(uri: Uri) {
        launchSafely(
            onError = { _uiState.update { it.copy(memoryNotice = "Could not export memory.") } }
        ) {
            val json = container.memoryRepository.exportJson()
            withContext(Dispatchers.IO) {
                getApplication<Application>().contentResolver.openOutputStream(uri, "w")?.use { out ->
                    out.write(json.toByteArray(Charsets.UTF_8))
                } ?: throw IllegalStateException("Could not open export destination")
            }
            _uiState.update { it.copy(memoryNotice = "Exported memory JSON (contains readable memory content).") }
        }
    }

    // --- Project workspace ---

    fun refreshProjectFiles() {
        launchSafely(
            onError = { _uiState.update { it.copy(projectMessage = "Could not load project files.") } }
        ) {
            _projectFiles.value = container.projectBuilder.listFiles()
        }
    }

    fun createProjectFile(path: String, content: String) {
        launchSafely(
            onError = { _uiState.update { it.copy(projectMessage = "Could not save project file.") } }
        ) {
            val ok = container.projectBuilder.createFile(path, content)
            _uiState.update {
                it.copy(projectMessage = if (ok) "Saved project file: $path" else "Rejected: invalid path/content or write failed.")
            }
            _projectFiles.value = container.projectBuilder.listFiles()
        }
    }

    fun deleteProjectFile(path: String) {
        launchSafely(
            onError = { _uiState.update { it.copy(projectMessage = "Could not delete project file.") } }
        ) {
            val ok = container.projectBuilder.deleteFile(path)
            _uiState.update { it.copy(projectMessage = if (ok) "Deleted $path" else "Could not delete $path") }
            _projectFiles.value = container.projectBuilder.listFiles()
        }
    }

    fun startProjectExport(uri: Uri) {
        launchSafely(
            onError = { _uiState.update { it.copy(projectMessage = "Could not export project.") } }
        ) {
            val ok = container.projectBuilder.exportToUri(uri)
            _uiState.update {
                it.copy(projectMessage = if (ok) "Project exported to ZIP." else "Export failed: workspace empty, unsafe path, or write error.")
            }
        }
    }

    fun importProject(uri: Uri, overwriteExisting: Boolean = false) {
        launchSafely(
            onError = { _uiState.update { it.copy(projectMessage = "Could not import project.") } }
        ) {
            val result = container.projectBuilder.importFromUri(uri, overwriteExisting)
            if (result.requiresOverwriteConfirmation) {
                pendingImportUri = uri
                _uiState.update {
                    it.copy(
                        projectImportNeedsOverwrite = true,
                        projectMessage = result.error ?: "Existing files conflict. Confirm overwrite to continue."
                    )
                }
            } else {
                pendingImportUri = null
                _uiState.update {
                    it.copy(
                        projectImportNeedsOverwrite = false,
                        projectMessage = when {
                            result.success -> "Imported and verified ${result.imported} file(s)."
                            else -> result.error ?: "Import failed."
                        }
                    )
                }
            }
            _projectFiles.value = container.projectBuilder.listFiles()
        }
    }

    fun confirmProjectImportOverwrite() {
        val uri = pendingImportUri ?: return
        pendingImportUri = null
        _uiState.update { it.copy(projectImportNeedsOverwrite = false) }
        importProject(uri, overwriteExisting = true)
    }

    fun cancelProjectImportOverwrite() {
        pendingImportUri = null
        _uiState.update { it.copy(projectImportNeedsOverwrite = false, projectMessage = "Import canceled; no files were overwritten.") }
    }

    // --- Research ---

    fun refreshResearchHistory() {
        launchSafely(
            onError = { _uiState.update { it.copy(dataNotice = "Could not load research history.") } }
        ) {
            _researchHistory.value = container.researchRepository.recent()
        }
    }

    fun runResearch(query: String) {
        val clean = query.trim()
        if (clean.isEmpty()) return
        _uiState.update { it.copy(researchBusy = true, researchSummary = "Searching…") }
        launchSafely(
            onError = {
                _uiState.update { it.copy(researchBusy = false, researchSummary = "Research failed: could not complete search.") }
            }
        ) {
            when (val result = container.researchEngine.search(clean)) {
                is ResearchEngine.ResearchSearchResult.Success -> {
                    val summary = ResearchSummarizer.summarize(clean, result.results)
                    runCatching { container.researchRepository.saveAll(clean, summary.citations) }
                    _researchHistory.value = container.researchRepository.recent()
                    _uiState.update { it.copy(researchBusy = false, researchSummary = summary.summaryText) }
                }
                is ResearchEngine.ResearchSearchResult.Failure -> {
                    _uiState.update { it.copy(researchBusy = false, researchSummary = "No results: ${result.error}") }
                }
            }
        }
    }

    // --- Multi-agent orchestration ---

    fun runOrchestrator(goal: String) {
        val clean = goal.trim()
        if (clean.isEmpty() || _uiState.value.orchestratorRunning) return
        val key = runCatching { container.secretStore.load(KEY_NAME)?.reveal() }.getOrNull()
        if (key.isNullOrBlank()) {
            _uiState.update { it.copy(orchestratorReport = "Add a Gemini API key in Settings first. No agents were invoked.") }
            return
        }
        val model = _uiState.value.modelId
        _uiState.update { it.copy(orchestratorRunning = true, orchestratorReport = "Planning and executing multi-agent workflow…") }
        launchSafely(
            onError = { error ->
                _uiState.update {
                    it.copy(orchestratorRunning = false, orchestratorReport = "Orchestration failed: ${readableFailure(error)}")
                }
            }
        ) {
            val report = container.agentOrchestrator.runWorkflow(goal = clean, apiKey = key, modelId = model)
            _uiState.update { it.copy(orchestratorRunning = false, orchestratorReport = report.summary()) }
        }
    }

    // --- Persistent task queue ---

    fun enqueueTask(goal: String) {
        val clean = goal.trim()
        if (clean.isEmpty()) return
        launchSafely(
            onError = { _uiState.update { it.copy(queueNotice = "Could not enqueue task.") } }
        ) {
            val outcome = container.taskQueueManager.enqueue(clean)
            _uiState.update {
                it.copy(
                    queueNotice = when {
                        outcome == null -> "Task rejected (empty or too long)."
                        outcome.duplicate -> "Duplicate active task detected — not queued again (id=${outcome.id})."
                        else -> "Queued task #${outcome.id}. It will retry with backoff on recoverable failure."
                    }
                )
            }
        }
    }

    fun runNextQueuedTask() {
        if (_uiState.value.thinking) {
            _uiState.update { it.copy(queueNotice = "Finish or stop the current command first.") }
            return
        }
        val key = runCatching { container.secretStore.load(KEY_NAME)?.reveal() }.getOrNull()
        if (key.isNullOrBlank()) {
            _uiState.update { it.copy(queueNotice = "Add a Gemini API key first; queued task was not executed.") }
            return
        }
        val model = _uiState.value.modelId
        val locale = _uiState.value.responseLanguageTag
        _uiState.update { it.copy(thinking = true, queueNotice = "Running next due queued task…") }
        val generation = ++taskGeneration
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val outcome: QueueExecutionOutcome? = container.taskQueueManager.executeNext { task ->
                    val status = container.engine.executeCommand(
                        command = task.goal,
                        provider = container.provider,
                        apiKey = key,
                        modelId = model,
                        localeTag = locale,
                        onReply = { reply ->
                            if (taskGeneration != generation) return@executeCommand
                            val formatted = UrduVoiceIdentity.fromPreference(_uiState.value.voiceIdentity)
                                .transformIfNeeded(reply)
                            _uiState.update {
                                it.copy(messages = it.messages + ChatMessage(id = nextMessageId++, fromUser = false, text = formatted))
                            }
                            if (_uiState.value.ttsEnabled && _uiState.value.assistantOn) {
                                container.voice.speak(formatted, locale)
                            }
                        }
                    )
                    if (status == com.mobiagent.ai.data.TaskStatus.SUCCEEDED) {
                        TaskQueueExecution(success = true, summary = "Completed by agent engine")
                    } else {
                        TaskQueueExecution(success = false, error = "Agent task ended with status $status")
                    }
                }
                val notice = when {
                    outcome == null -> "No due queued task was available."
                    outcome.status == com.mobiagent.ai.tasks.TaskEntity.STATUS_COMPLETED -> "Queued task #${outcome.taskId} completed."
                    outcome.status == com.mobiagent.ai.tasks.TaskEntity.STATUS_QUEUED -> "Task #${outcome.taskId} failed attempt ${outcome.attempts} and was re-queued with backoff."
                    outcome.status == com.mobiagent.ai.tasks.TaskEntity.STATUS_CANCELLED -> "Task #${outcome.taskId} was canceled."
                    else -> "Task #${outcome.taskId} ended with status ${outcome.status}${outcome.error?.let { ": $it" }.orEmpty()}"
                }
                _uiState.update { it.copy(queueNotice = notice) }
            } finally {
                if (taskGeneration == generation) {
                    activeTaskJob = null
                    _uiState.update {
                        it.copy(
                            thinking = false,
                            statusLine = statusLineForState(it.assistantState)
                        )
                    }
                }
            }
        }
        activeTaskJob = job
        job.start()
    }

    fun cancelQueuedTask(id: Long) {
        launchSafely {
            val ok = container.taskQueueManager.cancel(id)
            _uiState.update { it.copy(queueNotice = if (ok) "Canceled queued task #$id." else "Task #$id could not be canceled.") }
        }
    }

    fun clearQueue() {
        launchSafely {
            container.taskQueueManager.clearAll()
            _uiState.update { it.copy(queueNotice = "Cleared persistent queue history.") }
        }
    }

    // --- Wake word provisioning ---

    private fun refreshWakeStatus() {
        val installed = runCatching { WakeWordModelProvisioner.isInstalled(getApplication()) }.getOrDefault(false)
        _uiState.update { it.copy(wakeModelInstalled = installed) }
    }

    fun provisionWakeModel() {
        if (_uiState.value.wakeModelBusy) return
        _uiState.update {
            it.copy(
                wakeModelBusy = true,
                wakeModelProgress = "Starting download…",
                wakeModelMessage = null
            )
        }
        launchSafely(
            onError = { error ->
                _uiState.update {
                    it.copy(
                        wakeModelBusy = false,
                        wakeModelProgress = "",
                        wakeModelMessage = "Provisioning failed: ${readableFailure(error)}"
                    )
                }
            }
        ) {
            val downloader = WakeWordModelDownloader(getApplication())
            val fromBundle = downloader.bundledAssetAvailable()
            if (fromBundle) {
                _uiState.update { it.copy(wakeModelProgress = "Extracting & verifying bundled offline model…") }
            }
            val bundledResult = if (fromBundle) downloader.installBundledFromAssets() else null
            val result = if (bundledResult is WakeWordModelProvisioner.ProvisionResult.Success) {
                bundledResult
            } else {
                downloader.provision { downloaded, total ->
                    val pct = if (total > 0) (downloaded * 100 / total).coerceIn(0, 100) else 0
                    _uiState.update {
                        it.copy(wakeModelProgress = "$pct% (${downloaded / 1024} / ${total / 1024} KB)")
                    }
                }
            }
            _uiState.update {
                when (result) {
                    is WakeWordModelProvisioner.ProvisionResult.Success -> it.copy(
                        wakeModelBusy = false,
                        wakeModelInstalled = true,
                        wakeModelProgress = "",
                        wakeModelMessage = if (bundledResult is WakeWordModelProvisioner.ProvisionResult.Success) {
                            "Verified bundled offline model installed. Restart Assistant ON to use Vosk wake word."
                        } else {
                            "Model verified and installed. Restart Assistant ON to use offline Vosk wake word."
                        }
                    )
                    is WakeWordModelProvisioner.ProvisionResult.Failure -> it.copy(
                        wakeModelBusy = false,
                        wakeModelInstalled = WakeWordModelProvisioner.isInstalled(getApplication()),
                        wakeModelProgress = "",
                        wakeModelMessage = result.message
                    )
                }
            }
        }
    }

    fun removeWakeModel() {
        launchSafely(
            onError = { _uiState.update { it.copy(wakeModelMessage = "Could not remove wake-word model.") } }
        ) {
            val ok = withContext(Dispatchers.IO) {
                val dir = WakeWordModelProvisioner.modelDir(getApplication())
                runCatching { if (dir.exists()) dir.deleteRecursively() else true }.getOrDefault(false)
            }
            val installed = WakeWordModelProvisioner.isInstalled(getApplication())
            _uiState.update {
                it.copy(
                    wakeModelInstalled = installed,
                    wakeModelMessage = if (ok && !installed) "Optional wake-word model removed." else "Could not remove model files."
                )
            }
        }
    }

    // --- Accessibility & Permissions ---

    fun refreshPermissionStatuses() {
        val ctx = getApplication<Application>()
        val mic = androidx.core.content.ContextCompat.checkSelfPermission(
            ctx,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val notif = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                ctx,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else true
        val enabled = runCatching { container.accessibilityController.checkServiceEnabled() }.getOrDefault(false)
        val inSettings = container.accessibilityController.isEnabledInSettings.value
        val connected = container.accessibilityController.isConnected.value
        val contacts = androidx.core.content.ContextCompat.checkSelfPermission(
            ctx,
            android.Manifest.permission.READ_CONTACTS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val stt = container.voice.sttAvailable
        val wakeInstalled = runCatching { WakeWordModelProvisioner.isInstalled(ctx) }.getOrDefault(false)
        _uiState.update {
            it.copy(
                micGranted = mic,
                notificationsGranted = notif,
                contactsGranted = contacts,
                accessibilityEnabled = enabled,
                accessibilityEnabledInSettings = inSettings,
                accessibilityConnected = connected,
                sttAvailable = stt,
                wakeModelInstalled = wakeInstalled
            )
        }
    }

    fun refreshAccessibilityStatus() {
        refreshPermissionStatuses()
    }

    private fun statusLineForState(state: com.mobiagent.ai.assistant.AssistantState): String = when (state) {
        com.mobiagent.ai.assistant.AssistantState.OFF -> "OFF — assistant inactive"
        com.mobiagent.ai.assistant.AssistantState.STARTING -> "STARTING — activating assistant"
        com.mobiagent.ai.assistant.AssistantState.INITIALIZING -> "INITIALIZING WAKE WORD…"
        com.mobiagent.ai.assistant.AssistantState.LISTENING_FOR_WAKE_WORD -> "LISTENING FOR \"HEY MOBI\""
        com.mobiagent.ai.assistant.AssistantState.WAKE_WORD_DETECTED -> "WAKE WORD DETECTED"
        com.mobiagent.ai.assistant.AssistantState.CAPTURING_USER_SPEECH -> "CAPTURING YOUR SPEECH"
        com.mobiagent.ai.assistant.AssistantState.TRANSCRIBING -> "TRANSCRIBING…"
        com.mobiagent.ai.assistant.AssistantState.PROCESSING_AI_REQUEST -> "PROCESSING AI REQUEST…"
        com.mobiagent.ai.assistant.AssistantState.SPEAKING_RESPONSE -> "SPEAKING RESPONSE…"
        com.mobiagent.ai.assistant.AssistantState.RETURNING_TO_LISTENING -> "RETURNING TO WAKE LISTENING…"
        com.mobiagent.ai.assistant.AssistantState.PERMISSION_REQUIRED -> "PERMISSION REQUIRED — allow microphone, then tap Turn ON"
        com.mobiagent.ai.assistant.AssistantState.ERROR -> "ERROR — see message below"
        com.mobiagent.ai.assistant.AssistantState.STOPPING -> "STOPPING…"
    }

    fun openAccessibilitySettings() {
        container.accessibilityController.openAccessibilitySettings()
    }

    // --- Performance / storage ---

    fun refreshPerformance() {
        if (_uiState.value.performanceBusy) return
        _uiState.update { it.copy(performanceBusy = true) }
        launchSafely(
            onError = { error ->
                _uiState.update {
                    it.copy(performanceBusy = false, performanceReport = "Measurement failed (${error.javaClass.simpleName}).")
                }
            }
        ) {
            val report = withContext(Dispatchers.IO) { container.performanceMonitor.report() }
            _uiState.update { it.copy(performanceBusy = false, performanceReport = report) }
        }
    }

    fun clearAppCache() {
        if (_uiState.value.performanceBusy) return
        _uiState.update { it.copy(performanceBusy = true) }
        launchSafely(
            onError = { error ->
                _uiState.update {
                    it.copy(performanceBusy = false, lastCacheFreed = "Cache clear failed (${error.javaClass.simpleName}).")
                }
            }
        ) {
            val (freed, report) = withContext(Dispatchers.IO) {
                val bytes = container.performanceMonitor.clearCache()
                bytes to container.performanceMonitor.report()
            }
            val formatted = com.mobiagent.ai.performance.PerformanceFormat.formatBytes(freed)
            _uiState.update {
                it.copy(
                    performanceBusy = false,
                    performanceReport = report,
                    lastCacheFreed = "Freed $formatted from app cache. Databases, memory, projects and wake model were not touched."
                )
            }
        }
    }

    // --- History / clear ---

    fun selectTask(taskId: Long?) {
        selectedTaskId.value = taskId
    }

    fun deleteTask(taskId: Long) {
        launchSafely(
            onError = {
                _uiState.update { it.copy(dataNotice = "Could not delete the task. Please try again.") }
            }
        ) {
            container.db.withTransaction {
                deleteTaskCascade(
                    taskDao = container.db.taskDao(),
                    stepDao = container.db.taskStepDao(),
                    approvalDao = container.db.approvalDao(),
                    taskId = taskId
                )
            }
            if (selectedTaskId.value == taskId) selectedTaskId.value = null
            _uiState.update { it.copy(dataNotice = null) }
        }
    }

    fun clearConversation() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun clearHistory() {
        launchSafely(
            onError = {
                _uiState.update { it.copy(dataNotice = "Could not clear task history. Please try again.") }
            }
        ) {
            container.db.withTransaction {
                container.db.approvalDao().deleteAll()
                container.db.taskStepDao().deleteAll()
                container.db.taskDao().deleteAll()
            }
            selectedTaskId.value = null
            _uiState.update { it.copy(dataNotice = null) }
        }
    }

    fun clearAllData() {
        taskGeneration++
        activeTaskJob?.cancel()
        activeTaskJob = null
        container.approvals.cancelPending()
        container.voice.cancelListening()
        container.voice.stopSpeaking()
        stopScreenShare()
        runCatching {
            getApplication<Application>().stopService(
                android.content.Intent(getApplication(), com.mobiagent.ai.service.AssistantForegroundService::class.java)
            )
        }
        container.conversationManager.stop()
        container.stateStore.set(com.mobiagent.ai.assistant.AssistantState.OFF)
        com.mobiagent.ai.voice.VoiceDiagnostics.clear()
        launchSafely(
            onError = {
                _uiState.update {
                    it.copy(
                        dataNotice = "Could not clear all local data. Please try again.",
                        statusLine = "Could not clear all local data. Please try again."
                    )
                }
            }
        ) {
            withContext(Dispatchers.IO) {
                container.db.clearAllTables()
                container.memoryRepository.deleteAll()
                container.researchRepository.clearAll()
                container.projectBuilder.clearAll()
                container.taskQueueManager.clearAll()
                runCatching {
                    WakeWordModelProvisioner.modelDir(getApplication()).deleteRecursively()
                }
                runCatching {
                    getApplication<Application>().getSharedPreferences("mobiagent_send_guard", android.content.Context.MODE_PRIVATE)
                        .edit().clear().commit()
                }
            }
            container.secretStore.deleteAll()
            container.prefsStore.clear()
            selectedTaskId.value = null
            _memories.value = emptyList()
            _projectFiles.value = emptyList()
            _researchHistory.value = emptyList()
            _uiState.update {
                it.copy(
                    assistantOn = false,
                    messages = emptyList(),
                    draftCommand = "",
                    hasApiKey = false,
                    connectionResult = null,
                    dataNotice = null,
                    thinking = false,
                    isListening = false,
                    isSpeaking = false,
                    voiceNotice = null,
                    pendingApproval = null,
                    darkTheme = true,
                    ttsEnabled = true,
                    responseLanguageTag = "en-US",
                    voiceIdentity = "neutral",
                    modelId = "gemini-3.5-flash-lite",
                    memoryEnabled = true,
                    memoryLocalOnly = true,
                    cloudSyncOptIn = false,
                    appAllowlist = emptySet(),
                    wakeEngineMode = "auto",
                    wakeModelInstalled = false,
                    wakeModelMessage = null,
                    screenAnalysisSummary = null,
                    screenNotice = null,
                    projectMessage = null,
                    researchSummary = null,
                    orchestratorReport = null,
                    queueNotice = null,
                    memoryNotice = null,
                    performanceReport = "Tap Refresh to measure current memory, storage and battery.",
                    lastCacheFreed = null,
                    statusLine = "OFF — all local app data cleared"
                )
            }
            refreshProviderStatuses()
        }
    }

    override fun onCleared() {
        taskGeneration++
        activeTaskJob?.cancel()
        activeTaskJob = null
        container.approvals.cancelPending()
        container.voice.stopListening()
        container.voice.stopSpeaking()
        super.onCleared()
    }

    companion object {
        const val KEY_NAME = "gemini_key"
    }
}
