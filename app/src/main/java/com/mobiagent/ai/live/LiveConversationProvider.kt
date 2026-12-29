package com.mobiagent.ai.live

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

data class LiveConfig(
    val apiKey: String,
    val modelId: String = "gemini-2.0-flash-live-001",
    val responseModalities: List<String> = listOf("AUDIO"),
    val languageCode: String? = "en-US",
    val voiceName: String = "Kore",
    val systemInstruction: String? = null,
    val sessionHandle: String? = null,
    val enableInputTranscription: Boolean = true,
    val enableOutputTranscription: Boolean = true,
    val contextCompression: Boolean = true
)

sealed class LiveEvent {
    data class Opened(val handle: String?) : LiveEvent()
    data class Audio(val pcm24k: ByteArray) : LiveEvent()
    data class Text(val text: String, val fromModel: Boolean) : LiveEvent()
    data class Transcription(val text: String, val input: Boolean) : LiveEvent()
    data class ToolCall(val name: String, val id: String, val argsJson: String) : LiveEvent()
    data class ResumptionHandle(val handle: String) : LiveEvent()
    data class GoAway(val timeLeftMs: Long) : LiveEvent()
    object TurnComplete : LiveEvent()
    data class Closed(val code: Int, val reason: String) : LiveEvent()
    data class Error(val message: String) : LiveEvent()
}

interface LiveConversationProvider {
    val events: SharedFlow<LiveEvent>
    suspend fun connect(config: LiveConfig)
    fun sendAudioPcm16k(pcm: ByteArray)
    fun sendVideoJpeg(jpeg: ByteArray)
    fun sendText(text: String)
    fun sendAudioStreamEnd()
    fun close()
}