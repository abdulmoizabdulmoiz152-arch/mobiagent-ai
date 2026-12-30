package com.mobiagent.ai.wake

/**
 * Pure wake-phrase matching so behaviour is testable without a microphone.
 * Handles the approved wake phrase "Hey Mobi" plus realistic recognizer spellings/phonetics
 * produced by Vosk and Android SpeechRecognizer without triggering on ordinary sentences.
 */
object WakeWordMatcher {
    private val WAKE_PREFIXES = setOf("hey", "hi", "hay", "he")
    private val MOBI_PHONETIC_TOKENS = setOf(
        "mobi", "moby", "mobby", "mobbi", "mobee", "mobie", "mobe",
        "mabi", "mubi", "mobile", "movie", "mody", "moody", "mogi",
        "mopi", "mob", "bobby", "mowbi", "morbi"
    )

    /** Common recognizer spellings for the approved wake phrase "Hey Mobi". */
    private val DEFAULT_ALIASES = listOf(
        "hey mobi", "hi mobi", "hay mobi",
        "hey moby", "hi moby",
        "hey mobby", "hi mobby",
        "hey mobbi", "hi mobbi",
        "hey mobile", "hi mobile",
        "hey movie", "hi movie",
        "hey mabi", "hi mabi",
        "hey mubi", "hi mubi",
        "hey mobee", "hi mobee",
        "hey mobie", "hi mobie",
        "hey mobe", "hi mobe",
        "hey moody", "hi moody",
        "hey bobby", "hi bobby",
        "hey mo be", "hey mo bee", "hey mo bye",
        "hey mo bi", "hi mo bi",
        "hey more be", "hey my be", "hey my bee", "hey my bi",
        "a mobi", "a moby", "ok mobi", "okay mobi",
        "ہے موبی", "ہی موبی", "ہائے موبی", "اے موبی", "موبی"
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

    /** Returns true if tokens contain `<prefix> <mobi-like-token>` (e.g. "hey movie", "hi mobi"). */
    private fun matchesPhoneticPair(tokens: List<String>): Boolean {
        for (i in 0 until tokens.lastIndex) {
            if (tokens[i] in WAKE_PREFIXES && tokens[i + 1] in MOBI_PHONETIC_TOKENS) {
                return true
            }
        }
        return false
    }

    fun matches(transcript: String, wakePhrase: String = "hey mobi"): Boolean {
        val normTranscript = normalize(transcript)
        if (normTranscript.isEmpty()) return false
        val exactMatch = aliasesFor(wakePhrase).any { phrase ->
            normTranscript == phrase ||
                normTranscript.startsWith("$phrase ") ||
                normTranscript.endsWith(" $phrase") ||
                normTranscript.contains(" $phrase ")
        }
        if (exactMatch) return true
        // Phonetic pair fallback catches realistic Vosk/STT near-misses while avoiding plain words like "movie".
        val tokens = normTranscript.split(' ')
        return matchesPhoneticPair(tokens)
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
        if (matched != null) {
            val (phrase, index) = matched
            return normTranscript.substring(index + phrase.length).trim().takeIf { it.isNotEmpty() }
        }
        // Fallback: handle phonetic pair.
        val tokens = normTranscript.split(' ')
        for (i in 0 until tokens.lastIndex) {
            if (tokens[i] in WAKE_PREFIXES && tokens[i + 1] in MOBI_PHONETIC_TOKENS) {
                val tail = tokens.drop(i + 2).joinToString(" ").trim()
                return tail.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }
}
