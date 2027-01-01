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
import com.mobiagent.ai.util.FatalErrors
import com.mobiagent.ai.voice.VoiceDiagnostics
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
import kotlinx.coroutines.flow.first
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
    private val voskFallbackActivated = AtomicBoolean(false)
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
            FatalErrors.rethrowIfFatal(e)
            android.util.Log.e("AssistantFGS", "onCreate failed: ${e.javaClass.simpleName}: ${e.message}", e)
            // Cannot recover; stop self to avoid a stuck service.
            try {
                stopSelf()
            } catch (stopError: Throwable) {
                FatalErrors.rethrowIfFatal(stopError)
            }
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
        VoiceDiagnostics.clearError()
        VoiceDiagnostics.record("Service", "onStartCommand micGranted=$micGranted alreadyActive=${container.conversationManager.isActive()}")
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
            VoiceDiagnostics.record("Service", "foreground started type=$type")
        } catch (e: Throwable) {
            FatalErrors.rethrowIfFatal(e)
            VoiceDiagnostics.record("Service", "startForeground failed: ${e.javaClass.simpleName}: ${e.message}", isError = true)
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
                    FatalErrors.runCatchingNonFatal { manager.notify(NOTIFICATION_ID, buildNotification(text)) }
                }
            }
        }
        voskRepairAttempted.set(false)
        voskFallbackActivated.set(false)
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
            FatalErrors.runCatchingNonFatal { stopAssistant() }
            if (preservePermission) container.stateStore.set(AssistantState.PERMISSION_REQUIRED)
        }
        if (foregroundStarted) {
            FatalErrors.runCatchingNonFatal { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Ensures the verified offline Vosk model is installed (bundled in APK assets), then starts wake listening. */
    private fun prepareWakeWordThenStart(forcePlatformFallback: Boolean = false) {
        if (wakeEngine?.isRunning == true) return
        if (container.stateStore.get() == AssistantState.OFF) return
        wakeSetupJob?.cancel()
        wakeSetupJob = serviceScope.launch {
            val mode = FatalErrors.runCatchingNonFatal { container.prefsStore.prefs.first().wakeEngineMode }.getOrDefault("auto")
            val skipVosk = forcePlatformFallback || mode == "platform" || voskFallbackActivated.get()
            if (!skipVosk) {
                if (!FatalErrors.runCatchingNonFatal { WakeWordModelProvisioner.isInstalled(this@AssistantForegroundService) }.getOrDefault(false)) {
                    container.stateStore.set(AssistantState.INITIALIZING)
                    VoiceDiagnostics.setModelStatus("extracting")
                    VoiceDiagnostics.record("VoskModel", "installing bundled model from APK assets")
                    container.notifyVoice("Preparing offline wake-word model…")
                    val startMs = System.currentTimeMillis()
                    val result = FatalErrors.runCatchingNonFatal {
                        withContext(Dispatchers.IO) {
                            WakeWordModelDownloader(applicationContext).installBundledFromAssets()
                        }
                    }.getOrElse { WakeWordModelProvisioner.ProvisionResult.Failure("Install threw ${it.javaClass.simpleName}") }
                    if (container.stateStore.get() == AssistantState.OFF) return@launch
                    if (result is WakeWordModelProvisioner.ProvisionResult.Failure) {
                        VoiceDiagnostics.setModelStatus("failed")
                        VoiceDiagnostics.record("VoskModel", "bundled install failed: ${result.message}", isError = true)
                        if (mode == "vosk") {
                            container.stateStore.set(AssistantState.ERROR)
                            container.notifyVoice("Offline wake model failed: ${result.message}")
                            return@launch
                        }
                        container.notifyVoice("Offline wake model unavailable (${result.message}); using platform speech.")
                    } else {
                        VoiceDiagnostics.setModelStatus("installed")
                        VoiceDiagnostics.record("VoskModel", "bundled model installed in ${System.currentTimeMillis() - startMs}ms")
                    }
                } else {
                    VoiceDiagnostics.setModelStatus("installed")
                    VoiceDiagnostics.record("VoskModel", "model already installed and validated")
                }
            }
            startWakeEngine(mode = mode, forcePlatformFallback = skipVosk)
        }
    }

    private fun startWakeEngine(mode: String = "auto", forcePlatformFallback: Boolean = false) {
        if (wakeEngine?.isRunning == true) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            container.stateStore.set(AssistantState.PERMISSION_REQUIRED)
            VoiceDiagnostics.record("Permission", "RECORD_AUDIO denied at wake start", isError = true)
            container.notifyVoice("Microphone permission is required for hands-free listening.")
            return
        }
        // Do not start wake listening mid-turn.
        if (container.conversationManager.isBusy) return
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val voskInstalled = !forcePlatformFallback &&
            FatalErrors.runCatchingNonFatal { WakeWordModelProvisioner.isInstalled(this) }.getOrDefault(false)
        val useVosk = voskInstalled && mode != "platform"
        val userLang = FatalErrors.runCatchingNonFatal { kotlinx.coroutines.runBlocking { container.prefsStore.prefs.first().responseLanguageTag } }.getOrDefault("en-US")
        val engine: LocalWakeWordEngine = if (useVosk) {
            VoskWakeWordEngine(this, "hey mobi")
        } else {
            // Platform fallback uses English for the "Hey Mobi" phrase unless user explicitly requested Urdu.
            SpeechRecognizerWakeWordEngine(this, "hey mobi", if (userLang.startsWith("ur")) "ur-PK" else "en-US")
        }
        val engineLabel = if (useVosk) "vosk-local" else "platform-speech-fallback"
        val generation = synchronized(wakeLock) {
            if (wakeEngine?.isRunning == true) return
            wakeEngine = engine
            wakeGeneration.incrementAndGet()
        }
        val onWake: (String) -> Unit = { phrase ->
            val detectedAt = System.currentTimeMillis()
            // Release the wake-word microphone off the main thread, then hand off to capture.
            // This guarantees a single microphone owner before SpeechRecognizer starts.
            Thread {
                val accepted = synchronized(wakeLock) {
                    wakeGeneration.get() == generation && wakeEngine === engine
                }
                if (!accepted) return@Thread
                stopWakeEngine()
                val releaseMs = System.currentTimeMillis() - detectedAt
                val inlineCommand = if (engine.lastWakeWasFinal) {
                    com.mobiagent.ai.wake.WakeWordMatcher.commandAfterWake(phrase, "hey mobi")
                } else {
                    null
                }
                VoiceDiagnostics.record("Wake", "mic released in ${releaseMs}ms; inline=${!inlineCommand.isNullOrBlank()}")
                mainHandler.post {
                    if (container.stateStore.get() == AssistantState.OFF) return@post
                    // onWake() atomically rejects the handoff if a turn became busy in the
                    // meantime and sets WAKE_WORD_DETECTED itself only after acceptance.
                    val accepted = container.conversationManager.onWake(phrase, inlineCommand)
                    if (!accepted) {
                        VoiceDiagnostics.record("Wake", "handoff rejected by session (busy or inactive)")
                    }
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
                VoiceDiagnostics.record("WakeError", "engine=$engineLabel msg=$message", isError = true)
                // If the local Vosk model failed to load once, try one clean re-extract from bundled assets.
                val looksLikeModelError = useVosk && message.contains("model", ignoreCase = true)
                if (looksLikeModelError && voskRepairAttempted.compareAndSet(false, true)) {
                    VoiceDiagnostics.record("VoskModel", "load error; attempting one clean re-extract from bundled assets")
                    container.notifyVoice("Repairing offline wake-word model…")
                    wakeSetupJob?.cancel()
                    wakeSetupJob = serviceScope.launch {
                        FatalErrors.runCatchingNonFatal {
                            withContext(Dispatchers.IO) {
                                WakeWordModelProvisioner.modelDir(applicationContext).deleteRecursively()
                            }
                        }
                        prepareWakeWordThenStart(forcePlatformFallback = false)
                    }
                    return@post
                }
                // In Auto mode, fall back transparently to platform SpeechRecognizer if Vosk still fails to load.
                if (looksLikeModelError && mode == "auto" && voskFallbackActivated.compareAndSet(false, true)) {
                    VoiceDiagnostics.record("Wake", "falling back to platform SpeechRecognizer after Vosk failure")
                    container.notifyVoice("Offline wake model could not load ($message); switching to platform speech recognition.")
                    prepareWakeWordThenStart(forcePlatformFallback = true)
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
                    VoiceDiagnostics.record("Wake", "LISTENING active engine=$engineLabel gen=$generation")
                }
            }
        }
        val started = FatalErrors.runCatchingNonFatal { engine.start(onWake, onError, onReady) }
            .onFailure { err ->
                VoiceDiagnostics.record("WakeError", "start threw ($engineLabel): ${err.javaClass.simpleName}: ${err.message}", isError = true)
            }.isSuccess
        if (started) {
            VoiceDiagnostics.record("Wake", "engine start requested: $engineLabel mode=$mode gen=$generation")
        } else {
            val detail = if (useVosk) {
                "Wake-word engine could not start with the installed model. Re-download it in Settings."
            } else {
                "Wake-word engine could not start; check microphone permission and speech recognition service."
            }
            stopWakeEngine()
            if (useVosk && mode == "auto" && voskFallbackActivated.compareAndSet(false, true)) {
                container.notifyVoice("Offline wake engine failed to start; switching to platform speech recognition.")
                prepareWakeWordThenStart(forcePlatformFallback = true)
                return
            }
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
        FatalErrors.runCatchingNonFatal { engineToStop?.stop() }.onFailure { err ->
            VoiceDiagnostics.record("WakeError", "engine stop failed: ${err.javaClass.simpleName}: ${err.message}", isError = true)
        }
    }

    private fun stopAssistant() {
        wakeSetupJob?.cancel()
        wakeSetupJob = null
        container.conversationManager.onReturnToWake = null
        stopWakeEngine()
        container.conversationManager.stop()
        container.approvals.cancelPending()
        container.stateStore.set(AssistantState.OFF)
        VoiceDiagnostics.setEngine("none", "none", 0)
        VoiceDiagnostics.record("Service", "assistant stopped and microphone released")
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
