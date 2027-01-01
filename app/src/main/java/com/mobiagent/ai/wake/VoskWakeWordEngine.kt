package com.mobiagent.ai.wake

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.mobiagent.ai.util.FatalErrors
import com.mobiagent.ai.voice.AudioPcmMetrics
import com.mobiagent.ai.voice.VoiceDiagnostics
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline local wake-word engine backed by Vosk and the openly licensed
 * vosk-model-small-en-us-0.15 model (Apache 2.0).
 *
 * Reliability guarantees:
 * - Non-fatal failures (native/JNA linkage, model load, AudioRecord errors) are surfaced clearly;
 *   fatal JVM errors (OutOfMemoryError, ThreadDeath, other VirtualMachineErrors) are rethrown.
 * - Measures live PCM-16 amplitude and detects dead/all-zero AudioRecord streams (common with
 *   VOICE_RECOGNITION on some Android 12 OEM builds or when the mic privacy toggle is off).
 *   Falls back from VOICE_RECOGNITION -> MIC when silence persists.
 * - Calls onReady() only after real non-zero microphone audio is read.
 * - Holds a partial wake match until a finalized transcript or bounded inactivity timeout so a
 *   handoff does not cut off the first spoken words.
 * - Diagnostics store/log only lengths and fixed wake labels, never ambient transcripts.
 * - Per-recorder single-release guard prevents double-release races across stop() and fallback.
 */
