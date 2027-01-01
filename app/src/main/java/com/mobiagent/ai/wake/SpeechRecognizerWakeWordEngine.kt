package com.mobiagent.ai.wake

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.mobiagent.ai.util.FatalErrors
import com.mobiagent.ai.voice.VoiceDiagnostics
import java.util.concurrent.atomic.AtomicLong

/**
 * Fallback wake-word engine using the platform SpeechRecognizer when the local Vosk model
 * has not been provisioned. It is a real recognizer loop, not a placeholder, but unlike Vosk
 * it may depend on the device's speech service and network availability.
 *
 * A matching partial result is held until the final transcript arrives (or a short bounded
 * timeout/terminal error), so an inline command is preserved and the mic is not stopped while
 * the owner is still speaking. Only lengths and fixed wake labels are written to diagnostics.
 */
class SpeechRecognizerWakeWordEngine(
    private val context: Context,
    private val wakePhrase: String = "hey mobi",
    private val languageTag: String = "en-US"
) : LocalWakeWordEngine {

    @Volatile
    private var running = false
    @Volatile
    override var lastWakeWasFinal: Boolean = false
        private set

    private var recognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var onWakeCallback: ((String) -> Unit)? = null
    private var onErrorCallback: ((String) -> Unit)? = null
    private var onReadyCallback: (() -> Unit)? = null
    private val readyDelivered = java.util.concurrent.atomic.AtomicBoolean(false)
    private var restartJob: Runnable? = null
    private var pendingFinalizeJob: Runnable? = null
    private var consecutiveErrors = 0
    private var listeningNow = false
    private val engineGeneration = AtomicLong(0L)

    override val isRunning: Boolean get() = running

    override fun start(
        onWake: (String) -> Unit,
        onError: (String) -> Unit,
        onReady: () -> Unit
    ) {
        if (running) return
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("RECORD_AUDIO permission required for wake word")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            throw IllegalStateException("Speech recognition is not available on this device")
        }
        running = true
        engineGeneration.incrementAndGet()
        consecutiveErrors = 0
        listeningNow = false
        lastWakeWasFinal = false
        onWakeCallback = onWake
        onErrorCallback = onError
        onReadyCallback = onReady
        readyDelivered.set(false)
        startListening()
    }

    override fun stop() {
        running = false
        engineGeneration.incrementAndGet()
        listeningNow = false
        cancelPendingFinalize()
        restartJob?.let { mainHandler.removeCallbacks(it) }
        restartJob = null
        onWakeCallback = null
        onErrorCallback = null
        onReadyCallback = null
        val toDestroy = recognizer
        recognizer = null
        mainHandler.post {
            FatalErrors.runCatchingNonFatal { toDestroy?.stopListening() }
            FatalErrors.runCatchingNonFatal { toDestroy?.cancel() }
            FatalErrors.runCatchingNonFatal { toDestroy?.destroy() }
        }
    }

    private fun cancelPendingFinalize() {
        pendingFinalizeJob?.let { mainHandler.removeCallbacks(it) }
        pendingFinalizeJob = null
    }

    private fun scheduleRestart(delayMs: Long, generation: Long) {
        if (!running || engineGeneration.get() != generation) return
        restartJob?.let { mainHandler.removeCallbacks(it) }
        val job = Runnable {
            if (engineGeneration.get() == generation) startListening()
        }
        restartJob = job
        mainHandler.postDelayed(job, delayMs)
    }

    private fun schedulePendingFinalize(generation: Long, gate: WakeMatchGate) {
        cancelPendingFinalize()
        val job = Runnable {
            pendingFinalizeJob = null
            if (!running || engineGeneration.get() != generation) return@Runnable
            val decision = gate.takePending() ?: return@Runnable
            deliverWake(decision, generation, "partial-timeout")
        }
        pendingFinalizeJob = job
        mainHandler.postDelayed(job, PARTIAL_FINALIZE_DELAY_MS)
    }

    private fun deliverWake(decision: WakeMatchGate.WakeDecision, generation: Long, trigger: String) {
        if (!running || engineGeneration.get() != generation) return
        val transcript = decision.transcript.orEmpty()
        lastWakeWasFinal = decision.isFinal
        running = false
        listeningNow = false
        cancelPendingFinalize()
        VoiceDiagnostics.setWakeDetected(decision.isFinal)
        VoiceDiagnostics.record(
            "Wake",
            "MATCHED (platform $trigger, final=${decision.isFinal}, len=${transcript.length})"
        )
        FatalErrors.runCatchingNonFatal { recognizer?.stopListening() }
        FatalErrors.runCatchingNonFatal { onWakeCallback?.invoke(transcript) }
    }

    private fun startListening() {
        if (!running) return
        val generation = engineGeneration.get()
        mainHandler.post {
            if (!running || engineGeneration.get() != generation) return@post
            if (listeningNow) return@post
            try {
                val rec = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
                    recognizer = it
                }
                val gate = WakeMatchGate(wakePhrase, PARTIAL_FINALIZE_DELAY_MS)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                rec.setRecognitionListener(object : RecognitionListener {
                    private fun stale(): Boolean = !running || engineGeneration.get() != generation

                    override fun onReadyForSpeech(params: Bundle?) {
                        if (stale()) return
                        listeningNow = true
                        consecutiveErrors = 0
                        VoiceDiagnostics.setEngine("platform-speech-fallback", "SPEECH_RECOGNIZER", 0)
                        VoiceDiagnostics.record("PlatformWake", "onReadyForSpeech lang=$languageTag")
                        // Only report ready once the platform recognizer actually owns the mic.
                        if (readyDelivered.compareAndSet(false, true)) {
                            FatalErrors.runCatchingNonFatal { onReadyCallback?.invoke() }
                        }
                    }

                    override fun onBeginningOfSpeech() {
                        if (!stale()) VoiceDiagnostics.record("PlatformWake", "onBeginningOfSpeech")
                    }

                    override fun onRmsChanged(rmsdB: Float) {
                        if (!stale() && rmsdB > 0f) {
                            val norm = (rmsdB / 10f).coerceIn(0f, 1f)
                            VoiceDiagnostics.recordAudioFrame(norm, norm > 0.05f)
                        }
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        if (!stale()) VoiceDiagnostics.record("PlatformWake", "onEndOfSpeech")
                    }

                    override fun onError(error: Int) {
                        if (stale()) return
                        listeningNow = false
                        cancelPendingFinalize()
                        if (shouldDeliverPendingOnError(error)) {
                            val pending = gate.takePending()
                            if (pending != null) {
                                deliverWake(pending, generation, "error-fallback")
                                return
                            }
                        }
                        gate.clear()
                        consecutiveErrors++
                        VoiceDiagnostics.record("PlatformWake", "onError code=$error count=$consecutiveErrors", isError = true)
                        if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                            val message = when (error) {
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                    "Microphone permission is required for wake-word listening."
                                SpeechRecognizer.ERROR_NETWORK,
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                    "Wake-word recognition needs network (or install the offline model in Settings)."
                                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                    "Wake-word recognition language is unavailable on this device. Install the offline model in Settings."
                                else ->
                                    "Wake-word recognition is failing ($error). Install the offline model in Settings."
                            }
                            running = false
                            onErrorCallback?.invoke(message)
                            return
                        }
                        // Back off to avoid a hot restart loop on repeated errors.
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                            SpeechRecognizer.ERROR_CLIENT -> 1500L
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 400L
                            else -> 900L
                        }
                        scheduleRestart(delay, generation)
                    }

                    override fun onResults(results: Bundle?) {
                        if (stale()) return
                        listeningNow = false
                        consecutiveErrors = 0
                        cancelPendingFinalize()
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                        if (text.isNotBlank()) {
                            VoiceDiagnostics.record("PlatformWake", "final len=${text.length}")
                        }
                        val decision = gate.onFinal(text, SystemClock.uptimeMillis())
                        if (decision.deliver) {
                            deliverWake(decision, generation, "final")
                            return
                        }
                        if (running) scheduleRestart(300, generation)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (stale()) return
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                        if (text.isBlank()) return
                        val changed = gate.onPartial(text, SystemClock.uptimeMillis())
                        if (gate.hasPending) {
                            if (changed || pendingFinalizeJob == null) {
                                VoiceDiagnostics.record("PlatformWake", "partial wake candidate len=${text.length}")
                                schedulePendingFinalize(generation, gate)
                            }
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                listeningNow = true
                rec.startListening(intent)
            } catch (e: Exception) {
                listeningNow = false
                VoiceDiagnostics.record("PlatformWake", "start failed (${e.javaClass.simpleName})", isError = true)
                scheduleRestart(1000, generation)
            }
        }
    }

    private fun shouldDeliverPendingOnError(error: Int): Boolean = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        SpeechRecognizer.ERROR_AUDIO -> true
        else -> false
    }

    companion object {
        private const val MAX_CONSECUTIVE_ERRORS = 5
        internal const val PARTIAL_FINALIZE_DELAY_MS = 1_000L
    }
}
