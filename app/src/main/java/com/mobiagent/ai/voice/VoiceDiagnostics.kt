package com.mobiagent.ai.voice

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

data class VoiceDiagnosticEvent(
    val timestampMs: Long,
    val stage: String,
    val message: String
) {
    fun format(): String {
        val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        return "${fmt.format(Date(timestampMs))} [$stage] $message"
    }
}

data class VoiceDiagnosticSnapshot(
    val engineMode: String = "none",
    val modelStatus: String = "unknown",
    val audioSource: String = "none",
    val sampleRate: Int = 0,
    val framesRead: Long = 0L,
    val nonZeroFrames: Long = 0L,
    val lastRms: Float = 0f,
    val lastWakeTranscript: String = "",
    val lastError: String = "",
    val events: List<VoiceDiagnosticEvent> = emptyList()
) {
    fun summaryReport(): String = buildString {
        appendLine("Engine: $engineMode | Model: $modelStatus")
        appendLine("AudioSource: $audioSource | Rate: ${if (sampleRate > 0) "${sampleRate}Hz" else "n/a"}")
        appendLine("Frames: $framesRead total, $nonZeroFrames non-zero | RMS: ${"%.3f".format(Locale.US, lastRms)}")
        if (lastWakeTranscript.isNotBlank()) appendLine("Last wake event: $lastWakeTranscript")
        if (lastError.isNotBlank()) appendLine("Last error: $lastError")
        if (events.isNotEmpty()) {
            appendLine("--- Recent voice events ---")
            events.takeLast(20).forEach { appendLine(it.format()) }
        }
    }.trimEnd()
}

/**
 * Privacy-safe, bounded in-memory voice diagnostics.
 * Never records API keys, raw PCM audio, chat message bodies, or contact details.
 */
object VoiceDiagnostics {
    private const val TAG = "MobiVoice"
    private const val MAX_EVENTS = 40

    private val _snapshot = MutableStateFlow(VoiceDiagnosticSnapshot())
    val snapshot: StateFlow<VoiceDiagnosticSnapshot> = _snapshot.asStateFlow()

    fun record(stage: String, message: String, isError: Boolean = false) {
        val clean = message.take(240)
        if (isError) Log.e(TAG, "[$stage] $clean") else Log.i(TAG, "[$stage] $clean")
        val event = VoiceDiagnosticEvent(System.currentTimeMillis(), stage, clean)
        _snapshot.update { current ->
            val updated = (current.events + event).takeLast(MAX_EVENTS)
            current.copy(
                events = updated,
                lastError = if (isError) "$stage: $clean" else current.lastError
            )
        }
    }

    fun setModelStatus(status: String) {
        _snapshot.update { it.copy(modelStatus = status) }
    }

    fun setEngine(mode: String, audioSource: String = "none", sampleRate: Int = 0) {
        _snapshot.update {
            it.copy(
                engineMode = mode,
                audioSource = audioSource,
                sampleRate = sampleRate,
                framesRead = 0L,
                nonZeroFrames = 0L,
                lastRms = 0f
            )
        }
    }

    fun recordAudioFrame(rms: Float, nonZero: Boolean) {
        _snapshot.update {
            it.copy(
                framesRead = it.framesRead + 1L,
                nonZeroFrames = it.nonZeroFrames + (if (nonZero) 1L else 0L),
                lastRms = rms
            )
        }
    }

    /**
     * Stores only a fixed wake-event label. Ambient speech and the rest of the utterance are
     * deliberately never stored or logged; the wake phrase being recognized is already public
     * to the owner and the assistant UI.
     */
    fun setWakeDetected(isFinal: Boolean) {
        val label = if (isFinal) "wake phrase matched (final)" else "wake phrase matched (pending confirmation)"
        _snapshot.update { it.copy(lastWakeTranscript = label) }
    }

    fun clearError() {
        _snapshot.update { it.copy(lastError = "") }
    }

    fun clear() {
        _snapshot.value = VoiceDiagnosticSnapshot()
    }
}

/** Pure PCM-16 little-endian amplitude metrics, unit-testable without hardware. */
object AudioPcmMetrics {
    data class Stats(val rmsNormalized: Float, val maxAbs: Int, val sampleCount: Int)

    fun analyzePcm16Le(buffer: ByteArray, byteLength: Int): Stats {
        val aligned = (byteLength.coerceAtLeast(0).coerceAtMost(buffer.size)) and 1.inv()
        if (aligned < 2) return Stats(0f, 0, 0)
        var sumSq = 0.0
        var maxAbs = 0
        var samples = 0
        var i = 0
        while (i < aligned) {
            val lo = buffer[i].toInt() and 0xFF
            val hi = buffer[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val absVal = abs(sample)
            if (absVal > maxAbs) maxAbs = absVal
            val norm = sample / 32768.0
            sumSq += norm * norm
            samples++
            i += 2
        }
        val rms = if (samples > 0) sqrt(sumSq / samples).toFloat() else 0f
        return Stats(rms, maxAbs, samples)
    }
}
