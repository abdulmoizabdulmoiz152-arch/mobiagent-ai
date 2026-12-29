package com.mobiagent.ai.audio

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

class AudioCapturePipeline(
    private val context: Context,
    private val sampleRate: Int = 16000,
    private val onAudio: (ByteArray) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var recorder: AudioRecord? = null
    private var thread: Thread? = null

    val isRunning: Boolean get() = running.get()

    fun start(): Boolean {
        if (running.get()) return true
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) return false
        val r = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuffer * 2
            )
        } catch (e: Throwable) {
            android.util.Log.e("AudioCapture", "AudioRecord init failed: ${e.javaClass.simpleName}: ${e.message}", e)
            return false
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            return false
        }
        recorder = r
        running.set(true)
        try {
            r.startRecording()
        } catch (e: Throwable) {
            android.util.Log.e("AudioCapture", "startRecording failed", e)
            running.set(false)
            r.release()
            recorder = null
            return false
        }
        thread = Thread {
            val buffer = ShortArray(minBuffer)
            while (running.get()) {
                val read = r.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val bytes = ByteArray(read * 2)
                    var i = 0
                    var j = 0
                    while (i < read) {
                        val s = buffer[i].toInt()
                        bytes[j] = (s and 0xFF).toByte()
                        bytes[j + 1] = ((s shr 8) and 0xFF).toByte()
                        i++
                        j += 2
                    }
                    onAudio(bytes)
                }
            }
        }.apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        running.set(false)
        thread?.join(500)
        thread = null
        runCatching { recorder?.stop() }
        recorder?.release()
        recorder = null
    }
}