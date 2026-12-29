package com.mobiagent.ai.session

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.mobiagent.ai.assistant.AssistantState
import com.mobiagent.ai.assistant.AssistantStateMachine
import com.mobiagent.ai.assistant.AssistantStateStore
import com.mobiagent.ai.voice.VoiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Hands-free voice session.
 *
 * Wake-gated: while idle only the wake-word engine owns the microphone. After the wake phrase
 * the foreground service stops the wake engine and calls [onWake]; this manager then captures a
 * single spoken command with Android SpeechRecognizer, runs it through the same AI command
 * pipeline as typed chat, speaks the reply through [VoiceController], and finally asks the
 * service to resume wake-word listening via [onReturnToWake].
 *
 * All state transitions are guarded to avoid the old ON/OFF oscillation loop, and only one
 * SpeechRecognizer/microphone capture is ever active per turn.
 */
class ConversationSessionManager(
    private val context: Context,
    private val stateStore: AssistantStateStore,
    private val voice: VoiceController,
    private val localeProvider: () -> String,
    private val ttsEnabledProvider: () -> Boolean,
    private val onUserTranscript: (String) -> Unit,
    private val onAssistantReply: (String) -> Unit,
    private val onNotice: (String) -> Unit,
    private val executeCommand: suspend (text: String, onReply: (String) -> Unit) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    private val busy = AtomicBoolean(false)

    @Volatile
    private var recognizer: SpeechRecognizer? = null
    private var turnJob: Job? = null
    private var timeoutJob: Job? = null

    @Volatile
    var onReturnToWake: (() -> Unit)? = null

    fun isActive(): Boolean = active.get()
    val isBusy: Boolean get() = busy.get()

    /** Activates the session in wake-gated mode; no microphone capture starts yet. */
    fun start() {
        if (active.get()) return
        active.set(true)
        busy.set(false)
        log("session started (wake-gated)")
        setState(AssistantState.LISTENING_FOR_WAKE_WORD)
    }

    fun onWake(phrase: String) {
        if (!active.get()) return
        if (!busy.compareAndSet(false, true)) {
            log("wake ignored: turn already in progress")
            return
        }
        log("wake word detected (alias matched, len=${phrase.length})")
        setState(AssistantState.WAKE_WORD_DETECTED)
        mainHandler.post { startCapture() }
    }

    private fun startCapture() {
        if (!active.get()) {
            finishTurn()
            return
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            log("capture blocked: RECORD_AUDIO not granted")
            setState(AssistantState.PERMISSION_REQUIRED)
            onNotice("Microphone permission is required for voice input.")
            finishTurn()
            return
        }
        if (!runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)) {
            log("capture blocked: SpeechRecognizer unavailable")
            setState(AssistantState.ERROR)
            onNotice("Speech recognition is not available on this device — use text input.")
            finishTurn()
            return
        }
        try {
            destroyRecognizer()
            val rec = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = rec
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    log("stt ready")
                }

                override fun onBeginningOfSpeech() {
                    log("stt speech started")
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    log("stt end of speech")
                    if (active.get() && busy.get()) {
                        setState(AssistantState.TRANSCRIBING)
                    }
                }

                override fun onError(error: Int) {
                    log("stt error=$error")
                    cancelTimeout()
                    mainHandler.post { destroyRecognizer() }
                    if (!active.get()) {
                        finishTurn()
                        return
                    }
                    val message = sttErrorMessage(error)
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        setState(AssistantState.PERMISSION_REQUIRED)
                    }
                    onNotice(message)
                    finishTurn()
                }

                override fun onResults(results: Bundle?) {
                    cancelTimeout()
                    val text = firstTranscript(results)
                    log("stt results: ${if (text.isNullOrBlank()) "empty" else "len=${text.length}"}")
                    mainHandler.post { destroyRecognizer() }
                    if (!active.get()) {
                        finishTurn()
                        return
                    }
                    if (text.isNullOrBlank()) {
                        onNotice("No speech recognized — say \"Hey Mobi\" and try again.")
                        finishTurn()
                        return
                    }
                    setState(AssistantState.TRANSCRIBING)
                    handleFinalText(text)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val text = firstTranscript(partialResults)
                    log("stt partial len=${text?.length ?: 0}")
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val language = localeProvider().ifBlank { "en-US" }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            setState(AssistantState.CAPTURING_USER_SPEECH)
            rec.startListening(intent)
            log("stt listening started language=$language")
            armTimeout(CAPTURE_TIMEOUT_MS)
        } catch (e: Throwable) {
            log("capture start failed: ${e.javaClass.simpleName}: ${e.message}")
            mainHandler.post { destroyRecognizer() }
            if (active.get()) {
                setState(AssistantState.ERROR)
                onNotice("Could not start speech recognition — use text input.")
            }
            finishTurn()
        }
    }

    private fun armTimeout(ms: Long) {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(ms)
            if (busy.get() && active.get()) {
                log("stt capture timed out")
                mainHandler.post { destroyRecognizer() }
                onNotice("No speech detected — say \"Hey Mobi\" and try again.")
                finishTurn()
            }
        }
    }

    private fun cancelTimeout() {
        timeoutJob?.cancel()
        timeoutJob = null
    }

    private fun handleFinalText(text: String) {
        onUserTranscript(text)
        turnJob?.cancel()
        turnJob = scope.launch {
            try {
                if (!active.get()) return@launch
                setState(AssistantState.PROCESSING_AI_REQUEST)
                var reply: String? = null
                executeCommand(text) { response ->
                    reply = response
                }
                if (!active.get()) return@launch
                val finalReply = reply
                if (finalReply.isNullOrBlank()) {
                    onNotice("No response was received from the assistant.")
                } else {
                    onAssistantReply(finalReply)
                    setState(AssistantState.SPEAKING_RESPONSE)
                    if (ttsEnabledProvider()) {
                        speakAndWait(finalReply)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log("voice turn failed: ${e.javaClass.simpleName}: ${e.message}")
                if (active.get()) {
                    onNotice("Voice request failed — please try again or type your command.")
                }
            } finally {
                if (active.get()) {
                    setState(AssistantState.RETURNING_TO_LISTENING)
                }
                finishTurn()
            }
        }
    }

    private suspend fun speakAndWait(text: String) {
        val locale = localeProvider()
        val completed = withTimeoutOrNull(TTS_TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                if (!active.get()) {
                    if (cont.isActive) cont.resume(false)
                    return@suspendCancellableCoroutine
                }
                runCatching {
                    voice.speak(text, locale) {
                        if (cont.isActive) cont.resume(true)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(false)
                }
                cont.invokeOnCancellation {
                    runCatching { voice.stopSpeaking() }
                }
            }
        }
        if (completed == null) {
            log("tts wait timed out")
            runCatching { voice.stopSpeaking() }
        } else {
            log("tts finished=$completed")
        }
    }

    /** Ends the current turn and hands the microphone back to wake-word listening. */
    private fun finishTurn() {
        cancelTimeout()
        turnJob = null
        busy.set(false)
        mainHandler.post { destroyRecognizer() }
        if (active.get()) {
            if (stateStore.get() != AssistantState.RETURNING_TO_LISTENING &&
                stateStore.get() != AssistantState.PERMISSION_REQUIRED
            ) {
                setState(AssistantState.RETURNING_TO_LISTENING)
            }
            onReturnToWake?.invoke()
        }
    }

    private fun destroyRecognizer() {
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            runCatching { rec.cancel() }
            runCatching { rec.destroy() }
        }
    }

    private fun firstTranscript(bundle: Bundle?): String? = try {
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull { it.isNotBlank() }?.trim()?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }

    /** Kept for screen-share compatibility; live screen questions use the typed/voice command context. */
    fun onScreenFrame(jpeg: ByteArray) {
        // Screen frames are analyzed by HomeViewModel/ScreenUnderstandingManager and injected as
        // transient command context; no separate Live socket is used in the hands-free pipeline.
    }

    fun stop() {
        active.set(false)
        busy.set(false)
        cancelTimeout()
        turnJob?.cancel()
        turnJob = null
        destroyRecognizer()
        runCatching { voice.stopSpeaking() }
        setState(AssistantState.OFF)
        log("session stopped")
    }

    private fun setState(to: AssistantState) {
        val from = stateStore.get()
        if (!AssistantStateMachine.canTransition(from, to)) {
            Log.w(TAG, "invalid state transition $from -> $to (applied with guard)")
        }
        if (active.get() || to == AssistantState.OFF) {
            stateStore.set(to)
        }
    }

    private fun log(message: String) {
        Log.i(TAG, message)
    }

    companion object {
        private const val TAG = "MobiVoice"
        const val CAPTURE_TIMEOUT_MS = 15_000L
        const val TTS_TIMEOUT_MS = 30_000L

        internal fun sttErrorMessage(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                "No speech recognized — say \"Hey Mobi\" and try again."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "Microphone permission is required for voice input."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Speech recognition needs a network connection."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                "Speech recognizer is busy — try again in a moment."
            SpeechRecognizer.ERROR_AUDIO ->
                "Audio recording error — try again."
            else ->
                "Speech recognition failed ($error) — you can type your command."
        }
    }
}
