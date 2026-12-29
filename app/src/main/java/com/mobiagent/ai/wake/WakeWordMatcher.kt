package com.mobiagent.ai.wake

/** Pure wake-phrase matching so behaviour is testable without a microphone. */
object WakeWordMatcher {
    fun normalize(text: String): String = text.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun matches(transcript: String, wakePhrase: String = "hey mobi"): Boolean {
        val normTranscript = normalize(transcript)
        val normPhrase = normalize(wakePhrase)
        if (normPhrase.isEmpty() || normTranscript.isEmpty()) return false
        return normTranscript == normPhrase ||
            normTranscript.startsWith("$normPhrase ") ||
            normTranscript.contains(" $normPhrase ")
    }

    /** Returns text spoken after the wake phrase, if any (e.g., "hey mobi open chrome" -> "open chrome"). */
    fun commandAfterWake(transcript: String, wakePhrase: String = "hey mobi"): String? {
        val normTranscript = normalize(transcript)
        val normPhrase = normalize(wakePhrase)
        val index = normTranscript.indexOf(normPhrase)
        if (index < 0) return null
        return normTranscript.substring(index + normPhrase.length).trim().takeIf { it.isNotEmpty() }
    }
}
