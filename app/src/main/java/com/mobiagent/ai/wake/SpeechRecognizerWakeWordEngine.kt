package com.mobiagent.ai.wake

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat

/**
 * Fallback wake-word engine using the platform SpeechRecognizer when the local Vosk model
 * has not been provisioned. It is a real recognizer loop, not a placeholder, but unlike Vosk
 * it may depend on the device's speech service and network availability.
 * Listens continuously for "hey mobi" and triggers onWake when detected.
 */
class SpeechRecognizerWakeWordEngine(
    private val context: Context,
    private val wakePhrase: String = "hey mobi",
    private val languageTag: String = "en-US"
) : LocalWakeWordEngine {

    @Volatile
    private var running = false

    private var recognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var onWakeCallback: ((String) -> Unit)? = null
    private var restartJob: Runnable? = null

    override val isRunning: Boolean get() = running

    override fun start(onWake: (String) -> Unit) {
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
        onWakeCallback = onWake
        mainHandler.post { startListening() }
    }

    override fun stop() {
        running = false
        restartJob?.let { mainHandler.removeCallbacks(it) }
        restartJob = null
        onWakeCallback = null
        mainHandler.post {
            runCatching { recognizer?.stopListening() }
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        restartJob?.let { mainHandler.removeCallbacks(it) }
        val job = Runnable { startListening() }
        restartJob = job
        mainHandler.postDelayed(job, delayMs)
    }

    private fun startListening() {
        if (!running) return
        mainHandler.post {
            if (!running) return@post
            try {
                if (recognizer == null) {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(context)
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                recognizer?.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}

                    override fun onError(error: Int) {
                        if (running) {
                            // Back off slightly on repeated errors to avoid a hot restart loop.
                            val delay = when (error) {
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                                SpeechRecognizer.ERROR_CLIENT -> 1500L
                                else -> 600L
                            }
                            scheduleRestart(delay)
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (WakeWordMatcher.matches(text, wakePhrase)) {
                            runCatching { recognizer?.stopListening() }
                            onWakeCallback?.invoke(text)
                        }
                        if (running) scheduleRestart(300)
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (WakeWordMatcher.matches(text, wakePhrase)) {
                            runCatching { recognizer?.stopListening() }
                            onWakeCallback?.invoke(text)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                recognizer?.startListening(intent)
            } catch (e: Exception) {
                scheduleRestart(1000)
            }
        }
    }
}
