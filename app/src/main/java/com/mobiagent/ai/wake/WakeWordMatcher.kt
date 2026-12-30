package com.mobiagent.ai.wake

/** Pure wake-phrase matching so behaviour is testable without a microphone. */
object WakeWordMatcher {
    /** Common recognizer spellings for the approved wake phrase "Hey Mobi". */
    private val DEFAULT_ALIASES = listOf(
        "hey mobi", "hi mobi",
        "hey moby", "hi moby",
        "hey mobby", "hi mobby",
        "hey mobbi", "hi mobbi",
        "hey mobile", "hi mobile",
        "hey mabi", "hi mabi",
        "hey mobee", "hi mobee",
        "hey mo be", "hey mo bee", "hey mo bye",
        "hey mo bi", "hi mo bi"
    )

    fun normalize(text: String): String = text.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun aliasesFor(wakePhrase: String): List<String> {
        val normalized = normalize(wakePhrase)
        if (normalized.isBlank()) return emptyList()
        return (listOf(normalized) + DEFAULT_ALIASES).distinct()
    }

    fun matches(transcript: String, wakePhrase: String = "hey mobi"): Boolean {
        val normTranscript = normalize(transcript)
        if (normTranscript.isEmpty()) return false
        return aliasesFor(wakePhrase).any { phrase ->
            normTranscript == phrase ||
                normTranscript.startsWith("$phrase ") ||
                normTranscript.endsWith(" $phrase") ||
                normTranscript.contains(" $phrase ")
        }
    }

    /** Returns text spoken after the wake phrase, if any (e.g., "hey mobi open chrome" -> "open chrome"). */
    fun commandAfterWake(transcript: String, wakePhrase: String = "hey mobi"): String? {
        val normTranscript = normalize(transcript)
        if (normTranscript.isEmpty()) return null
        val matched = aliasesFor(wakePhrase)
            .mapNotNull { phrase ->
                val regex = Regex("""(?:^|\s)${Regex.escape(phrase)}(?:\s|$)""")
                val match = regex.find(normTranscript) ?: return@mapNotNull null
                val startIdx = normTranscript.indexOf(phrase, match.range.first)
                if (startIdx >= 0) phrase to startIdx else null
            }
            .minByOrNull { it.second }
            ?: return null
        val (phrase, index) = matched
        return normTranscript.substring(index + phrase.length).trim().takeIf { it.isNotEmpty() }
    }
}
