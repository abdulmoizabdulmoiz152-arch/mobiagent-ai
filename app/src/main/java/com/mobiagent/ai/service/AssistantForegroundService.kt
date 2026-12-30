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
import com.mobiagent.ai.wake.WakeWordModelDownloader
import com.mobiagent.ai.wake.WakeWordModelProvisioner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class AssistantForegroundService : Service() {
    private lateinit var container: com.mobiagent.ai.AppContainer
    private val wakeLock = Any()
    @Volatile private var wakeEngine: LocalWakeWordEngine? = null
    private val wakeGeneration = AtomicLong(0L)
    private val voskRepairAttempted = AtomicBoolean(false)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationJob: Job? = null
    private var wakeSetupJob: Job? = null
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
        val alreadyActive = container.conversationManager.isActive()
        if (!alreadyActive) container.stateStore.set(AssistantState.STARTING)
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
        if (alreadyActive) {
            // A duplicate start request while the service is already active must not reset the
            // state machine or create a second wake engine.
            if (wakeEngine?.isRunning != true && !container.conversationManager.isBusy) {
                prepareWakeWordThenStart()
            }
            return START_STICKY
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
        voskRepairAttempted.set(false)
        container.stateStore.set(AssistantState.INITIALIZING)
        container.conversationManager.onReturnToWake = {
            if (container.stateStore.get() != AssistantState.OFF &&
                !container.conversationManager.isBusy
            ) {
                prepareWakeWordThenStart()
            }
        }
        container.conversationManager.start()
        prepareWakeWordThenStart()
        return START_STICKY
    }

    override fun onDestroy() {
        if (::container.isInitialized) {
            // Preserve the truthful PERMISSION_REQUIRED state when the service stopped because
            // microphone permission was missing before any session started.
            val preservePermission = container.stateStore.get() == AssistantState.PERMISSION_REQUIRED &&
                !container.conversationManager.isActive()
            runCatching { stopAssistant() }
            if (preservePermission) container.stateStore.set(AssistantState.PERMISSION_REQUIRED)
        }
        if (foregroundStarted) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Ensures the verified offline Vosk model is installed (bundled in APK assets), then starts wake listening. */
    private fun prepareWakeWordThenStart() {
        if (wakeEngine?.isRunning == true) return
        if (container.stateStore.get() == AssistantState.OFF) return
        wakeSetupJob?.cancel()
        wakeSetupJob = serviceScope.launch {
            if (!runCatching { WakeWordModelProvisioner.isInstalled(this@AssistantForegroundService) }.getOrDefault(false)) {
                container.stateStore.set(AssistantState.INITIALIZING)
                container.notifyVoice("Preparing offline wake-word model…")
                val result = runCatching {
                    withContext(Dispatchers.IO) {
                        WakeWordModelDownloader(applicationContext).installBundledFromAssets()
                    }
                }.getOrNull()
                if (container.stateStore.get() == AssistantState.OFF) return@launch
                if (result is WakeWordModelProvisioner.ProvisionResult.Failure) {
                    android.util.Log.w("MobiVoice", "bundled wake model install failed: ${result.message}")
                    container.notifyVoice("Offline wake model unavailable (${result.message}); trying platform speech.")
                }
            }
            startWakeEngine()
        }
    }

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
        val useVosk = runCatching { WakeWordModelProvisioner.isInstalled(this) }.getOrDefault(false)
        val engine: LocalWakeWordEngine = if (useVosk) {
            VoskWakeWordEngine(this, "hey mobi")
        } else {
            SpeechRecognizerWakeWordEngine(this, "hey mobi")
        }
        val generation = synchronized(wakeLock) {
            if (wakeEngine?.isRunning == true) return
            wakeEngine = engine
            wakeGeneration.incrementAndGet()
        }
        val onWake: (String) -> Unit = { phrase ->
            // Release the wake-word microphone off the main thread, then hand off to capture.
            // This guarantees a single microphone owner before SpeechRecognizer starts.
            Thread {
                val accepted = synchronized(wakeLock) {
                    if (wakeGeneration.get() != generation || wakeEngine !== engine) {
                        false
                    } else {
                        true
                    }
                }
                if (!accepted) return@Thread
                stopWakeEngine()
                val inlineCommand = if (engine.lastWakeWasFinal) {
                    com.mobiagent.ai.wake.WakeWordMatcher.commandAfterWake(phrase, "hey mobi")
                } else {
                    null
                }
                mainHandler.post {
                    if (container.stateStore.get() == AssistantState.OFF) return@post
                    container.stateStore.set(AssistantState.WAKE_WORD_DETECTED)
                    container.conversationManager.onWake(phrase, inlineCommand)
                }
            }.apply {
                name = "mobiagent-wake-handoff"
                isDaemon = true
                start()
            }
        }
        val onError: (String) -> Unit = { message ->
            mainHandler.post {
                val isCurrent = synchronized(wakeLock) {
                    wakeGeneration.get() == generation && wakeEngine === engine
                }
                if (!isCurrent) return@post
                if (!container.conversationManager.isActive()) return@post
                stopWakeEngine()
                // If the local Vosk model failed to load once, try one clean re-extract from bundled assets.
                val looksLikeModelError = useVosk && message.contains("model", ignoreCase = true)
                if (looksLikeModelError && voskRepairAttempted.compareAndSet(false, true)) {
                    android.util.Log.w("MobiVoice", "Vosk load error; attempting one clean re-extract from bundled assets")
                    container.notifyVoice("Repairing offline wake-word model…")
                    wakeSetupJob?.cancel()
                    wakeSetupJob = serviceScope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                WakeWordModelProvisioner.modelDir(applicationContext).deleteRecursively()
                            }
                        }
                        prepareWakeWordThenStart()
                    }
                    return@post
                }
                container.stateStore.set(AssistantState.ERROR)
                container.notifyVoice(message)
            }
        }
        val onReady: () -> Unit = {
            mainHandler.post {
                val isCurrent = synchronized(wakeLock) {
                    wakeGeneration.get() == generation && wakeEngine === engine
                }
                if (isCurrent &&
                    container.conversationManager.isActive() &&
                    !container.conversationManager.isBusy
                ) {
                    val current = container.stateStore.get()
                    if (current == AssistantState.STARTING ||
                        current == AssistantState.INITIALIZING ||
                        current == AssistantState.RETURNING_TO_LISTENING ||
                        current == AssistantState.ERROR
                    ) {
                        container.stateStore.set(AssistantState.LISTENING_FOR_WAKE_WORD)
                    }
                    android.util.Log.i(
                        "MobiVoice",
                        "wake microphone ready (${if (useVosk) "vosk-local" else "platform-speech-fallback"}) gen=$generation"
                    )
                }
            }
        }
        val started = runCatching { engine.start(onWake, onError, onReady) }.isSuccess
        if (started) {
            android.util.Log.i("MobiVoice", "wake engine start requested: ${if (useVosk) "vosk-local" else "platform-speech-fallback"} gen=$generation")
        } else {
            val detail = if (useVosk) {
                "Wake-word engine could not start with the installed model. Re-download it in Settings."
            } else {
                "Wake-word engine could not start; install the wake-word model in Settings."
            }
            android.util.Log.e("MobiVoice", "wake engine failed to start (vosk=$useVosk) gen=$generation")
            stopWakeEngine()
            container.stateStore.set(AssistantState.ERROR)
            container.notifyVoice(detail)
        }
    }

    private fun stopWakeEngine() {
        val engineToStop = synchronized(wakeLock) {
            wakeGeneration.incrementAndGet()
            val current = wakeEngine
            wakeEngine = null
            current
        }
        runCatching { engineToStop?.stop() }
    }

    private fun stopAssistant() {
        wakeSetupJob?.cancel()
        wakeSetupJob = null
        container.conversationManager.onReturnToWake = null
        stopWakeEngine()
        container.conversationManager.stop()
        container.approvals.cancelPending()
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
