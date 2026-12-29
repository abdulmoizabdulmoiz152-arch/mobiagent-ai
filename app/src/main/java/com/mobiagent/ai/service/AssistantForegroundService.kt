package com.mobiagent.ai.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mobiagent.ai.MobiAgentApplication
import com.mobiagent.ai.MainActivity
import com.mobiagent.ai.assistant.AssistantState
import com.mobiagent.ai.wake.LocalWakeWordEngine
import com.mobiagent.ai.wake.SpeechRecognizerWakeWordEngine
import com.mobiagent.ai.wake.VoskWakeWordEngine
import com.mobiagent.ai.wake.WakeWordModelProvisioner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AssistantForegroundService : Service() {
    private lateinit var container: com.mobiagent.ai.AppContainer
    private var wakeEngine: LocalWakeWordEngine? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationJob: Job? = null
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        try {
            container = (application as MobiAgentApplication).container
            createChannel()
        } catch (e: Throwable) {
            android.util.Log.e("AssistantFGS", "onCreate failed: ${e.javaClass.simpleName}: ${e.message}", e)
            // Cannot recover; stop self to avoid a stuck service.
            try { stopSelf() } catch (_: Throwable) { }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAssistant()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!::container.isInitialized) {
            stopSelf()
            return START_NOT_STICKY
        }
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        container.stateStore.set(AssistantState.STARTING)
        // Always call startForeground immediately after startForegroundService() to satisfy
        // Android 12+ FGS-start rules. If the microphone permission is missing we must NOT
        // claim the microphone FGS type; we still post a plain foreground notification, then
        // stop cleanly. Returning without startForeground here crashes the app on Android 12
        // with ForegroundServiceDidNotStartInTimeException.
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && micGranted) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(if (micGranted) "Starting…" else "Microphone permission required"),
                type
            )
            foregroundStarted = true
        } catch (e: Throwable) {
            android.util.Log.e("AssistantFGS", "startForeground failed: ${e.javaClass.simpleName}: ${e.message}", e)
            container.stateStore.set(AssistantState.ERROR)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!micGranted) {
            container.stateStore.set(AssistantState.PERMISSION_REQUIRED)
            container.notifyVoice("Microphone permission is required. Allow it and tap Turn ON again.")
            stopSelf()
            return START_NOT_STICKY
        }
        notificationJob?.cancel()
        notificationJob = serviceScope.launch {
            container.stateStore.state.collect { state ->
                if (foregroundStarted) {
                    val text = notificationTextFor(state)
                    val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    runCatching { manager.notify(NOTIFICATION_ID, buildNotification(text)) }
                }
            }
        }
        container.stateStore.set(AssistantState.INITIALIZING)
        container.conversationManager.onReturnToWake = {
            if (container.stateStore.get() != AssistantState.OFF &&
                !container.conversationManager.isBusy
            ) {
                startWakeEngine()
            }
        }
        startWakeEngine()
        container.conversationManager.start()
        return START_STICKY
    }

    override fun onDestroy() {
        if (::container.isInitialized) {
            runCatching { stopAssistant() }
        }
        if (foregroundStarted) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startWakeEngine() {
        if (wakeEngine?.isRunning == true) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            container.stateStore.set(AssistantState.PERMISSION_REQUIRED)
            container.notifyVoice("Microphone permission is required for hands-free listening.")
            return
        }
        // Do not start wake listening mid-turn.
        if (container.conversationManager.isBusy) return
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val onWake: (String) -> Unit = { phrase ->
            mainHandler.post {
                // Release the wake-word microphone before conversation capture starts (single mic owner).
                stopWakeEngine()
                container.stateStore.set(AssistantState.WAKE_WORD_DETECTED)
                container.conversationManager.onWake(phrase)
            }
        }
        val onError: (String) -> Unit = { message ->
            mainHandler.post {
                if (container.conversationManager.isActive()) {
                    stopWakeEngine()
                    container.stateStore.set(AssistantState.ERROR)
                    container.notifyVoice(message)
                }
            }
        }
        val useVosk = runCatching { WakeWordModelProvisioner.isInstalled(this) }.getOrDefault(false)
        val engine: LocalWakeWordEngine = if (useVosk) {
            VoskWakeWordEngine(this, "hey mobi")
        } else {
            SpeechRecognizerWakeWordEngine(this, "hey mobi")
        }
        val started = runCatching {
            engine.start(onWake, onError)
            wakeEngine = engine
        }.isSuccess
        if (started) {
            android.util.Log.i("MobiVoice", "wake engine started: ${if (useVosk) "vosk-local" else "platform-speech-fallback"}")
            if (!container.conversationManager.isBusy &&
                container.stateStore.get() !in setOf(
                    AssistantState.CAPTURING_USER_SPEECH,
                    AssistantState.TRANSCRIBING,
                    AssistantState.PROCESSING_AI_REQUEST,
                    AssistantState.SPEAKING_RESPONSE,
                    AssistantState.WAKE_WORD_DETECTED
                )
            ) {
                container.stateStore.set(AssistantState.LISTENING_FOR_WAKE_WORD)
            }
        } else {
            val detail = if (useVosk) {
                "Wake-word engine could not start with the installed model. Re-download it in Settings."
            } else {
                "Wake-word engine could not start; install the wake-word model in Settings."
            }
            android.util.Log.e("MobiVoice", "wake engine failed to start (vosk=$useVosk)")
            stopWakeEngine()
            container.stateStore.set(AssistantState.ERROR)
            container.notifyVoice(detail)
        }
    }

    private fun stopWakeEngine() {
        runCatching { wakeEngine?.stop() }
        wakeEngine = null
    }

    private fun stopAssistant() {
        container.conversationManager.onReturnToWake = null
        stopWakeEngine()
        container.conversationManager.stop()
        container.stateStore.set(AssistantState.OFF)
    }

    private fun notificationTextFor(state: AssistantState): String = when (state) {
        AssistantState.LISTENING_FOR_WAKE_WORD -> "Listening for \"Hey Mobi\""
        AssistantState.WAKE_WORD_DETECTED -> "Wake word detected…"
        AssistantState.CAPTURING_USER_SPEECH -> "Listening to you"
        AssistantState.TRANSCRIBING -> "Transcribing…"
        AssistantState.PROCESSING_AI_REQUEST -> "Thinking…"
        AssistantState.SPEAKING_RESPONSE -> "Speaking…"
        AssistantState.INITIALIZING -> "Initializing…"
        AssistantState.RETURNING_TO_LISTENING -> "Returning to wake listening…"
        AssistantState.ERROR -> "Assistant error — open MobiAgent"
        AssistantState.PERMISSION_REQUIRED -> "Permission required"
        AssistantState.STARTING -> "Starting…"
        AssistantState.STOPPING -> "Stopping…"
        else -> "Assistant active"
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MobiAgent Assistant",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Keeps the MobiAgent voice assistant available." }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopIntent = Intent(this, AssistantForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("MobiAgent Assistant")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "mobiagent_assistant"
        const val NOTIFICATION_ID = 42
        const val ACTION_STOP = "com.mobiagent.ai.action.STOP_ASSISTANT"
    }
}
