package com.mobiagent.ai.wake

interface LocalWakeWordEngine {
    val isRunning: Boolean
    fun start(onWake: (String) -> Unit, onError: (String) -> Unit = {})
    fun stop()
}
