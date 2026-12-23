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

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val container: AppContainer =
        (app.applicationContext as MobiAgentApplication).container

    private val _uiState = MutableStateFlow(
        AgentUiState(
            hasApiKey = container.secretStore.has(KEY_NAME),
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

    init {
        viewModelScope.launch {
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
        viewModelScope.launch {
            container.voice.transcript.collect { text ->
                if (text.isNotBlank()) {
                    _uiState.update { it.copy(draftCommand = text) }
                }
            }
        }
        viewModelScope.launch {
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
        viewModelScope.launch {
            container.voice.speaking.collect { speaking ->
                _uiState.update { it.copy(isSpeaking = speaking) }
            }
        }
        viewModelScope.launch {
            container.voice.voiceNotice.collect { notice ->
                _uiState.update { it.copy(voiceNotice = notice) }
            }
        }
        viewModelScope.launch {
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

    fun saveApiKey(input: String) {
        val key = input.trim()
        if (key.isEmpty()) return
        container.secretStore.save(KEY_NAME, key)
        _uiState.update {
            it.copy(
                hasApiKey = true,
                connectionResult = null,
                statusLine = if (it.assistantOn) "READY — type or speak a command" else "Gemini key saved (encrypted)"
            )
        }
    }

    fun deleteApiKey() {
        container.secretStore.delete(KEY_NAME)
        _uiState.update {
            it.copy(
                hasApiKey = false,
                connectionResult = null,
                statusLine = if (it.assistantOn) "SETUP NEEDED — add a Gemini API key in Settings" else "OFF — assistant inactive"
            )
        }
    }

    fun testConnection() {
        val key = container.secretStore.load(KEY_NAME)?.reveal()
        if (key.isNullOrBlank()) {
            _uiState.update { it.copy(connectionResult = "No API key saved.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(testing = true, connectionResult = "Testing connection…") }
            val result = container.provider.validateKey(key)
            val message = when (result) {
                is ProviderResult.Success -> "Connection OK — Gemini accepted the key."
                is ProviderResult.Failure -> "Failed (${result.error.code}): ${result.error.message}"
            }
            _uiState.update { it.copy(testing = false, connectionResult = message) }
        }
    }

    fun submitCommand() {
        val text = _uiState.value.draftCommand.trim()
        if (text.isEmpty() || _uiState.value.thinking) return
        if (!_uiState.value.assistantOn) {
            _uiState.update { it.copy(statusLine = "Turn Assistant ON to send a command.") }
            return
        }
        val key = container.secretStore.load(KEY_NAME)?.reveal()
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
        viewModelScope.launch { container.prefsStore.setTtsEnabled(enabled) }
    }

    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch { container.prefsStore.setDarkTheme(enabled) }
    }

    fun setLanguage(tag: String) {
        viewModelScope.launch { container.prefsStore.setLanguageTag(tag) }
    }

    fun setModelId(modelId: String) {
        viewModelScope.launch { container.prefsStore.setModelId(modelId) }
    }

    fun selectTask(taskId: Long?) {
        selectedTaskId.value = taskId
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch {
            container.db.taskStepDao().deleteForTask(taskId)
            container.db.taskDao().deleteById(taskId)
            if (selectedTaskId.value == taskId) selectedTaskId.value = null
        }
    }

    fun clearConversation() {
        _uiState.update { it.copy(messages = emptyList()) }
    }

    fun clearHistory() {
        viewModelScope.launch {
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
        viewModelScope.launch {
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
