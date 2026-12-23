package com.mobiagent.ai.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobiagent.ai.AppContainer
import com.mobiagent.ai.MobiAgentApplication
import com.mobiagent.ai.agent.PendingApproval
import com.mobiagent.ai.data.TaskEntity
import com.mobiagent.ai.data.TaskStepEntity
import com.mobiagent.ai.providers.ProviderResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class AgentUiState(
    val assistantOn: Boolean = false,
    val statusLine: String = "OFF — assistant inactive",
    val hasApiKey: Boolean = false,
    val modelId: String = "gemini-3.5-flash-lite",
    val testing: Boolean = false,
    val connectionResult: String? = null,
    val thinking: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val draftCommand: String = "",
    val isListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val voiceNotice: String? = null,
    val responseLanguageTag: String = "en-US",
    val ttsEnabled: Boolean = true,
    val darkTheme: Boolean = true,
    val pendingApproval: PendingApproval? = null,
    val toolIds: List<String> = emptyList(),
    val sttAvailable: Boolean = true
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
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val latestSteps: StateFlow<List<TaskStepEntity>> = tasks
        .map { it.firstOrNull()?.id ?: -1L }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id < 0) flowOf(emptyList()) else container.db.taskStepDao().observeForTask(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val selectedTaskId = MutableStateFlow<Long?>(null)

    val selectedSteps: StateFlow<List<TaskStepEntity>> = selectedTaskId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else container.db.taskStepDao().observeForTask(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var activeTaskJob: Job? = null
    private var nextMessageId = 1L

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
                onError?.invoke(e)
            }
        }
    }

    init {
        launchSafely {
            container.prefsStore.prefs.collect { prefs ->
                _uiState.update {
                    it.copy(
                        darkTheme = prefs.darkTheme,
                        ttsEnabled = prefs.ttsEnabled,
                        responseLanguageTag = prefs.responseLanguageTag,
                        modelId = prefs.modelId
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
                _uiState.update {
                    it.copy(
                        isListening = listening,
                        statusLine = when {
                            listening -> "LISTENING — speak now"
                            !it.assistantOn -> "OFF — assistant inactive"
                            it.thinking -> it.statusLine
                            else -> "READY — type or speak a command"
                        }
                    )
                }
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
        launchSafely {
            container.approvals.pending.collect { pending ->
                _uiState.update { it.copy(pendingApproval = pending) }
            }
        }
    }

    fun toggleAssistant(on: Boolean) {
        if (on) {
            val status = if (_uiState.value.hasApiKey) {
                "READY — type or speak a command"
            } else {
                "SETUP NEEDED — add a Gemini API key in Settings"
            }
            _uiState.update { it.copy(assistantOn = true, statusLine = status) }
        } else {
            activeTaskJob?.cancel()
            container.approvals.cancelPending()
            container.voice.cancelListening()
            container.voice.stopSpeaking()
            _uiState.update {
                it.copy(assistantOn = false, statusLine = "OFF — assistant inactive", isListening = false)
            }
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
                    statusLine = if (it.assistantOn) "READY — type or speak a command" else "Gemini key saved (encrypted)"
                )
            }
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

    fun submitCommand() {
        val text = _uiState.value.draftCommand.trim()
        if (text.isEmpty() || _uiState.value.thinking) return
        if (!_uiState.value.assistantOn) {
            _uiState.update { it.copy(statusLine = "Turn Assistant ON to send a command.") }
            return
        }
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
        _uiState.update {
            it.copy(
                draftCommand = "",
                thinking = true,
                statusLine = "THINKING — planning your request…",
                messages = it.messages + ChatMessage(id = nextMessageId++, fromUser = true, text = text)
            )
        }
        activeTaskJob = viewModelScope.launch {
            try {
                val outcome = runCancellableCatching {
                    container.engine.executeCommand(
                        command = text,
                        provider = container.provider,
                        apiKey = key,
                        modelId = model,
                        localeTag = locale,
                        onReply = { reply ->
                            _uiState.update {
                                it.copy(messages = it.messages + ChatMessage(id = nextMessageId++, fromUser = false, text = reply))
                            }
                            if (_uiState.value.ttsEnabled && _uiState.value.assistantOn) {
                                container.voice.speak(reply, locale)
                            }
                        }
                    )
                }
                outcome.onFailure { error ->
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
                _uiState.update {
                    if (it.assistantOn) {
                        it.copy(thinking = false, statusLine = "READY — type or speak a command")
                    } else {
                        it.copy(thinking = false, statusLine = "OFF — assistant inactive")
                    }
                }
            }
        }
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

    fun stopTask() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        container.approvals.cancelPending()
        container.voice.stopSpeaking()
        container.voice.cancelListening()
        _uiState.update {
            it.copy(
                thinking = false,
                statusLine = if (it.assistantOn) "READY — stopped" else "OFF — assistant inactive"
            )
        }
    }

    fun setTtsEnabled(enabled: Boolean) {
        launchSafely { container.prefsStore.setTtsEnabled(enabled) }
    }

    fun setDarkTheme(enabled: Boolean) {
        launchSafely { container.prefsStore.setDarkTheme(enabled) }
    }

    fun setLanguage(tag: String) {
        launchSafely { container.prefsStore.setLanguageTag(tag) }
    }

    fun setModelId(modelId: String) {
        launchSafely { container.prefsStore.setModelId(modelId) }
    }

    fun selectTask(taskId: Long?) {
        selectedTaskId.value = taskId
    }

    fun deleteTask(taskId: Long) {
        launchSafely {
            container.db.taskStepDao().deleteForTask(taskId)
            container.db.taskDao().deleteById(taskId)
            if (selectedTaskId.value == taskId) selectedTaskId.value = null
        }
    }

    fun clearConversation() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun clearHistory() {
        launchSafely {
            container.db.approvalDao().deleteAll()
            container.db.taskStepDao().deleteAll()
            container.db.taskDao().deleteAll()
            selectedTaskId.value = null
        }
    }

    fun clearAllData() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        container.approvals.cancelPending()
        container.voice.cancelListening()
        container.voice.stopSpeaking()
        launchSafely(
            onError = {
                _uiState.update {
                    it.copy(statusLine = "Could not clear all local data. Please try again.")
                }
            }
        ) {
            withContext(Dispatchers.IO) {
                container.db.clearAllTables()
            }
            container.secretStore.deleteAll()
            container.prefsStore.clear()
            _uiState.update {
                it.copy(
                    messages = emptyList(),
                    hasApiKey = false,
                    connectionResult = null,
                    thinking = false,
                    pendingApproval = null,
                    statusLine = "All local app data cleared. System permissions must be revoked in Android Settings."
                )
            }
            selectedTaskId.value = null
        }
    }

    override fun onCleared() {
        activeTaskJob?.cancel()
        container.voice.shutdown()
        super.onCleared()
    }

    companion object {
        const val KEY_NAME = "gemini_key"
    }
}
