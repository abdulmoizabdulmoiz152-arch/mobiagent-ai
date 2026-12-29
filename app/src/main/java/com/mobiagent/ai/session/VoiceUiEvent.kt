package com.mobiagent.ai.session

/** Events emitted by the hands-free voice session for the Chat UI to display. */
sealed interface VoiceUiEvent {
    data class UserSaid(val text: String) : VoiceUiEvent
    data class AssistantSaid(val text: String) : VoiceUiEvent
    data class Notice(val text: String) : VoiceUiEvent
}
