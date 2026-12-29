package com.mobiagent.ai.wake

interface LocalWakeWordEngine {
    val isRunning: Boolean
    /** [onReady] fires once the microphone is actually owned and listening can begin. */
    fun start(
        onWake: (String) -> Unit,
        onError: (String) -> Unit = {},
        onReady: () -> Unit = {}
    )
    fun stop()
}
