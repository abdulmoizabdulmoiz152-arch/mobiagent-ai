package com.mobiagent.ai.screen

/** Shared screen-sharing rules: exactly 2/5/10 minutes, default 2 minutes. */
object ScreenSharePolicy {
    const val DEFAULT_DURATION_SEC = 120
    const val WARNING_AT_SEC = 15
    val ALLOWED_DURATIONS: Set<Int> = setOf(120, 300, 600)

    fun normalizeDurationSeconds(seconds: Int): Int =
        if (seconds in ALLOWED_DURATIONS) seconds else DEFAULT_DURATION_SEC

    fun formatRemaining(seconds: Int): String {
        val safe = seconds.coerceAtLeast(0)
        val minutes = safe / 60
        val secs = safe % 60
        return "%d:%02d".format(minutes, secs)
    }

    /**
     * Remaining time after extending an active session from [currentTotalSec] to [newTotalSec].
     * Extension must be to another allowed duration strictly longer than the current total.
     * Returns null when the extension is invalid so callers leave the active timer untouched.
     */
    fun extendedRemainingSec(currentTotalSec: Int, remainingSec: Int, newTotalSec: Int): Int? {
        if (currentTotalSec !in ALLOWED_DURATIONS) return null
        if (newTotalSec !in ALLOWED_DURATIONS) return null
        if (newTotalSec <= currentTotalSec) return null
        val elapsed = currentTotalSec - remainingSec.coerceIn(0, currentTotalSec)
        val remaining = newTotalSec - elapsed
        return remaining.takeIf { it > 0 }
    }
}