class VoskWakeWordEngine(
    private val context: Context,
    private val wakePhrase: String = "hey mobi",
    private val modelDir: File = WakeWordModelProvisioner.modelDir(context)
) : LocalWakeWordEngine {

    private val running = AtomicBoolean(false)
    private val wakeDelivered = AtomicBoolean(false)
    private val releaseLock = Any()
    private val releasedRecorders: MutableSet<AudioRecord> =
        Collections.newSetFromMap(IdentityHashMap<AudioRecord, Boolean>())
    @Volatile override var lastWakeWasFinal: Boolean = false
        private set
    @Volatile private var thread: Thread? = null
    @Volatile private var recorder: AudioRecord? = null
    private val sampleRate = 16000

    override val isRunning: Boolean get() = running.get()

    private fun releaseRecorderOnce(record: AudioRecord?) {
        if (record == null) return
        val firstRelease = synchronized(releaseLock) { releasedRecorders.add(record) }
        if (!firstRelease) return
        FatalErrors.runCatchingNonFatal { record.stop() }
        FatalErrors.runCatchingNonFatal { record.release() }
    }

    private fun openAudioRecord(source: Int, minBuffer: Int): AudioRecord? {
        val label = sourceName(source)
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            VoiceDiagnostics.record("AudioRecord", "RECORD_AUDIO not granted; cannot initialize source=$label", isError = true)
            return null
        }
        VoiceDiagnostics.record("AudioRecord", "initializing source=$label rate=${sampleRate}Hz minBuf=$minBuffer")
        val candidate = FatalErrors.runCatchingNonFatal {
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
            releaseRecorderOnce(candidate)
            return null
        }
        val started = FatalErrors.runCatchingNonFatal {
            candidate.startRecording()
            candidate.recordingState == AudioRecord.RECORDSTATE_RECORDING
        }.onFailure { err ->
            VoiceDiagnostics.record("AudioRecord", "startRecording threw source=$label: ${err.javaClass.simpleName}: ${err.message}", isError = true)
        }.getOrDefault(false)
        if (!started) {
            VoiceDiagnostics.record("AudioRecord", "did not enter RECORDING state source=$label state=${candidate.recordingState}", isError = true)
            releaseRecorderOnce(candidate)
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
        lastWakeWasFinal = false
        synchronized(releaseLock) { releasedRecorders.clear() }
        thread = Thread {
            var model: Model? = null
            var recognizer: Recognizer? = null
            var record: AudioRecord? = null
            var failure: String? = null
            try {
                VoiceDiagnostics.record("Vosk", "loading model from ${modelDir.name}")
                val loadStart = System.currentTimeMillis()
                val loadedModel = Model(modelDir.absolutePath)
                model = loadedModel
                val rec = Recognizer(loadedModel, sampleRate.toFloat())
                recognizer = rec
                FatalErrors.runCatchingNonFatal { rec.setWords(false) }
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
                val wakeGate = WakeMatchGate(wakePhrase, PENDING_WAKE_TIMEOUT_MS)
                var readyReported = false
                var consecutiveZeroBuffers = 0
                var lastPartialLogAt = 0L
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
                    if (nonZero) {
                        consecutiveZeroBuffers = 0
                        if (!readyReported) {
                            readyReported = true
                            VoiceDiagnostics.record("Wake", "vosk wake engine active source=${sourceName(activeSource)}")
                            FatalErrors.runCatchingNonFatal { onReady() }
                        }
                    } else {
                        consecutiveZeroBuffers++
                    }
                    // Record every frame (including silence) so the displayed frame counter and RMS are accurate.
                    VoiceDiagnostics.recordAudioFrame(stats.rmsNormalized, nonZero)

                    if (!nonZero && consecutiveZeroBuffers >= ZERO_FRAMES_FALLBACK_THRESHOLD) {
                        if (sourceIndex + 1 < sources.size) {
                            VoiceDiagnostics.record(
                                "AudioRecord",
                                "source=${sourceName(activeSource)} delivered $consecutiveZeroBuffers zero buffers; switching to ${sourceName(sources[sourceIndex + 1])}",
                                isError = true
                            )
                            val oldRecorder = record
                            releaseRecorderOnce(oldRecorder)
                            if (recorder === oldRecorder) recorder = null
                            record = null
                            sourceIndex++
                            activeSource = sources[sourceIndex]
                            wakeGate.clear()
                            val fallbackRec = openAudioRecord(activeSource, minBuffer)
                            if (fallbackRec == null) {
                                failure = "Microphone fallback (${sourceName(activeSource)}) failed to start"
                                VoiceDiagnostics.record("AudioRecord", failure, isError = true)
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

                    val isFinal = rec.acceptWaveForm(buffer, aligned)
                    val text = if (isFinal) {
                        FatalErrors.runCatchingNonFatal {
                            JSONObject(rec.result).optString("text")
                        }.getOrDefault("")
                    } else {
                        FatalErrors.runCatchingNonFatal {
                            JSONObject(rec.partialResult).optString("partial")
                        }.getOrDefault("")
                    }
                    val nowMs = SystemClock.uptimeMillis()
                    var decision: WakeMatchGate.WakeDecision? = null
                    if (isFinal) {
                        if (text.isNotBlank()) {
                            VoiceDiagnostics.record("Vosk", "final len=${text.length}")
                        }
                        decision = wakeGate.onFinal(text, nowMs)
                    } else {
                        if (text.isNotBlank() && nowMs - lastPartialLogAt >= 1_500L) {
                            lastPartialLogAt = nowMs
                            VoiceDiagnostics.record("Vosk", "partial len=${text.length}")
                        }
                        wakeGate.onPartial(text, nowMs)
                        val timeoutDecision = wakeGate.onTimeout(nowMs)
                        if (timeoutDecision.deliver) decision = timeoutDecision
                    }
                    if (decision?.deliver == true) {
                        if (wakeDelivered.compareAndSet(false, true)) {
                            val transcript = decision.transcript.orEmpty()
                            lastWakeWasFinal = decision.isFinal
                            VoiceDiagnostics.setWakeDetected(decision.isFinal)
                            VoiceDiagnostics.record(
                                "Wake",
                                "MATCHED (final=${decision.isFinal}, len=${transcript.length})"
                            )
                            FatalErrors.runCatchingNonFatal { onWake(transcript) }
                            break
                        }
                    }
                }
            } catch (e: Throwable) {
                FatalErrors.rethrowIfFatal(e)
                VoiceDiagnostics.record("Vosk", "error: ${e.javaClass.simpleName}: ${e.message}", isError = true)
                VoiceDiagnostics.setModelStatus("error:${e.javaClass.simpleName}")
                failure = "Wake-word engine failed (${e.javaClass.simpleName})."
            } finally {
                val wasRunning = running.getAndSet(false)
                releaseRecorderOnce(record)
                if (recorder === record) recorder = null
                FatalErrors.runCatchingNonFatal { recognizer?.close() }
                FatalErrors.runCatchingNonFatal { model?.close() }
                if (wasRunning) {
                    failure?.let { message ->
                        FatalErrors.runCatchingNonFatal { onError(message) }
                    }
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
        if (activeRecorder != null) {
            // Stop the recorder before joining so a blocked read() returns immediately.
            FatalErrors.runCatchingNonFatal { activeRecorder.stop() }
        }
        val activeThread = thread
        if (activeThread != null && activeThread !== Thread.currentThread()) {
            try {
                activeThread.join(700)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (activeThread.isAlive) {
                releaseRecorderOnce(activeRecorder)
                try {
                    activeThread.join(400)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        releaseRecorderOnce(activeRecorder)
        thread = null
        if (recorder === activeRecorder) recorder = null
        wakeDelivered.set(false)
    }

    companion object {
        private const val ZERO_FRAMES_FALLBACK_THRESHOLD = 20
        private const val ZERO_FRAMES_ERROR_THRESHOLD = 35
        internal const val PENDING_WAKE_TIMEOUT_MS = 1_500L

        internal fun sourceName(source: Int): String = when (source) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
            MediaRecorder.AudioSource.MIC -> "MIC"
            else -> "SOURCE_$source"
        }
    }
}
