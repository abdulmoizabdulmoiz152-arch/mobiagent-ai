package com.mobiagent.ai.wake

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.mobiagent.ai.voice.AudioPcmMetrics
import com.mobiagent.ai.voice.VoiceDiagnostics
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline local wake-word engine backed by Vosk and the openly licensed
 * vosk-model-small-en-us-0.15 model (Apache 2.0).
 *
 * Key reliability guarantees:
 * - Catches Throwable (including native JNA Errors / UnsatisfiedLinkError / OutOfMemoryError)
 *   so failures never hang silently on INITIALIZING.
 * - Measures live PCM-16 amplitude and detects dead/all-zero AudioRecord streams (common with
 *   VOICE_RECOGNITION on some Android 12 OEM builds or when the mic privacy toggle is off).
 *   Automatically falls back from VOICE_RECOGNITION -> MIC if silence persists.
 * - Calls onReady() only after the first real audio buffer is read from the microphone.
 * - Single-release guard prevents double-release races between stop() and the worker thread.
 */
class VoskWakeWordEngine(
    private val context: Context,
    private val wakePhrase: String = "hey mobi",
    private val modelDir: File = WakeWordModelProvisioner.modelDir(context)
) : LocalWakeWordEngine {

    private val running = AtomicBoolean(false)
    private val wakeDelivered = AtomicBoolean(false)
    private val recorderReleased = AtomicBoolean(false)
    @Volatile override var lastWakeWasFinal: Boolean = false
        private set
    private var thread: Thread? = null
    @Volatile private var recorder: AudioRecord? = null
    private val sampleRate = 16000

    override val isRunning: Boolean get() = running.get()

    private fun releaseRecorderOnce(record: AudioRecord?) {
        if (record == null) return
        if (recorderReleased.compareAndSet(false, true)) {
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }

    private fun openAudioRecord(source: Int, minBuffer: Int): AudioRecord? {
        val label = sourceName(source)
        VoiceDiagnostics.record("AudioRecord", "initializing source=$label rate=${sampleRate}Hz minBuf=$minBuffer")
        val candidate = runCatching {
            AudioRecord(
                source,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer * 2, sampleRate) // >= 0.5s buffer for stability on low-end CPUs
            )
        }.onFailure { err ->
            VoiceDiagnostics.record("AudioRecord", "ctor failed source=$label: ${err.javaClass.simpleName}: ${err.message}", isError = true)
        }.getOrNull()
        if (candidate == null || candidate.state != AudioRecord.STATE_INITIALIZED) {
            VoiceDiagnostics.record("AudioRecord", "not initialized source=$label state=${candidate?.state}", isError = true)
            runCatching { candidate?.release() }
            return null
        }
        val started = runCatching {
            candidate.startRecording()
            candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }.onFailure { err ->
            VoiceDiagnostics.record("AudioRecord", "startRecording threw source=$label: ${err.javaClass.simpleName}: ${err.message}", isError = true)
        }.getOrDefault(false)
        if (!started) {
            VoiceDiagnostics.record("AudioRecord", "did not enter RECORDING state source=$label state=${candidate.recordingState}", isError = true)
            runCatching { candidate.stop() }
            runCatching { candidate.release() }
            return null
        }
        VoiceDiagnostics.record("AudioRecord", "started source=$label")
        return candidate
    }

    override fun start(
        onWake: (String) -> Unit,
        onError: (String) -> Unit,
        onReady: () -> Unit
    ) {
        if (running.get()) return
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("RECORD_AUDIO permission required for wake word")
        }
        if (!WakeWordModelProvisioner.isModelDirectoryValid(modelDir)) {
            throw IllegalStateException("Vosk wake-word model is not installed or incomplete")
        }
        running.set(true)
        wakeDelivered.set(false)
        recorderReleased.set(false)
        thread = Thread {
            var model: Model? = null
            var recognizer: Recognizer? = null
            var record: AudioRecord? = null
            var failure: String? = null
            try {
                VoiceDiagnostics.record("Vosk", "loading model from ${modelDir.name}")
                val loadStart = System.currentTimeMillis()
                model = Model(modelDir.absolutePath)
                recognizer = Recognizer(model, sampleRate.toFloat())
                runCatching { recognizer.setWords(false) }
                VoiceDiagnostics.record("Vosk", "model loaded in ${System.currentTimeMillis() - loadStart}ms")
                VoiceDiagnostics.setModelStatus("loaded")

                val minBuffer = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) {
                    failure = "AudioRecord buffer unavailable (code=$minBuffer)"
                    VoiceDiagnostics.record("AudioRecord", failure, isError = true)
                    return@Thread
                }

                // Prefer VOICE_RECOGNITION; fall back to MIC if initialization fails or delivers pure silence.
                val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
                var sourceIndex = 0
                while (sourceIndex < sources.size && record == null) {
                    record = openAudioRecord(sources[sourceIndex], minBuffer)
                    if (record == null) sourceIndex++
                }
                if (record == null) {
                    failure = "AudioRecord could not be initialized on any audio source"
                    VoiceDiagnostics.record("AudioRecord", failure, isError = true)
                    return@Thread
                }
                recorder = record
                var activeSource = sources[sourceIndex]
                VoiceDiagnostics.setEngine("vosk-local", sourceName(activeSource), sampleRate)

                val buffer = ByteArray(maxOf(4096, minBuffer))
                var readyReported = false
                var consecutiveZeroBuffers = 0
                var lastPartialLogAt = 0L
                var lastUiTranscript = ""
                var readCount = 0L

                while (running.get()) {
                    val activeRec = record ?: break
                    val read = activeRec.read(buffer, 0, buffer.size)
                    if (read < 0) {
                        if (running.get()) {
                            failure = "Wake microphone stopped unexpectedly (readCode=$read)"
                            VoiceDiagnostics.record("AudioRecord", failure, isError = true)
                        }
                        break
                    }
                    if (read == 0) continue
                    val aligned = read and 1.inv()
                    if (aligned < 2) continue

                    readCount++
                    val stats = AudioPcmMetrics.analyzePcm16Le(buffer, aligned)
                    val nonZero = stats.maxAbs > 0
                    if (readCount == 1L) {
                        VoiceDiagnostics.record("AudioRecord", "first audio frame received bytes=$aligned maxAbs=${stats.maxAbs}")
                    }
                    if (!readyReported) {
                        readyReported = true
                        VoiceDiagnostics.record("Wake", "vosk wake engine active source=${sourceName(activeSource)}")
                        runCatching { onReady() }
                    }
                    if (readCount % 2L == 1L || nonZero) {
                        VoiceDiagnostics.recordAudioFrame(stats.rmsNormalized, nonZero)
                    }

                    if (!nonZero) {
                        consecutiveZeroBuffers++
                        if (consecutiveZeroBuffers >= ZERO_FRAMES_FALLBACK_THRESHOLD) {
                            if (sourceIndex + 1 < sources.size) {
                                VoiceDiagnostics.record(
                                    "AudioRecord",
                                    "source=${sourceName(activeSource)} delivered $consecutiveZeroBuffers zero buffers; switching to ${sourceName(sources[sourceIndex + 1])}",
                                    isError = true
                                )
                                releaseRecorderOnce(record)
                                record = null
                                recorder = null
                                recorderReleased.set(false)
                                sourceIndex++
                                activeSource = sources[sourceIndex]
                                val fallbackRec = openAudioRecord(activeSource, minBuffer)
                                if (fallbackRec == null) {
                                    failure = "Microphone fallback (${sourceName(activeSource)}) failed to start"
                                    return@Thread
                                }
                                if (!running.get()) {
                                    releaseRecorderOnce(fallbackRec)
                                    return@Thread
                                }
                                record = fallbackRec
                                recorder = fallbackRec
                                consecutiveZeroBuffers = 0
                                VoiceDiagnostics.setEngine("vosk-local", sourceName(activeSource), sampleRate)
                                continue
                            } else if (consecutiveZeroBuffers >= ZERO_FRAMES_ERROR_THRESHOLD) {
                                failure = "Microphone is delivering complete silence. Check Android 12 Mic Access toggle or close apps using the microphone."
                                VoiceDiagnostics.record("AudioRecord", failure, isError = true)
                                return@Thread
                            }
                        }
                    } else {
                        consecutiveZeroBuffers = 0
                    }

                    val isFinal = recognizer.acceptWaveForm(buffer, aligned)
                    val partialOrFinal = if (isFinal) {
                        runCatching { JSONObject(recognizer.result).optString("text") }.getOrDefault("")
                    } else {
                        runCatching { JSONObject(recognizer.partialResult).optString("partial") }.getOrDefault("")
                    }
                    if (partialOrFinal.isNotBlank()) {
                        if (partialOrFinal != lastUiTranscript) {
                            lastUiTranscript = partialOrFinal
                            VoiceDiagnostics.setLastWakeTranscript(partialOrFinal)
                        }
                        val nowMs = System.currentTimeMillis()
                        if (isFinal || nowMs - lastPartialLogAt >= 1_500L) {
                            lastPartialLogAt = nowMs
                            VoiceDiagnostics.record("Vosk", "${if (isFinal) "final" else "partial"} len=${partialOrFinal.length}: \"$partialOrFinal\"")
                        }
                    }
                    if (WakeWordMatcher.matches(partialOrFinal, wakePhrase)) {
                        if (wakeDelivered.compareAndSet(false, true)) {
                            lastWakeWasFinal = isFinal
                            VoiceDiagnostics.record("Wake", "MATCHED (final=$isFinal): \"$partialOrFinal\"")
                            runCatching { onWake(partialOrFinal) }
                        }
                    }
                }
            } catch (e: Throwable) {
                // Catch Throwable so native JNA Errors (UnsatisfiedLinkError, OutOfMemoryError, etc.)
                // are surfaced instead of dying silently on the daemon thread.
                VoiceDiagnostics.record("Vosk", "fatal error: ${e.javaClass.simpleName}: ${e.message}", isError = true)
                VoiceDiagnostics.setModelStatus("error:${e.javaClass.simpleName}")
                failure = "Wake-word model failed to load (${e.javaClass.simpleName})."
            } finally {
                val wasRunning = running.getAndSet(false)
                releaseRecorderOnce(record)
                recorder = null
                runCatching { recognizer?.close() }
                runCatching { model?.close() }
                if (wasRunning && failure != null) {
                    runCatching { onError(failure) }
                }
            }
        }.apply {
            name = "mobiagent-vosk-wake"
            isDaemon = true
            start()
        }
    }

    override fun stop() {
        running.set(false)
        val activeRecorder = recorder
        runCatching { activeRecorder?.stop() }
        val activeThread = thread
        activeThread?.let { t ->
            runCatching { t.join(700) }
            if (t.isAlive) {
                releaseRecorderOnce(activeRecorder)
                runCatching { t.join(300) }
            }
        }
        releaseRecorderOnce(activeRecorder)
        thread = null
        recorder = null
        wakeDelivered.set(false)
    }

    companion object {
        private const val ZERO_FRAMES_FALLBACK_THRESHOLD = 20
        private const val ZERO_FRAMES_ERROR_THRESHOLD = 35

        internal fun sourceName(source: Int): String = when (source) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.MIC -> "MIC"
            else -> "SOURCE_$source"
        }
    }
}
