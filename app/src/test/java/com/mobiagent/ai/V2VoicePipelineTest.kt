package com.mobiagent.ai

import android.speech.SpeechRecognizer
import com.mobiagent.ai.assistant.AssistantState
import com.mobiagent.ai.assistant.AssistantStateMachine
import com.mobiagent.ai.assistant.AssistantStateStore
import com.mobiagent.ai.session.ConversationSessionManager
import com.mobiagent.ai.wake.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V2VoicePipelineTest {

    @Test
    fun wakeWordAcceptsOwnerAndRecognizerSpellings() {
        assertTrue(WakeWordMatcher.matches("Hey Mobi"))
        assertTrue(WakeWordMatcher.matches("Hi Mobi"))
        assertTrue(WakeWordMatcher.matches("hey, moby!"))
        assertTrue(WakeWordMatcher.matches("hey mobile"))
        assertTrue(WakeWordMatcher.matches("hey mobi what is the weather"))
        assertFalse(WakeWordMatcher.matches("hello there"))
        assertFalse(WakeWordMatcher.matches(""))
    }

    @Test
    fun commandAfterWakeUsesEarliestAlias() {
        assertEquals("open chrome", WakeWordMatcher.commandAfterWake("Hi Mobi open Chrome"))
        assertEquals("what time is it", WakeWordMatcher.commandAfterWake("hey moby what time is it"))
        assertNull(WakeWordMatcher.commandAfterWake("nothing here"))
    }

    @Test
    fun stateMachineAllowsHappyPath() {
        val path = listOf(
            AssistantState.OFF,
            AssistantState.STARTING,
            AssistantState.INITIALIZING,
            AssistantState.LISTENING_FOR_WAKE_WORD,
            AssistantState.WAKE_WORD_DETECTED,
            AssistantState.CAPTURING_USER_SPEECH,
            AssistantState.TRANSCRIBING,
            AssistantState.PROCESSING_AI_REQUEST,
            AssistantState.SPEAKING_RESPONSE,
            AssistantState.RETURNING_TO_LISTENING,
            AssistantState.LISTENING_FOR_WAKE_WORD
        )
        for (i in 0 until path.lastIndex) {
            assertTrue("${path[i]} -> ${path[i + 1]}", AssistantStateMachine.canTransition(path[i], path[i + 1]))
        }
    }

    @Test
    fun stateMachineRejectsInvalidTransitions() {
        assertFalse(AssistantStateMachine.canTransition(AssistantState.OFF, AssistantState.SPEAKING_RESPONSE))
        assertFalse(AssistantStateMachine.canTransition(AssistantState.LISTENING_FOR_WAKE_WORD, AssistantState.PROCESSING_AI_REQUEST))
        assertFalse(AssistantStateMachine.canTransition(AssistantState.PROCESSING_AI_REQUEST, AssistantState.CAPTURING_USER_SPEECH))
        assertTrue(AssistantStateMachine.canTransition(AssistantState.CAPTURING_USER_SPEECH, AssistantState.RETURNING_TO_LISTENING))
        assertTrue(AssistantStateMachine.canTransition(AssistantState.ERROR, AssistantState.STARTING))
    }

    @Test
    fun stateStoreDefaultsToOffAndUpdates() {
        val store = AssistantStateStore()
        assertEquals(AssistantState.OFF, store.get())
        store.set(AssistantState.STARTING)
        assertEquals(AssistantState.STARTING, store.get())
        store.set(AssistantState.OFF)
        assertEquals(AssistantState.OFF, store.get())
    }

    @Test
    fun sttErrorMessagesAreActionable() {
        assertTrue(ConversationSessionManager.sttErrorMessage(SpeechRecognizer.ERROR_NO_MATCH).contains("No speech"))
        assertTrue(ConversationSessionManager.sttErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS).contains("permission", ignoreCase = true))
        assertTrue(ConversationSessionManager.sttErrorMessage(SpeechRecognizer.ERROR_NETWORK).contains("network", ignoreCase = true))
        assertTrue(ConversationSessionManager.sttErrorMessage(SpeechRecognizer.ERROR_AUDIO).contains("Audio", ignoreCase = true))
    }
}
