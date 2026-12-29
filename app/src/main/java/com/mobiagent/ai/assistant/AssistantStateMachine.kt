package com.mobiagent.ai.assistant

/** Pure transition table for the hands-free voice session state machine. */
object AssistantStateMachine {
    private val allowed: Map<AssistantState, Set<AssistantState>> = mapOf(
        AssistantState.OFF to setOf(
            AssistantState.STARTING, AssistantState.PERMISSION_REQUIRED, AssistantState.ERROR
        ),
        AssistantState.STARTING to setOf(
            AssistantState.INITIALIZING, AssistantState.LISTENING_FOR_WAKE_WORD,
            AssistantState.PERMISSION_REQUIRED, AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.INITIALIZING to setOf(
            AssistantState.LISTENING_FOR_WAKE_WORD, AssistantState.PERMISSION_REQUIRED,
            AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.LISTENING_FOR_WAKE_WORD to setOf(
            AssistantState.WAKE_WORD_DETECTED, AssistantState.PERMISSION_REQUIRED,
            AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.WAKE_WORD_DETECTED to setOf(
            AssistantState.CAPTURING_USER_SPEECH, AssistantState.PERMISSION_REQUIRED,
            AssistantState.ERROR, AssistantState.RETURNING_TO_LISTENING, AssistantState.STOPPING
        ),
        AssistantState.CAPTURING_USER_SPEECH to setOf(
            AssistantState.TRANSCRIBING, AssistantState.RETURNING_TO_LISTENING,
            AssistantState.PERMISSION_REQUIRED, AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.TRANSCRIBING to setOf(
            AssistantState.PROCESSING_AI_REQUEST, AssistantState.RETURNING_TO_LISTENING,
            AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.PROCESSING_AI_REQUEST to setOf(
            AssistantState.SPEAKING_RESPONSE, AssistantState.RETURNING_TO_LISTENING,
            AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.SPEAKING_RESPONSE to setOf(
            AssistantState.RETURNING_TO_LISTENING, AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.RETURNING_TO_LISTENING to setOf(
            AssistantState.LISTENING_FOR_WAKE_WORD, AssistantState.PERMISSION_REQUIRED,
            AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.ERROR to setOf(
            AssistantState.STARTING, AssistantState.INITIALIZING,
            AssistantState.LISTENING_FOR_WAKE_WORD, AssistantState.PERMISSION_REQUIRED,
            AssistantState.STOPPING
        ),
        AssistantState.PERMISSION_REQUIRED to setOf(
            AssistantState.STARTING, AssistantState.INITIALIZING,
            AssistantState.LISTENING_FOR_WAKE_WORD, AssistantState.ERROR, AssistantState.STOPPING
        ),
        AssistantState.STOPPING to setOf(AssistantState.OFF, AssistantState.ERROR)
    )

    fun canTransition(from: AssistantState, to: AssistantState): Boolean =
        from == to || to in allowed[from].orEmpty()

    fun requireValid(from: AssistantState, to: AssistantState): Boolean = canTransition(from, to)
}
