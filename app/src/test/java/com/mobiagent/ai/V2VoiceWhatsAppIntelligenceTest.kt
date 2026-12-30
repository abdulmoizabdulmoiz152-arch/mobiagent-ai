package com.mobiagent.ai

import com.mobiagent.ai.agent.AgentPrompt
import com.mobiagent.ai.contacts.ContactEntry
import com.mobiagent.ai.contacts.ContactLookupResult
import com.mobiagent.ai.contacts.ContactMatcher
import com.mobiagent.ai.data.PreferencesStore
import com.mobiagent.ai.voice.AudioPcmMetrics
import com.mobiagent.ai.wake.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V2VoiceWhatsAppIntelligenceTest {

    @Test
    fun wakeMatcherHandlesPhoneticNearMissesWithoutOrdinaryWordFalsePositives() {
        // Real Vosk/STT near-misses for "Hey Mobi"
        assertTrue(WakeWordMatcher.matches("hey movie"))
        assertTrue(WakeWordMatcher.matches("hi movie"))
        assertTrue(WakeWordMatcher.matches("hey bobby"))
        assertTrue(WakeWordMatcher.matches("hay mobi"))
        assertTrue(WakeWordMatcher.matches("hey moody"))
        assertTrue(WakeWordMatcher.matches("hey mobi open whatsapp"))
        assertTrue(WakeWordMatcher.matches("ہے موبی"))
        assertTrue(WakeWordMatcher.matches("ہی موبی"))
        assertTrue(WakeWordMatcher.matches("okay hey movie open whatsapp"))
        assertEquals("open whatsapp", WakeWordMatcher.commandAfterWake("okay hey movie open whatsapp"))
        assertEquals("کیا حال ہے", WakeWordMatcher.commandAfterWake("Hey Mobi, کیا حال ہے؟"))

        // Must NOT trigger on ordinary sentences!
        assertFalse(WakeWordMatcher.matches("I watched a movie yesterday"))
        assertFalse(WakeWordMatcher.matches("hey maybe we should go"))
        assertFalse(WakeWordMatcher.matches("mobile phone settings"))
        assertFalse(WakeWordMatcher.matches("good morning"))
        assertNull(WakeWordMatcher.commandAfterWake("I watched a movie"))
    }

    @Test
    fun pcmMetricsDistinguishDigitalSilenceFromSpeech() {
        val silence = ByteArray(1024)
        val silentStats = AudioPcmMetrics.analyzePcm16Le(silence, silence.size)
        assertEquals(0, silentStats.maxAbs)
        assertEquals(0f, silentStats.rmsNormalized, 0.0001f)
        assertEquals(512, silentStats.sampleCount)

        // Odd byte count must safely align down.
        val oddStats = AudioPcmMetrics.analyzePcm16Le(silence, 1023)
        assertEquals(511, oddStats.sampleCount)

        // Construct PCM-16 little-endian wave with amplitude 10000.
        val loud = ByteArray(4)
        val sample = 10000
        loud[0] = (sample and 0xFF).toByte()
        loud[1] = ((sample shr 8) and 0xFF).toByte()
        loud[2] = ((-sample) and 0xFF).toByte()
        loud[3] = (((-sample) shr 8) and 0xFF).toByte()
        val loudStats = AudioPcmMetrics.analyzePcm16Le(loud, loud.size)
        assertEquals(10000, loudStats.maxAbs)
        assertTrue(loudStats.rmsNormalized > 0.2f)
    }

    @Test
    fun contactMatcherHandlesExactFuzzyAmbiguousUrduAndHonorifics() {
        val contacts = listOf(
            ContactEntry("Mukarram Bhai", "+923001112233", "+923001112233"),
            ContactEntry("Mukarram", "03001112233", "03001112233"), // duplicate same last 10 digits
            ContactEntry("Ali Raza", "+923004445566", "+923004445566"),
            ContactEntry("Ali Hassan", "+923007778899", "+923007778899"),
            ContactEntry("مکرم احمد", "+923219998877", "+923219998877")
        )

        // Exact + dedupe by last 10 digits
        val single = ContactMatcher.match("Mukarram", contacts)
        assertTrue(single is ContactLookupResult.SingleMatch)
        assertEquals("+923001112233", (single as ContactLookupResult.SingleMatch).contact.normalizedPhone)

        // Single-char spelling variation ("Mukaram")
        val fuzzy = ContactMatcher.match("Mukaram", contacts)
        assertTrue(fuzzy is ContactLookupResult.SingleMatch)
        assertEquals("+923001112233", (fuzzy as ContactLookupResult.SingleMatch).contact.normalizedPhone)

        // Multiple matches ("Ali") MUST NOT guess!
        val multi = ContactMatcher.match("Ali", contacts)
        assertTrue(multi is ContactLookupResult.MultipleMatches)
        assertEquals(2, (multi as ContactLookupResult.MultipleMatches).candidates.size)

        // Urdu script match
        val urdu = ContactMatcher.match("مکرم", contacts)
        assertTrue(urdu is ContactLookupResult.SingleMatch)
        assertEquals("+923219998877", (urdu as ContactLookupResult.SingleMatch).contact.normalizedPhone)

        // Unknown contact
        assertTrue(ContactMatcher.match("Zeeshan", contacts) is ContactLookupResult.NotFound)
    }

    @Test
    fun wakeEngineModeNormalizesSafely() {
        assertEquals("auto", PreferencesStore.normalizeWakeEngineMode(null))
        assertEquals("auto", PreferencesStore.normalizeWakeEngineMode("unknown"))
        assertEquals("vosk", PreferencesStore.normalizeWakeEngineMode("VOSK"))
        assertEquals("platform", PreferencesStore.normalizeWakeEngineMode("Platform"))
    }

    @Test
    fun plannerPromptCoversContactNameWhatsAppWorkflow() {
        val prompt = AgentPrompt.SYSTEM_INSTRUCTION
        assertTrue(prompt.contains("whatsapp_prepare_message"))
        assertTrue(prompt.contains("lookup_contact"))
        assertTrue(prompt.contains("NEVER invent a phone number"))
        assertTrue(prompt.contains("clarifyingQuestion"))
    }
}
