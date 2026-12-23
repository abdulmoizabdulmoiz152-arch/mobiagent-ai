package com.mobiagent.ai.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobiagent.ai.data.AppDatabase
import com.mobiagent.ai.data.TaskEntity
import com.mobiagent.ai.providers.GeminiProvider
import com.mobiagent.ai.security.SecretStore
import com.mobiagent.ai.tools.ToolRegistry
import com.mobiagent.ai.tools.OpenUrlTool
import com.mobiagent.ai.tools.CreateLocalNoteTool
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context = app.applicationContext
    private val secretStore = SecretStore(ctx)
    private val provider = GeminiProvider()
    val toolRegistry = ToolRegistry().apply {
        register(OpenUrlTool(ctx))
        register(CreateLocalNoteTool(ctx))
    }

    private val _status = MutableStateFlow("OFF — assistant inactive")
    val status: StateFlow<String> = _status

    private val _assistantOn = MutableStateFlow(false)
    val assistantOn: StateFlow<Boolean> = _assistantOn

    private val _apiKeySet = MutableStateFlow(secretStore.load("gemini_key") != null)
    val apiKeySet: StateFlow<Boolean> = _apiKeySet

    private val _taskProgress = MutableStateFlow("")
    val taskProgress: StateFlow<String> = _taskProgress

    fun toggleAssistant(on: Boolean) {
        _assistantOn.value = on
        _status.value = if (on) "READY — type or speak a command" else "OFF — assistant inactive"
    }

    fun saveApiKey(key: String) {
        if (key.isNotBlank()) {
            secretStore.save("gemini_key", key)
            _apiKeySet.value = true
            _status.value = "Gemini key saved (encrypted)"
        }
    }

    fun deleteApiKey() {
        secretStore.delete("gemini_key")
        _apiKeySet.value = false
    }

    fun submitCommand(text: String) {
        if (!_assistantOn.value || text.isBlank()) return
        viewModelScope.launch {
            _status.value = "THINKING: $text"
            val key = secretStore.load("gemini_key")
            if (key == null) {
                _status.value = "No Gemini API key configured"
                return@launch
            }
            val reply = provider.generateText(key, text)
            _status.value = "REPLY: $reply"
            // persist task record
            AppDatabase.get(ctx).taskDao().insert(TaskEntity(command = text, status = "completed"))
            _taskProgress.value = "Last task: $text"
        }
    }

    fun testConnection(onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val key = secretStore.load("gemini_key") ?: run { onResult(false); return@launch }
            onResult(provider.validateKey(key))
        }
    }
}