package com.mobiagent.ai.voice

enum class UrduGender { MASCULINE, FEMININE, NEUTRAL }

/**
 * Applies Urdu grammatical gender agreement for the assistant's own first-person speech.
 *
 * Only clauses with a first-person subject marker ("میں", "ہم", "ہوں", "مجھے", ...) are changed.
 * Third-person statements about other people (e.g., "وہ جا رہی ہے") are left untouched so the
 * assistant persona never corrupts grammar about someone else.
 * Covers present habitual/continuous, past transitive, compound verbs and future forms.
 */
class UrduVoiceIdentity(var gender: UrduGender = UrduGender.NEUTRAL) {

    fun transform(text: String): String {
        if (gender == UrduGender.NEUTRAL || !isUrdu(text)) return text
        return splitSentences(text).joinToString("") { sentence ->
            if (!isFirstPerson(sentence)) {
                sentence
            } else {
                when (gender) {
                    UrduGender.MASCULINE -> applyMasculine(sentence)
                    UrduGender.FEMININE -> applyFeminine(sentence)
                    UrduGender.NEUTRAL -> sentence
                }
            }
        }
    }

    private fun splitSentences(text: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in text) {
            current.append(ch)
            if (ch == '۔' || ch == '؟' || ch == '!' || ch == '\n') {
                parts += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts
    }

    private fun isFirstPerson(sentence: String): Boolean {
        val markers = listOf("میں", "ہم", "ہوں", "مجھے", "مجھ", "میری", "ہمارا", "ہماری")
        return markers.any { marker ->
            val pattern = Regex("(?<!\\p{L})$marker(?!\\p{L})")
            pattern.containsMatchIn(sentence) || (marker in listOf("میں", "ہم") && sentence.contains("$marker "))
        }
    }

    private fun applyMasculine(text: String): String {
        var out = text
        val replacements = listOf(
            "رہی ہوں" to "رہا ہوں",
            "رہی تھی" to "رہا تھا",
            "کرتی ہوں" to "کرتا ہوں",
            "سکتی ہوں" to "سکتا ہوں",
            "چاہتی ہوں" to "چاہتا ہوں",
            "بتاتی ہوں" to "بتاتا ہوں",
            "دیتی ہوں" to "دیتا ہوں",
            "لکھتی ہوں" to "لکھتا ہوں",
            "پڑھتی ہوں" to "پڑھتا ہوں",
            "کرتی تھی" to "کرتا تھا",
            "کروں گی" to "کروں گا",
            "جاؤں گی" to "جاؤں گا",
            "دیکھوں گی" to "دیکھوں گا",
            "بتاؤں گی" to "بتاؤں گا",
            "چاہوں گی" to "چاہوں گا",
            "کروں گیں" to "کریں گے",
            "ہوں گی" to "ہوں گا",
            "کر لی ہے" to "کر لیا ہے",
            "کر لی تھی" to "کر لیا تھا",
            "لے لی ہے" to "لے لیا ہے",
            "دیکھ لی ہے" to "دیکھ لیا ہے"
        )
        for ((from, to) in replacements) out = out.replace(from, to)
        // Past transitive with first-person subject: "میں نے یہ کی ہے" -> "میں نے یہ کیا ہے"
        out = Regex("((?:میں|ہم)\\s+نے\\s+[^۔،؟!\\n]{1,60}?)\\s+کی\\s+ہے").replace(out) { m ->
            "${m.groupValues[1]} کیا ہے"
        }
        return out
    }

    private fun applyFeminine(text: String): String {
        var out = text
        val replacements = listOf(
            "رہا ہوں" to "رہی ہوں",
            "رہا تھا" to "رہی تھی",
            "کرتا ہوں" to "کرتی ہوں",
            "سکتا ہوں" to "سکتی ہوں",
            "چاہتا ہوں" to "چاہتی ہوں",
            "بتاتا ہوں" to "بتاتی ہوں",
            "دیتا ہوں" to "دیتی ہوں",
            "لکھتا ہوں" to "لکھتی ہوں",
            "پڑھتا ہوں" to "پڑھتی ہوں",
            "کرتا تھا" to "کرتی تھی",
            "کروں گا" to "کروں گی",
            "جاؤں گا" to "جاؤں گی",
            "دیکھوں گا" to "دیکھوں گی",
            "بتاؤں گا" to "بتاؤں گی",
            "چاہوں گا" to "چاہوں گی",
            "کریں گے" to "کریں گی",
            "ہوں گا" to "ہوں گی",
            "کر لیا ہے" to "کر لی ہے",
            "کر لیا تھا" to "کر لی تھی",
            "لے لیا ہے" to "لے لی ہے",
            "دیکھ لیا ہے" to "دیکھ لی ہے"
        )
        for ((from, to) in replacements) out = out.replace(from, to)
        out = Regex("((?:میں|ہم)\\s+نے\\s+[^۔،؟!\\n]{1,60}?)\\s+کیا\\s+ہے").replace(out) { m ->
            "${m.groupValues[1]} کی ہے"
        }
        return out
    }

    fun isUrdu(text: String): Boolean =
        text.any { c -> c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' }

    /** Apply gender grammar only if text is Urdu; otherwise return as-is. */
    fun transformIfNeeded(text: String): String = if (isUrdu(text)) transform(text) else text

    companion object {
        fun fromPreference(value: String?): UrduVoiceIdentity = UrduVoiceIdentity(
            when (value?.lowercase()) {
                "masculine" -> UrduGender.MASCULINE
                "feminine" -> UrduGender.FEMININE
                else -> UrduGender.NEUTRAL
            }
        )

        /** Stable voice names used when configuring provider speech output. */
        fun voiceNameFor(value: String?): String = when (value?.lowercase()) {
            "masculine" -> "Puck"
            "feminine" -> "Kore"
            else -> "Kore"
        }
    }
}
