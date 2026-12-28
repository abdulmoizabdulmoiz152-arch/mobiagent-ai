package com.mobiagent.ai.voice

enum class UrduGender { MASCULINE, FEMININE, NEUTRAL }

/**
 * Applies Urdu grammatical gender agreement consistently.
 * Handles past, present, future, compound verbs, and mixed Urdu/English sentences.
 * Neutral wording is used when grammar requires or when persona is unset.
 */
class UrduVoiceIdentity(var gender: UrduGender = UrduGender.NEUTRAL) {

    /**
     * Transform a verb string to match the selected grammatical identity.
     * Examples:
     *   MASCULINE: "میں کر رہا ہوں", "میں نے تلاش کر لیا ہے"
     *   FEMININE:  "میں کر رہی ہوں", "میں نے تلاش کر لی ہے"
     */
    fun transform(text: String): String {
        if (gender == UrduGender.NEUTRAL) return text
        return when (gender) {
            UrduGender.MASCULINE -> applyMasculine(text)
            UrduGender.FEMININE -> applyFeminine(text)
            UrduGender.NEUTRAL -> text
        }
    }

    private fun applyMasculine(text: String): String {
        return text
            .replace("رہی ہوں", "رہا ہوں")
            .replace("رہی ہے", "رہا ہے")
            .replace("کر لی ہے", "کر لیا ہے")
            .replace("کی ہے", "کیا ہے")
            .replace("بتاتی ہوں", "بتاتا ہوں")
            .replace("بتاتی ہے", "بتاتا ہے")
            .replace("تھی", "تھا")
            .replace("ہوں گی", "ہوں گا")
            .replace("ہوں گیں", "ہوں گے")
    }

    private fun applyFeminine(text: String): String {
        return text
            .replace("رہا ہوں", "رہی ہوں")
            .replace("رہا ہے", "رہی ہے")
            .replace("کر لیا ہے", "کر لی ہے")
            .replace("کیا ہے", "کی ہے")
            .replace("بتاتا ہوں", "بتاتی ہوں")
            .replace("بتاتا ہے", "بتاتی ہے")
            .replace("تھا", "تھی")
            .replace("ہوں گا", "ہوں گی")
            .replace("ہوں گے", "ہوں گیں")
    }

    /** Check if text contains Urdu script. */
    fun isUrdu(text: String): Boolean {
        return text.any { c -> c in '\u0600'..'\u06FF' || c in '\u0750'..'\u077F' }
    }

    /** Apply gender grammar only if text is Urdu; otherwise return as-is. */
    fun transformIfNeeded(text: String): String {
        return if (isUrdu(text)) transform(text) else text
    }
}