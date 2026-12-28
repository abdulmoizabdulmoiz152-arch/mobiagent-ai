package com.mobiagent.ai.screen

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ScreenShareManager(
    private val context: Context,
    private val controller: ScreenCaptureController
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var timerJob: Job? = null

    @Volatile
    var isActive: Boolean = false
        private set

    fun startSession(
        resultCode: Int,
        data: Intent,
        durationSec: Int,
        onFrame: (ByteArray) -> Unit,
        onTick: (Int) -> Unit,
        onWarning: () -> Unit,
        onComplete: () -> Unit
    ) {
        if (isActive) return
        context.startForegroundService(Intent(context, com.mobiagent.ai.service.ScreenCaptureForegroundService::class.java))
        controller.start(resultCode, data, onFrame)
        isActive = true
        timerJob = scope.launch {
            var remaining = durationSec
            while (remaining > 0 && isActive) {
                onTick(remaining)
                if (remaining == 15) onWarning()
                delay(1000)
                remaining--
            }
            if (isActive) {
                stop()
                onComplete()
            }
        }
    }

    fun stop() {
        isActive = false
        timerJob?.cancel()
        timerJob = null
        controller.stop()
        context.stopService(Intent(context, com.mobiagent.ai.service.ScreenCaptureForegroundService::class.java))
    }
}