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
import com.mobiagent.ai.util.FatalErrors
import com.mobiagent.ai.voice.VoiceController
import com.mobiagent.ai.voice.VoiceDiagnostics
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
import java.util.concurrent.atomic.AtomicLong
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
 * Every capture/turn is tagged with a monotonically increasing generation token. Callbacks from
 * an old, cancelled recognizer are ignored, so a late error/result can never terminate a newer
 * turn. Only one SpeechRecognizer/microphone capture is ever active per turn and the recognizer
 * is destroyed before wake listening resumes (single microphone owner).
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
    private val turnGeneration = AtomicLong(0L)
    private val captureGeneration = AtomicLong(0L)

    @Volatile
    private var recognizer: SpeechRecognizer? = null
    private var turnJob: Job? = null
    private var timeoutJob: Job? = null
    private var retriedCapture = false

    @Volatile
    var onReturnToWake: (() -> Unit)? = null

    fun isActive(): Boolean = active.get()
    val isBusy: Boolean get() = busy.get()

    /** Activates the session in wake-gated mode; no microphone capture starts yet. */
    fun start() {
        if (active.getAndSet(true)) return
        busy.set(false)
        turnGeneration.incrementAndGet()
        log("session started (wake-gated)")
    }

    @Volatile
    private var lastTranscriptSent: String = ""
    @Volatile
    private var lastTranscriptAtMs: Long = 0L

    fun onWake(phrase: String, inlineCommand: String? = null): Boolean {
        if (!active.get()) return false
        if (!busy.compareAndSet(false, true)) {
            log("wake ignored: turn already in progress")
            return false
        }
        retriedCapture = false
        val generation = turnGeneration.incrementAndGet()
        log("wake word detected (alias matched, len=${phrase.length}, inline=${!inlineCommand.isNullOrBlank()})")
        setState(AssistantState.WAKE_WORD_DETECTED)
        val trimmedInline = inlineCommand?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedInline != null) {
            log("using inline command captured with wake phrase (len=${trimmedInline.length})")
            handleFinalText(trimmedInline, generation)
            return true
        }
        // The wake engine has already released the microphone synchronously before onWake() is
        // posted. Keep the HAL settle delay short so the first word of the command is not clipped.
        mainHandler.postDelayed({ startCapture(generation) }, WAKE_TO_CAPTURE_DELAY_MS)
        return true
    }

    private fun isTurnCurrent(generation: Long): Boolean =
        active.get() && busy.get() && turnGeneration.get() == generation

    /** Also guards against late callbacks from a previous recognizer (e.g. during a retry). */
    private fun isCaptureCurrent(generation: Long, captureId: Long): Boolean =
        isTurnCurrent(generation) && captureGeneration.get() == captureId

    private fun startCapture(generation: Long) {
        if (!isTurnCurrent(generation)) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            log("capture blocked: RECORD_AUDIO not granted")
            setState(AssistantState.PERMISSION_REQUIRED)
            onNotice("Microphone permission is required for voice input.")
            finishTurn(generation)
            return
        }
        if (!FatalErrors.runCatchingNonFatal { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)) {
            log("capture blocked: SpeechRecognizer unavailable")
            setState(AssistantState.ERROR)
            onNotice("Speech recognition is not available on this device — use text input.")
            finishTurn(generation)
            return
        }
        try {
            destroyRecognizer()
            val captureId = captureGeneration.incrementAndGet()
            val rec = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = rec
            rec.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (isCaptureCurrent(generation, captureId)) log("stt ready")
                }

                override fun onBeginningOfSpeech() {
                    if (isCaptureCurrent(generation, captureId)) log("stt speech started")
                }

                override fun onRmsChanged(rmsdB: Float) {}

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    if (!isCaptureCurrent(generation, captureId)) return
                    log("stt end of speech")
                    setState(AssistantState.TRANSCRIBING)
                }

                override fun onError(error: Int) {
                    if (!isCaptureCurrent(generation, captureId)) {
                        log("stt stale error ignored=$error")
                        return
                    }
                    log("stt error=$error")
                    cancelTimeout()
                    destroyRecognizer()
                    val message = sttErrorMessage(error)
                    if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        setState(AssistantState.PERMISSION_REQUIRED)
                        onNotice(message)
                        finishTurn(generation)
                        return
                    }
                    val transient = error == SpeechRecognizer.ERROR_AUDIO ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                    if (transient && !retriedCapture) {
                        retriedCapture = true
                        log("stt transient error=$error; retrying capture once")
                        mainHandler.postDelayed({
                            if (isTurnCurrent(generation)) startCapture(generation)
                        }, CAPTURE_RETRY_DELAY_MS)
                        return
                    }
                    if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                        error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                    ) {
                        // Surface honestly and do not spin-loop into wake listening on an unsupported locale.
                        val lang = localeProvider().ifBlank { "en-US" }
                        setState(AssistantState.ERROR)
                        onNotice(
                            "Speech recognition language \"$lang\" is not available on this device. " +
                                "Switch language in Settings or type your command."
                        )
                        finishTurn(generation, resumeWake = false)
                        return
                    }
                    onNotice(message)
                    finishTurn(generation)
                }

                override fun onResults(results: Bundle?) {
                    if (!isCaptureCurrent(generation, captureId)) {
                        log("stt stale results ignored")
                        return
                    }
                    cancelTimeout()
                    val text = firstTranscript(results)
                    log("stt results: ${if (text.isNullOrBlank()) "empty" else "len=${text.length}"}")
                    destroyRecognizer()
                    if (!isTurnCurrent(generation)) return
                    if (text.isNullOrBlank()) {
                        onNotice("No speech recognized — say \"Hey Mobi\" and try again.")
                        finishTurn(generation)
                        return
                    }
                    setState(AssistantState.TRANSCRIBING)
                    handleFinalText(text, generation)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!isCaptureCurrent(generation, captureId)) return
                    val text = firstTranscript(partialResults)
                    log("stt partial len=${text?.length ?: 0}")
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val language = localeProvider().ifBlank { "en-US" }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
            setState(AssistantState.CAPTURING_USER_SPEECH)
            rec.startListening(intent)
            log("stt listening started language=$language")
            armTimeout(generation, captureId)
        } catch (e: Throwable) {
            FatalErrors.rethrowIfFatal(e)
            log("capture start failed: ${e.javaClass.simpleName}: ${e.message}")
            destroyRecognizer()
            if (isTurnCurrent(generation)) {
                setState(AssistantState.ERROR)
                onNotice("Could not start speech recognition — use text input.")
            }
            finishTurn(generation)
        }
    }

    private fun armTimeout(generation: Long, captureId: Long) {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(CAPTURE_TIMEOUT_MS)
            if (!isCaptureCurrent(generation, captureId)) return@launch
            log("stt capture timed out")
            mainHandler.post {
                if (!isCaptureCurrent(generation, captureId)) return@post
                destroyRecognizer()
                onNotice("No speech detected — say \"Hey Mobi\" and try again.")
                finishTurn(generation)
            }
        }
    }

    private fun cancelTimeout() {
        timeoutJob?.cancel()
        timeoutJob = null
    }

    private fun handleFinalText(text: String, generation: Long) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            finishTurn(generation)
            return
        }
        val nowMs = System.currentTimeMillis()
        if (cleaned.equals(lastTranscriptSent, ignoreCase = true) && nowMs - lastTranscriptAtMs < DUPLICATE_TRANSCRIPT_WINDOW_MS) {
            log("duplicate transcript suppressed (len=${cleaned.length})")
            finishTurn(generation)
            return
        }
        lastTranscriptSent = cleaned
        lastTranscriptAtMs = nowMs
        if (stateStore.get() != AssistantState.TRANSCRIBING) {
            setState(AssistantState.TRANSCRIBING)
        }
        onUserTranscript(cleaned)
        turnJob?.cancel()
        var spokeReply = false
        turnJob = scope.launch {
            try {
                if (!isTurnCurrent(generation)) return@launch
                setState(AssistantState.PROCESSING_AI_REQUEST)
                log("gemini request started (len=${cleaned.length})")
                val aiStartMs = System.currentTimeMillis()
                var reply: String? = null
                val completed = withTimeoutOrNull(COMMAND_TIMEOUT_MS) {
                    executeCommand(cleaned) { response -> reply = response }
                    true
                }
                if (!isTurnCurrent(generation)) return@launch
                if (completed == null) {
                    VoiceDiagnostics.record("AI", "voice command timed out", isError = true)
                    onNotice("The request timed out — returning to wake listening.")
                    return@launch
                }
                val finalReply = reply
                log("gemini response received in ${System.currentTimeMillis() - aiStartMs}ms (len=${finalReply?.length ?: 0})")
                if (finalReply.isNullOrBlank()) {
                    onNotice("No response was received from the assistant.")
                } else {
                    onAssistantReply(finalReply)
                    setState(AssistantState.SPEAKING_RESPONSE)
                    if (ttsEnabledProvider()) {
                        spokeReply = true
                        log("tts started")
                        speakAndWait(finalReply, generation)
                        log("tts completed")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                FatalErrors.rethrowIfFatal(e)
                VoiceDiagnostics.record("Session", "voice turn failed: ${e.javaClass.simpleName}: ${e.message}", isError = true)
                if (isTurnCurrent(generation)) {
                    onNotice("Voice request failed — please try again or type your command.")
                }
            } finally {
                finishTurn(generation, delayBeforeWakeMs = if (spokeReply) POST_TTS_RESUME_DELAY_MS else 0L)
            }
        }
    }

    private suspend fun speakAndWait(text: String, generation: Long) {
        val locale = localeProvider()
        val completed = withTimeoutOrNull(TTS_TIMEOUT_MS) {
            suspendCancellableCoroutine<Boolean> { cont ->
                if (!isTurnCurrent(generation)) {
                    if (cont.isActive) cont.resume(false)
                    return@suspendCancellableCoroutine
                }
                FatalErrors.runCatchingNonFatal {
                    voice.speak(text, locale) {
                        if (cont.isActive) cont.resume(true)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(false)
                }
                cont.invokeOnCancellation {
                    FatalErrors.runCatchingNonFatal { voice.stopSpeaking() }
                }
            }
        }
        if (completed == null) {
            log("tts wait timed out")
            FatalErrors.runCatchingNonFatal { voice.stopSpeaking() }
        } else {
            log("tts finished=$completed")
        }
    }

    /**
     * Ends the current turn and hands the microphone back to wake-word listening. Runs cleanup
     * on the main thread after destroying the recognizer so wake capture never starts while the
     * old speech recognizer still owns the microphone.
     */
    private fun finishTurn(
        generation: Long,
        resumeWake: Boolean = true,
        delayBeforeWakeMs: Long = 0L
    ) {
        if (turnGeneration.get() != generation) return
        cancelTimeout()
        turnJob = null
        val wasBusy = busy.getAndSet(false)
        if (!wasBusy) return
        mainHandler.post {
            if (turnGeneration.get() != generation || !active.get()) return@post
            destroyRecognizer()
            val current = stateStore.get()
            val blockedState = current == AssistantState.PERMISSION_REQUIRED ||
                current == AssistantState.ERROR ||
                current == AssistantState.OFF
            if (!resumeWake || blockedState) {
                log("turn ended without resuming wake (state=$current, resumeWake=$resumeWake)")
                return@post
            }
            if (current != AssistantState.RETURNING_TO_LISTENING) {
                setState(AssistantState.RETURNING_TO_LISTENING)
            }
            val resumeAction = {
                if (turnGeneration.get() == generation && active.get() && !busy.get() &&
                    stateStore.get() != AssistantState.OFF &&
                    stateStore.get() != AssistantState.ERROR &&
                    stateStore.get() != AssistantState.PERMISSION_REQUIRED
                ) {
                    onReturnToWake?.invoke()
                }
            }
            if (delayBeforeWakeMs > 0L) {
                mainHandler.postDelayed(resumeAction, delayBeforeWakeMs)
            } else {
                resumeAction()
            }
        }
    }

    private fun destroyRecognizer() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { destroyRecognizer() }
            return
        }
        // Invalidate any callbacks belonging to the recognizer being torn down.
        captureGeneration.incrementAndGet()
        val rec = recognizer
        recognizer = null
        if (rec != null) {
            FatalErrors.runCatchingNonFatal { rec.cancel() }
            FatalErrors.runCatchingNonFatal { rec.destroy() }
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
        turnGeneration.incrementAndGet()
        captureGeneration.incrementAndGet()
        busy.set(false)
        cancelTimeout()
        turnJob?.cancel()
        turnJob = null
        destroyRecognizer()
        FatalErrors.runCatchingNonFatal { voice.stopSpeaking() }
        stateStore.set(AssistantState.OFF)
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
        VoiceDiagnostics.record("Session", message)
    }

    companion object {
        private const val TAG = "MobiVoice"
        const val CAPTURE_TIMEOUT_MS = 15_000L
        const val CAPTURE_RETRY_DELAY_MS = 900L
        const val WAKE_TO_CAPTURE_DELAY_MS = 150L
        const val POST_TTS_RESUME_DELAY_MS = 450L
        const val DUPLICATE_TRANSCRIPT_WINDOW_MS = 2_500L
        const val COMMAND_TIMEOUT_MS = 180_000L
        const val TTS_TIMEOUT_MS = 45_000L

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
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "Selected speech language is not available on this device — switch language in Settings or type your command."
            else ->
                "Speech recognition failed ($error) — you can type your command."
        }
    }
}
