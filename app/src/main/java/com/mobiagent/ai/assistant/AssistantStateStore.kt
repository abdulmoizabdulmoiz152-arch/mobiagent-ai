package com.mobiagent.ai.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AssistantStateStore(initial: AssistantState = AssistantState.OFF) {
    private val _state = MutableStateFlow(initial)
    val state: StateFlow<AssistantState> = _state.asStateFlow()

    fun set(state: AssistantState) {
        _state.value = state
    }

    fun get(): AssistantState = _state.value
}