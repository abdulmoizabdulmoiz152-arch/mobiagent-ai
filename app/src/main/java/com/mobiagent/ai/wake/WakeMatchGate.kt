package com.mobiagent.ai.wake

/**
 * Pure wake-confirmation state machine shared by the Vosk and platform wake engines.
 *
 * A partial transcript that matches the wake phrase is held instead of handing off immediately.
 * Handoff waits for a finalized transcript (which lets an inline command be consumed by the wake
 * engine rather than clipped by reopening the microphone), or for a bounded inactivity timeout.
 * A non-matching final transcript discards a partial candidate so ordinary speech does not
 * trigger a false wake.
 */
class WakeMatchGate(
    private val wakePhrase: String = "hey mobi",
    val confirmationTimeoutMs: Long = 1_500L
) {
    data class WakeDecision(
        val deliver: Boolean = false,
        val transcript: String? = null,
        val isFinal: Boolean = false
    )

    private var pendingPartial: String? = null
    private var pendingUpdatedAtMs: Long = 0L

    val hasPending: Boolean get() = pendingPartial != null

    /**
     * Feed a partial transcript. Returns true when a matching pending candidate was created or
     * its text grew/changed (callers may use this to reschedule a platform confirmation timer).
     */
    fun onPartial(text: String, nowMs: Long): Boolean {
        if (!WakeWordMatcher.matches(text, wakePhrase)) return false
        val wasPending = pendingPartial != null
        val changed = pendingPartial != text
        pendingPartial = text
        // Do not use timestamp 0 as an "unset" sentinel: a candidate detected at uptime 0 is valid.
        if (!wasPending || changed) pendingUpdatedAtMs = nowMs
        return changed
    }

    /**
     * Feed a finalized transcript. A matching final wins; if the final is blank but a matching
     * partial was pending, deliver that pending partial as a non-final wake. A non-blank final
     * that does not match discards the pending candidate to prevent false wake triggers.
     */
    fun onFinal(text: String, nowMs: Long): WakeDecision {
        val pending = pendingPartial
        clear()
        if (WakeWordMatcher.matches(text, wakePhrase)) {
            return WakeDecision(deliver = true, transcript = text, isFinal = true)
        }
        if (text.isBlank() && pending != null && WakeWordMatcher.matches(pending, wakePhrase)) {
            return WakeDecision(deliver = true, transcript = pending, isFinal = false)
        }
        return WakeDecision()
    }

    /** Returns a pending wake once the inactivity timeout has elapsed; otherwise keeps waiting. */
    fun onTimeout(nowMs: Long): WakeDecision {
        val pending = pendingPartial ?: return WakeDecision()
        if (nowMs - pendingUpdatedAtMs < confirmationTimeoutMs) return WakeDecision()
        clear()
        return WakeDecision(deliver = true, transcript = pending, isFinal = false)
    }

    /** Delivers and clears any pending partial (used for a terminal recognizer error/timeout). */
    fun takePending(): WakeDecision? {
        val pending = pendingPartial ?: return null
        clear()
        return WakeDecision(deliver = true, transcript = pending, isFinal = false)
    }

    fun clear() {
        pendingPartial = null
        pendingUpdatedAtMs = 0L
    }
}
