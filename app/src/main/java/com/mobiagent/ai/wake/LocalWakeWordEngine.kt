package com.mobiagent.ai.wake

interface LocalWakeWordEngine {
    val isRunning: Boolean
    /** True when the most recent wake detection came from a finalized utterance rather than a partial result. */
    val lastWakeWasFinal: Boolean get() = false
    /** [onReady] fires once the microphone is actually owned and listening can begin. */
    fun start(
        onWake: (String) -> Unit,
        onError: (String) -> Unit = {},
        onReady: () -> Unit = {}
    )
    fun stop()
}
