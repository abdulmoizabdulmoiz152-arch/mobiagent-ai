package com.mobiagent.ai.assistant

enum class AssistantState {
    OFF,
    STARTING,
    ACTIVE,
    LISTENING_WAKE,
    LISTENING_USER,
    THINKING,
    SPEAKING,
    RECONNECTING,
    PAUSED_BY_SYSTEM,
    PERMISSION_REQUIRED,
    ERROR,
    STOPPING
}