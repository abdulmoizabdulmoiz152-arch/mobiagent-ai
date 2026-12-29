package com.mobiagent.ai.screen

import android.content.Context
import android.content.Intent
import com.mobiagent.ai.service.ScreenCaptureForegroundService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Owns one screen-share session: Android consent result -> foreground service (started first so
 * Android 14 mediaProjection FGS rules are satisfied) -> capture -> visible countdown in UI and
 * notification -> 15 second warning -> automatic stop/cleanup. A session can be extended only to
 * another allowed duration (2/5/10 minutes) while active.
 */
class ScreenShareManager(
    private val context: Context,
    private val controller: ScreenCaptureController,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
) {
    private data class PendingStart(
        val resultCode: Int,
        val data: Intent,
        val durationSec: Int,
        val onFrame: (ByteArray) -> Unit,
        val onTick: (Int) -> Unit,
        val onWarning: () -> Unit,
        val onComplete: () -> Unit,
        val onError: (String) -> Unit
    )

    private var timerJob: Job? = null
    private var sessionId = 0L
    private var currentDurationSec = ScreenSharePolicy.DEFAULT_DURATION_SEC
    private var warningDelivered = false
    @Volatile private var pendingStart: PendingStart? = null

    @Volatile
    var isActive: Boolean = false
        private set

    @Volatile
    var secondsRemaining: Int = 0
        private set

    val currentSessionDurationSec: Int
        get() = currentDurationSec

    /**
     * Begins the session handshake. Capture actually starts in [onServiceReady] after the
     * mediaProjection foreground service has called startForeground() (Android 14 requirement).
     * Returns false only if a session is already active/pending or the service could not launch.
     */
    fun startSession(
        resultCode: Int,
        data: Intent,
        durationSec: Int,
        onFrame: (ByteArray) -> Unit,
        onTick: (Int) -> Unit,
        onWarning: () -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit = {}
    ): Boolean {
        if (isActive || pendingStart != null) return false
        val duration = ScreenSharePolicy.normalizeDurationSeconds(durationSec)
        pendingStart = PendingStart(
            resultCode = resultCode,
            data = data,
            durationSec = duration,
            onFrame = onFrame,
            onTick = onTick,
            onWarning = onWarning,
            onComplete = onComplete,
            onError = onError
        )
        return try {
            context.startForegroundService(Intent(context, ScreenCaptureForegroundService::class.java))
            true
        } catch (e: Exception) {
            pendingStart = null
            onError("Could not start screen-capture foreground service (${e.javaClass.simpleName}).")
            false
        }
    }

    /** Invoked by ScreenCaptureForegroundService after startForeground() succeeded. */
    fun onServiceReady() {
        val pending = pendingStart ?: run {
            // Service was created without a pending session; stop it to avoid an idle notification.
            runCatching { context.stopService(Intent(context, ScreenCaptureForegroundService::class.java)) }
            return
        }
        pendingStart = null
        if (isActive) {
            pending.onError("A screen-share session is already active.")
            return
        }
        val started = runCatching {
            controller.start(pending.resultCode, pending.data, pending.onFrame)
        }.isSuccess && controller.active.value
        if (!started) {
            runCatching { controller.stop() }
            runCatching { context.stopService(Intent(context, ScreenCaptureForegroundService::class.java)) }
            pending.onError("Android did not grant a usable screen capture stream. Nothing is being captured.")
            pending.onComplete()
            return
        }
        isActive = true
        currentDurationSec = pending.durationSec
        secondsRemaining = pending.durationSec
        warningDelivered = false
        activeOnComplete = pending.onComplete
        val mySession = ++sessionId
        timerJob?.cancel()
        timerJob = scope.launch {
            var remaining = pending.durationSec
            while (remaining > 0) {
                if (!isActive || sessionId != mySession) return@launch
                secondsRemaining = remaining
                pending.onTick(remaining)
                ScreenCaptureForegroundService.updateNotificationText(
                    context,
                    "Screen capture active · ${ScreenSharePolicy.formatRemaining(remaining)} remaining"
                )
                if (remaining <= ScreenSharePolicy.WARNING_AT_SEC && !warningDelivered) {
                    warningDelivered = true
                    pending.onWarning()
                }
                delay(1_000)
                remaining--
            }
            if (isActive && sessionId == mySession) {
                stop()
                pending.onComplete()
            }
        }
    }

    /** Called if the foreground service is destroyed externally. Releases capture without recursion. */
    fun onServiceDestroyed() {
        pendingStart?.let { pending ->
            pendingStart = null
            pending.onError("Screen-capture service stopped before capture started.")
            pending.onComplete()
        }
        if (isActive) {
            releaseCapture()
            val completion = activeOnComplete
            activeOnComplete = null
            completion?.invoke()
        }
    }

    @Volatile private var activeOnComplete: (() -> Unit)? = null

    /**
     * Extend an active session to a new allowed total duration (2/5/10 minutes). Extension is only
     * valid while active and the new total is longer than the current total; otherwise returns
     * false and leaves the current timer untouched.
     */
    fun extendSession(
        newTotalSec: Int,
        onTick: (Int) -> Unit,
        onWarning: () -> Unit,
        onComplete: () -> Unit
    ): Boolean {
        if (!isActive) return false
        val remaining = ScreenSharePolicy.extendedRemainingSec(currentDurationSec, secondsRemaining, newTotalSec)
            ?: return false
        val mySession = ++sessionId
        currentDurationSec = newTotalSec
        warningDelivered = false
        activeOnComplete = onComplete
        timerJob?.cancel()
        timerJob = scope.launch {
            var left = remaining
            while (left > 0) {
                if (!isActive || sessionId != mySession) return@launch
                secondsRemaining = left
                onTick(left)
                ScreenCaptureForegroundService.updateNotificationText(
                    context,
                    "Screen capture active · ${ScreenSharePolicy.formatRemaining(left)} remaining"
                )
                if (left <= ScreenSharePolicy.WARNING_AT_SEC && !warningDelivered) {
                    warningDelivered = true
                    onWarning()
                }
                delay(1_000)
                left--
            }
            if (isActive && sessionId == mySession) {
                stop()
                onComplete()
            }
        }
        return true
    }

    fun stop() {
        if (!isActive && timerJob == null && pendingStart == null) return
        releaseCapture()
        activeOnComplete = null
        runCatching {
            context.stopService(Intent(context, ScreenCaptureForegroundService::class.java))
        }
    }

    private fun releaseCapture() {
        isActive = false
        pendingStart = null
        sessionId++
        secondsRemaining = 0
        warningDelivered = false
        timerJob?.cancel()
        timerJob = null
        runCatching { controller.stop() }
    }
}
