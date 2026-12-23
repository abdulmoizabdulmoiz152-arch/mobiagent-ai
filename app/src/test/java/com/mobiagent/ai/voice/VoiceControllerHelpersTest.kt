package com.mobiagent.ai.voice

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceControllerHelpersTest {
    @Test
    fun speechRecognitionErrorsMapToReadableMessages() {
        assertTrue(
            VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_NO_MATCH)
                .contains("No speech", ignoreCase = true)
        )
        assertTrue(
            VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                .contains("No speech", ignoreCase = true)
        )
        assertTrue(
            VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                .contains("permission", ignoreCase = true)
        )
        assertTrue(
            VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_NETWORK)
                .contains("network", ignoreCase = true)
        )
        assertTrue(
            VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_AUDIO)
                .contains("Audio", ignoreCase = true)
        )
        assertTrue(
            VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
                .contains("busy", ignoreCase = true)
        )
        assertTrue(VoiceController.speechErrorMessage(-999).isNotBlank())
    }

    @Test
    fun transcriptSelectionSkipsEmptyAndWhitespaceResults() {
        assertNull(VoiceController.chooseTranscript(null))
        assertNull(VoiceController.chooseTranscript(emptyList()))
        assertNull(VoiceController.chooseTranscript(listOf("", "   ")))
        assertEquals("hello", VoiceController.chooseTranscript(listOf("", " hello ", "goodbye")))
        assertEquals("only", VoiceController.chooseTranscript(listOf(" only ")))
    }
}
