package com.mobiagent.ai.voice

enum class UrduGender { MASCULINE, FEMININE, NEUTRAL }

class UrduVoiceIdentity(var gender: UrduGender = UrduGender.NEUTRAL) {
    fun grammarSuffix(verb: String): String = when (gender) {
        UrduGender.MASCULINE -> verb.replace("رہی", "رہا")
        UrduGender.FEMININE -> verb.replace("رہا", "رہی")
        UrduGender.NEUTRAL -> verb
    }
}