package com.mobiagent.ai.accessibility

/** Pure, unit-testable matching rules for WhatsApp accessibility chat search and send verification. */
object ChatTitleMatcher {
    private val HONORIFICS = setOf(
        "mr", "mrs", "ms", "dr", "engr", "bhai", "jan", "ji", "sir", "madam", "hafiz", "mufti", "qari"
    )
    private val NON_CHAT_LABELS = setOf(
        "search", "chats", "chat", "whatsapp", "new chat", "archived", "unread", "calls",
        "updates", "communities", "settings", "you", "online", "typing"
    )

    fun normalize(raw: String): String = raw
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun significantTokens(normalized: String): List<String> =
        normalized.split(' ').filter { it.isNotBlank() && it !in HONORIFICS }

    /** True when [title] plausibly names the chat the owner asked for, without guessing among rows. */
    fun matches(query: String, title: String): Boolean {
        val q = normalize(query)
        val t = normalize(title)
        if (q.isEmpty() || t.isEmpty()) return false
        if (q.length > 100 || t.length > 100) return false
        val qTokens = significantTokens(q).ifEmpty { q.split(' ') }
        val tTokens = significantTokens(t).ifEmpty { t.split(' ') }
        if (t == q) return true
        if (tTokens.joinToString(" ") == qTokens.joinToString(" ")) return true
        // Prefix on a word boundary: "Ali" matches "Ali Raza", but not "Alina".
        if (tTokens.size >= qTokens.size && tTokens.take(qTokens.size) == qTokens) return true
        // All significant query tokens appear as exact title tokens (order-independent).
        if (qTokens.all { qt -> tTokens.any { it == qt } }) return true
        return false
    }

    /**
     * Rejects obvious WhatsApp chrome, timestamps, counts and message preview lines as chat titles.
     * An exact match to the typed query is only accepted when the caller has a chat-row id hint;
     * otherwise it may be the echoed search box text rather than a result row.
     */
    fun isLikelyChatTitle(text: String, query: String, titleHint: Boolean = false): Boolean {
        val raw = text.trim()
        if (raw.isEmpty() || raw.length > 60 || raw.contains('\n') || raw.contains('\r')) return false
        val norm = normalize(raw)
        if (norm.isEmpty()) return false
        if (norm == normalize(query)) return titleHint
        if (norm in NON_CHAT_LABELS) return false
        if (norm.startsWith("ask meta ai") || norm.contains("type a message")) return false
        if (norm.startsWith("search")) return false
        if (raw.matches(Regex("^\\d{1,2}:\\d{2}(\\s*[APap][Mm])?$"))) return false
        if (raw.matches(Regex("^\\d+$"))) return false
        if (norm == "today" || norm == "yesterday" || norm.startsWith("typing")) return false
        // Message previews often carry "You: ..." or "<contact>: ..." text.
        if (raw.contains(": ")) {
            val prefix = normalize(raw.substringBefore(": "))
            if (prefix == "you" || prefix == normalize(query) || significantTokens(prefix).isEmpty()) return false
        }
        return true
    }
}

/** Pure send-verification helpers: input must clear and a new outgoing message must appear. */
object OutgoingMessageVerifier {
    fun normalize(raw: String): String = raw
        .replace(Regex("\\s+"), " ")
        .trim()
        .lowercase()

    /** Exact after whitespace/case normalization, plus a small allowance for UI suffixes. */
    fun matchesOutgoingText(expected: String, actual: String): Boolean {
        val e = normalize(expected)
        val a = normalize(actual)
        if (e.isEmpty() || a.isEmpty()) return false
        if (a == e) return true
        if (a.startsWith(e) && a.length - e.length <= 16) return true
        if (a.contains(e) && a.length - e.length <= 16) return true
        return false
    }

    fun countVisibleMatches(visibleTexts: List<String>, expected: String): Int =
        visibleTexts.count { matchesOutgoingText(expected, it) }

    fun inputFieldCleared(inputText: String): Boolean = inputText.trim().isEmpty()

    /**
     * Verifies a send: the composer no longer contains the draft and at least one additional
     * matching message is visible compared with the pre-send history snapshot. Requiring the
     * count to increase prevents an older identical message from producing a false success.
     */
    fun verify(
        inputCleared: Boolean,
        expectedText: String,
        visibleTextsBefore: List<String>,
        visibleTextsAfter: List<String>
    ): Boolean = verifyWithBaseline(
        inputCleared = inputCleared,
        expectedText = expectedText,
        baselineCount = countVisibleMatches(visibleTextsBefore, expectedText),
        visibleTextsAfter = visibleTextsAfter
    )

    fun verifyWithBaseline(
        inputCleared: Boolean,
        expectedText: String,
        baselineCount: Int,
        visibleTextsAfter: List<String>
    ): Boolean {
        if (!inputCleared || normalize(expectedText).isEmpty()) return false
        val after = countVisibleMatches(visibleTextsAfter, expectedText)
        return after > baselineCount.coerceAtLeast(0)
    }
}
