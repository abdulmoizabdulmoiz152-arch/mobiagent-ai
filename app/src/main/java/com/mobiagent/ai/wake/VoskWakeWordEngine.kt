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
import java.io.FileOutputStream
import java.util.zip.ZipInputStream

class VoskWakeWordEngine(
    private val context: Context,
    private val wakePhrase: String = "hey mobi",
    private val modelAssetDir: String = "vosk-model-small-en-us-0.15"
) : LocalWakeWordEngine {

    @Volatile
    private var running = false
    private var thread: Thread? = null

    override val isRunning: Boolean get() = running

    private val sampleRate = 16000

    override fun start(onWake: (String) -> Unit) {
        if (running) return
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("RECORD_AUDIO permission required for wake word")
        }
        running = true
        thread = Thread {
            runLoop(onWake)
        }.apply { isDaemon = true; start() }
    }

    override fun stop() {
        running = false
        thread?.join(1000)
        thread = null
    }

    private fun runLoop(onWake: (String) -> Unit) {
        val modelDir = ensureModel()
        val model = try {
            Model(modelDir.absolutePath)
        } catch (e: Exception) {
            running = false
            return
        }
        val recognizer = Recognizer(model, sampleRate.toFloat())
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuffer * 2
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            running = false
            recorder.release()
            model.close()
            return
        }
        recorder.startRecording()
        val buffer = ShortArray(minBuffer)
        try {
            while (running) {
                val read = recorder.read(buffer, 0, buffer.size)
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
                    val accepted = recognizer.acceptWaveForm(bytes, bytes.size)
                    val text = if (accepted) {
                        JSONObject(recognizer.result).optString("text")
                    } else {
                        JSONObject(recognizer.partialResult).optString("partial")
                    }
                    if (text.isNotBlank() && text.lowercase().contains(wakePhrase.lowercase())) {
                        onWake(text)
                        recognizer.reset()
                        Thread.sleep(500)
                    }
                }
            }
        } catch (e: Exception) {
            // Surface via state machine elsewhere; keep loop safe.
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
            runCatching { recognizer.close() }
            runCatching { model.close() }
            running = false
        }
    }

    private fun ensureModel(): File {
        val target = File(context.filesDir, modelAssetDir)
        if (target.exists() && target.isDirectory && target.list()?.isNotEmpty() == true) {
            return target
        }
        // Extract from assets if present.
        target.mkdirs()
        val assetManager = context.assets
        val assetPath = modelAssetDir + ".zip"
        runCatching {
            assetManager.open(assetPath).use { input ->
                ZipInputStream(input).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        val outFile = File(target, entry.name)
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { out -> zip.copyTo(out) }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            }
        }
        return target
    }
}