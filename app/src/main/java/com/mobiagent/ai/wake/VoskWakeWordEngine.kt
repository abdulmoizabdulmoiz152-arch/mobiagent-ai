package com.mobiagent.ai.wake

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline local wake-word engine backed by Vosk and the openly licensed
 * vosk-model-small-en-us-0.15 model (Apache 2.0). The model is provisioned explicitly
 * by the user via WakeWordModelProvisioner and verified before loading.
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
                model = Model(modelDir.absolutePath)
                recognizer = Recognizer(model, sampleRate.toFloat())
                val minBuffer = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuffer <= 0) {
                    failure = "AudioRecord buffer unavailable"
                    return@Thread
                }
                // Prefer VOICE_RECOGNITION; fall back to MIC if the device rejects it.
                for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
                    val candidate = runCatching {
                        AudioRecord(
                            source,
                            sampleRate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            minBuffer * 2
                        )
                    }.getOrNull()
                    if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                        record = candidate
                        break
                    }
                    runCatching { candidate?.release() }
                }
                if (record == null) {
                    failure = "AudioRecord could not be initialized"
                    return@Thread
                }
                recorder = record
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    failure = "AudioRecord did not start recording"
                    return@Thread
                }
                android.util.Log.i("MobiVoice", "Vosk model loaded; wake microphone active")
                runCatching { onReady() }
                val buffer = ByteArray(maxOf(4096, minBuffer))
                while (running.get()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read < 0) {
                        if (running.get()) {
                            failure = "Wake microphone stopped unexpectedly"
                        }
                        break
                    }
                    if (read == 0) continue
                    val isFinal = recognizer.acceptWaveForm(buffer, read)
                    val partialOrFinal = if (isFinal) {
                        runCatching { JSONObject(recognizer.result).optString("text") }.getOrDefault("")
                    } else {
                        runCatching { JSONObject(recognizer.partialResult).optString("partial") }.getOrDefault("")
                    }
                    if (WakeWordMatcher.matches(partialOrFinal, wakePhrase)) {
                        if (wakeDelivered.compareAndSet(false, true)) {
                            lastWakeWasFinal = isFinal
                            runCatching { onWake(partialOrFinal) }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MobiVoice", "Vosk wake engine error: ${e.javaClass.simpleName}: ${e.message}", e)
                failure = "Wake-word model could not be loaded (${e.javaClass.simpleName}). Re-download it in Settings."
            } finally {
                val wasRunning = running.getAndSet(false)
                if (wasRunning && failure != null) {
                    runCatching { onError(failure) }
                }
                releaseRecorderOnce(record)
                recorder = null
                runCatching { recognizer?.close() }
                runCatching { model?.close() }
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
                // Force-unblock read() on devices where stop() alone does not wake the thread.
                releaseRecorderOnce(activeRecorder)
                runCatching { t.join(300) }
            }
        }
        releaseRecorderOnce(activeRecorder)
        thread = null
        recorder = null
        wakeDelivered.set(false)
    }
}
