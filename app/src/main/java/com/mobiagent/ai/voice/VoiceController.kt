package com.mobiagent.ai.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.mobiagent.ai.util.FatalErrors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Platform STT/TTS hooks (docs/04):
 * - SpeechRecognizer for push-to-talk with partial transcripts.
 * - Android TextToSpeech with per-language capability checks and clear fallback notice.
 * All calls are marshalled to the main looper.
 */
class VoiceController(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening

    private val _transcript = MutableStateFlow("")
    val transcript: StateFlow<String> = _transcript

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking

    private val _voiceNotice = MutableStateFlow<String?>(null)
    val voiceNotice: StateFlow<String?> = _voiceNotice

    val sttAvailable: Boolean
        get() = FatalErrors.runCatchingNonFatal { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsUnavailable = false
    private var pendingSpeech: Triple<String, String, (() -> Unit)?>? = null
    private var utteranceDone: (() -> Unit)? = null
    private val utteranceTracker = UtteranceTracker()
    private val audioManager: AudioManager? =
        FatalErrors.runCatchingNonFatal { context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
    private var ttsFocusRequest: AudioFocusRequest? = null

    private fun requestTtsAudioFocus() {
        val am = audioManager ?: return
        FatalErrors.runCatchingNonFatal {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = ttsFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(false)
                    .build()
                    .also { ttsFocusRequest = it }
                am.requestAudioFocus(req)
            }
        }
    }

    private fun abandonTtsAudioFocus() {
        val am = audioManager ?: return
        val req = ttsFocusRequest ?: return
        FatalErrors.runCatchingNonFatal {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                am.abandonAudioFocusRequest(req)
            }
        }
    }

    init {
        tts = try {
            TextToSpeech(context.applicationContext) { status ->
                mainHandler.post { handleTtsInit(status) }
            }
        } catch (e: Exception) {
            ttsUnavailable = true
            _voiceNotice.value = "Voice output unavailable on this device — responses are shown as text."
            null
        }
    }

    private fun handleTtsInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts
            if (engine == null) {
                ttsUnavailable = true
                ttsReady = false
                _speaking.value = false
                _voiceNotice.value = "Voice output unavailable on this device — responses are shown as text."
                val pendingDone = pendingSpeech?.third
                pendingSpeech = null
                pendingDone?.invoke()
                return
            }
            ttsReady = true
            try {
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {
                        onMain {
                            if (utteranceTracker.isActive(id)) _speaking.value = true
                        }
                    }

                    override fun onDone(id: String?) {
                        onMain {
                            // Ignore callbacks from an older/flushed utterance.
                            if (!utteranceTracker.complete(id)) return@onMain
                            abandonTtsAudioFocus()
                            _speaking.value = false
                            val done = utteranceDone
                            utteranceDone = null
                            done?.invoke()
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        onMain {
                            if (!utteranceTracker.complete(id)) return@onMain
                            abandonTtsAudioFocus()
                            _speaking.value = false
                            _voiceNotice.value = "Voice playback failed; response is shown as text."
                            val done = utteranceDone
                            utteranceDone = null
                            done?.invoke()
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        onMain {
                            if (!utteranceTracker.complete(id)) return@onMain
                            abandonTtsAudioFocus()
                            _speaking.value = false
                            _voiceNotice.value = "Voice playback failed ($errorCode); response is shown as text."
                            val done = utteranceDone
                            utteranceDone = null
                            done?.invoke()
                        }
                    }
                })
            } catch (e: Exception) {
                _voiceNotice.value = "Voice playback unavailable; responses are shown as text."
            }
            pendingSpeech?.let { (text, tag, done) ->
                pendingSpeech = null
                doSpeak(text, tag, done)
            }
        } else {
            ttsUnavailable = true
            ttsReady = false
            val pendingDone = pendingSpeech?.third
            pendingSpeech = null
            _speaking.value = false
            _voiceNotice.value = "Voice output unavailable on this device — responses are shown as text."
            pendingDone?.invoke()
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun startListening(languageTag: String) {
        onMain {
            if (!sttAvailable) {
                _voiceNotice.value = "Speech recognition is not available on this device — use text input."
                return@onMain
            }
            try {
                if (recognizer == null) {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(context).also { rec ->
                        rec.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) {
                                _isListening.value = true
                                _transcript.value = ""
                                _voiceNotice.value = null
                            }

                            override fun onBeginningOfSpeech() {}
                            override fun onRmsChanged(rmsdB: Float) {}
                            override fun onBufferReceived(buffer: ByteArray?) {}
                            override fun onEndOfSpeech() {
                                _isListening.value = false
                            }

                            override fun onError(error: Int) {
                                _isListening.value = false
                                _voiceNotice.value = speechErrorMessage(error)
                            }

                            override fun onResults(results: Bundle?) {
                                _isListening.value = false
                                val text = firstTranscript(results)
                                if (!text.isNullOrBlank()) {
                                    _transcript.value = text
                                    _voiceNotice.value = null
                                } else {
                                    _voiceNotice.value = "No speech recognized — try again or type your command."
                                }
                            }

                            override fun onPartialResults(partialResults: Bundle?) {
                                val text = firstTranscript(partialResults)
                                if (!text.isNullOrBlank()) _transcript.value = text
                            }

                            override fun onEvent(eventType: Int, params: Bundle?) {}
                        })
                    }
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak your command")
                }
                recognizer?.startListening(intent)
                _isListening.value = true
                _transcript.value = ""
            } catch (e: Exception) {
                _isListening.value = false
                _voiceNotice.value = "Could not start speech recognition — use text input."
            }
        }
    }

    private fun firstTranscript(bundle: Bundle?): String? = try {
        chooseTranscript(bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
    } catch (e: Exception) {
        null
    }

    fun stopListening() {
        onMain {
            FatalErrors.runCatchingNonFatal { recognizer?.stopListening() }
            _isListening.value = false
        }
    }

    fun cancelListening() {
        onMain {
            FatalErrors.runCatchingNonFatal { recognizer?.cancel() }
            _isListening.value = false
        }
    }

    fun speak(text: String, languageTag: String, onDone: (() -> Unit)? = null) {
        if (text.isBlank()) {
            onDone?.invoke()
            return
        }
        onMain {
            if (ttsUnavailable || tts == null) {
                _speaking.value = false
                _voiceNotice.value = "Voice output unavailable on this device — responses are shown as text."
                onDone?.invoke()
                return@onMain
            }
            if (!ttsReady) {
                pendingSpeech?.third?.invoke()
                pendingSpeech = Triple(text, languageTag, onDone)
                _voiceNotice.value = "Preparing voice output…"
                return@onMain
            }
            doSpeak(text, languageTag, onDone)
        }
    }

    private fun doSpeak(text: String, languageTag: String, onDone: (() -> Unit)?) {
        val engine = tts
        if (engine == null) {
            _speaking.value = false
            _voiceNotice.value = "Voice output unavailable on this device — responses are shown as text."
            onDone?.invoke()
            return
        }
        val requested = Locale.forLanguageTag(languageTag)
        val langResult = try {
            engine.setLanguage(requested)
        } catch (e: Exception) {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
        if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
            val fallback = loadEnglishVoice(engine)
            if (!fallback) {
                _voiceNotice.value = "No usable voice on this device — responses are shown as text."
                _speaking.value = false
                onDone?.invoke()
                return
            }
            _voiceNotice.value = "Voice for ${requested.displayLanguage} is not available; using the device's English voice. Text is shown in the requested language."
        } else {
            _voiceNotice.value = null
        }
        utteranceDone = onDone
        val utteranceId = utteranceTracker.start()
        requestTtsAudioFocus()
        _speaking.value = true
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
        val result = try {
            engine.speak(text.take(4000), TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        } catch (e: Exception) {
            TextToSpeech.ERROR
        }
        if (result != TextToSpeech.SUCCESS) {
            utteranceTracker.clear()
            abandonTtsAudioFocus()
            _speaking.value = false
            _voiceNotice.value = "Voice output could not start — response is shown as text."
            val done = utteranceDone
            utteranceDone = null
            done?.invoke()
        }
    }

    private fun loadEnglishVoice(engine: TextToSpeech): Boolean {
        val candidates = listOf(Locale.US, Locale.UK, Locale.ENGLISH)
        for (locale in candidates) {
            val r = try {
                engine.setLanguage(locale)
            } catch (e: Exception) {
                TextToSpeech.LANG_NOT_SUPPORTED
            }
            if (r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED) return true
        }
        return false
    }

    fun stopSpeaking() {
        onMain {
            FatalErrors.runCatchingNonFatal { tts?.stop() }
            utteranceTracker.clear()
            abandonTtsAudioFocus()
            _speaking.value = false
            val pendingDone = pendingSpeech?.third
            pendingSpeech = null
            val done = utteranceDone
            utteranceDone = null
            pendingDone?.invoke()
            done?.invoke()
        }
    }

    companion object {
        internal fun speechErrorMessage(error: Int): String = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error — try again."
            SpeechRecognizer.ERROR_CLIENT -> "Speech recognizer error — try again or type your command."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is required for voice input."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs a network connection."
            SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized — try again or type your command."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy — try again."
            SpeechRecognizer.ERROR_SERVER -> "Speech recognition server error — try again or type your command."
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected — say \"Hey Mobi\" or type your command."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "The selected speech language is not available on this device — switch language in Settings or type your command."
            else -> "Speech recognition error ($error). You can type your command instead."
        }

        internal fun chooseTranscript(results: List<String>?): String? =
            results?.firstOrNull { it.isNotBlank() }?.trim()?.takeIf { it.isNotBlank() }
    }
}

/**
 * Tracks the single active TTS utterance id so delayed onDone/onError callbacks from a previous
 * (flushed or stopped) utterance cannot complete the current turn early.
 */
internal class UtteranceTracker {
    private var generation = 0L
    private var activeId: String? = null

    fun start(): String {
        generation++
        val id = "mobiagent_tts_$generation"
        activeId = id
        return id
    }

    fun isActive(id: String?): Boolean = id != null && id == activeId

    /** Returns true only when [id] is the active utterance; clears it on completion. */
    fun complete(id: String?): Boolean {
        if (id == null || id != activeId) return false
        activeId = null
        return true
    }

    fun clear() {
        activeId = null
    }
}
