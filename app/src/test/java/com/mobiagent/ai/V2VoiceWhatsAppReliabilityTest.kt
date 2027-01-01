package com.mobiagent.ai

import com.mobiagent.ai.accessibility.ChatTitleMatcher
import com.mobiagent.ai.accessibility.OutgoingMessageVerifier
import com.mobiagent.ai.contacts.ContactEntry
import com.mobiagent.ai.contacts.ContactLookupResult
import com.mobiagent.ai.contacts.ContactMatcher
import com.mobiagent.ai.session.ConversationSessionManager
import com.mobiagent.ai.tools.MessagingDuplicateGuard
import com.mobiagent.ai.util.FatalErrors
import com.mobiagent.ai.voice.VoiceDiagnostics
import com.mobiagent.ai.wake.WakeMatchGate
import com.mobiagent.ai.wake.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class V2VoiceWhatsAppReliabilityTest {

    private inline fun <reified T : Throwable> expectThrows(block: () -> Unit) {
        try {
            block()
            fail("Expected ${T::class.java.simpleName}")
        } catch (e: Throwable) {
            if (e !is T) throw e
        }
    }

    @Test
    fun fatalVmErrorsAreNeverSuppressedByRecoveryHelpers() {
        assertTrue(FatalErrors.isFatal(OutOfMemoryError("oom")))
        assertTrue(FatalErrors.isFatal(StackOverflowError("stack")))
        assertTrue(FatalErrors.isFatal(InternalError("vm")))
        assertTrue(FatalErrors.isFatal(ThreadDeath()))
        assertFalse(FatalErrors.isFatal(IllegalStateException("normal")))
        assertFalse(FatalErrors.isFatal(UnsatisfiedLinkError("native")))

        expectThrows<OutOfMemoryError> {
            FatalErrors.runCatchingNonFatal { throw OutOfMemoryError("oom") }
        }
        expectThrows<ThreadDeath> {
            FatalErrors.runCatchingNonFatal { throw ThreadDeath() }
        }
        val normal = FatalErrors.runCatchingNonFatal { throw IllegalStateException("expected") }
        assertTrue(normal.isFailure)
        assertEquals("expected", normal.exceptionOrNull()?.message)
    }

    @Test
    fun wakeGateWaitsForFinalAndUsesInlineCommandWithoutClipping() {
        val gate = WakeMatchGate("hey mobi", confirmationTimeoutMs = 1_000L)
        assertFalse(gate.hasPending)
        assertTrue(gate.onPartial("hey moby open chrome", 100L))
        assertTrue(gate.hasPending)
        assertFalse(gate.onTimeout(500L).deliver)

        val decision = gate.onFinal("hey moby open chrome", 600L)
        assertTrue(decision.deliver)
        assertTrue(decision.isFinal)
        assertEquals("hey moby open chrome", decision.transcript)
        assertEquals("open chrome", WakeWordMatcher.commandAfterWake(decision.transcript!!))
        assertFalse(gate.hasPending)

        // A non-matching finalized transcript discards a false-positive partial.
        gate.onPartial("hey moby", 700L)
        val rejected = gate.onFinal("hey maybe we should go", 800L)
        assertFalse(rejected.deliver)
        assertFalse(gate.hasPending)
    }

    @Test
    fun wakeGateTimeoutDeliversPendingOnceAndSamePartialDoesNotResetTimer() {
        val gate = WakeMatchGate("hey mobi", confirmationTimeoutMs = 1_000L)
        gate.onPartial("hey mobi", 0L)
        gate.onPartial("hey mobi", 800L) // repeated identical partial must not extend the timeout
        assertFalse(gate.onTimeout(999L).deliver)
        val timedOut = gate.onTimeout(1_000L)
        assertTrue(timedOut.deliver)
        assertFalse(timedOut.isFinal)
        assertEquals("hey mobi", timedOut.transcript)
        assertFalse(gate.onTimeout(2_000L).deliver)

        // Blank final while a partial matched is delivered as a non-final wake.
        gate.onPartial("hey mobi", 3_000L)
        val blankFinal = gate.onFinal("", 3_100L)
        assertTrue(blankFinal.deliver)
        assertFalse(blankFinal.isFinal)
        val fallback = gate.onPartial("hey mobi", 4_000L)
        assertTrue(fallback)
        assertNotNull(gate.takePending())
        assertFalse(gate.hasPending)
    }

    @Test
    fun wakeDiagnosticsStoreOnlyFixedPrivacySafeLabels() {
        VoiceDiagnostics.clear()
        VoiceDiagnostics.setWakeDetected(isFinal = true)
        val finalLabel = VoiceDiagnostics.snapshot.value.lastWakeTranscript
        assertEquals("wake phrase matched (final)", finalLabel)
        assertFalse(finalLabel.contains("whatsapp"))

        VoiceDiagnostics.setWakeDetected(isFinal = false)
        assertEquals("wake phrase matched (pending confirmation)", VoiceDiagnostics.snapshot.value.lastWakeTranscript)
        val report = VoiceDiagnostics.snapshot.value.summaryReport()
        assertTrue(report.contains("Last wake event:"))
        assertFalse(report.contains("Last wake heard"))
        VoiceDiagnostics.clear()
    }

    @Test
    fun wakeHandoffDelayIsShortAfterSynchronousMicRelease() {
        assertTrue(ConversationSessionManager.WAKE_TO_CAPTURE_DELAY_MS <= 250L)
    }

    @Test
    fun contactMatcherNeverGuessesHonorificOnlyOrMultipleStrongMatches() {
        val contacts = listOf(
            ContactEntry("Mukarram Bhai", "+923001112233", "+923001112233"),
            ContactEntry("Ali Raza", "+923004445566", "+923004445566"),
            ContactEntry("Muhammad Ali", "+923007778899", "+923007778899"),
            ContactEntry("Sara", "+923001110001", "+923001110001"),
            ContactEntry("Sara", "+923001110002", "+923001110002")
        )

        // Honorific-only query must not pick "Mukarram Bhai" via substring scoring.
        assertTrue(ContactMatcher.match("Bhai", contacts) is ContactLookupResult.NotFound)

        // "Ali" has two strong plausible matches (prefix and token); never guess.
        val ali = ContactMatcher.match("Ali", contacts)
        assertTrue(ali is ContactLookupResult.MultipleMatches)
        assertTrue((ali as ContactLookupResult.MultipleMatches).candidates.size >= 2)

        // Two saved contacts with the exact same name and different numbers are ambiguous.
        val sara = ContactMatcher.match("Sara", contacts)
        assertTrue(sara is ContactLookupResult.MultipleMatches)

        // A single fuzzy candidate remains safe to return.
        val fuzzy = ContactMatcher.match("Mukaram", contacts)
        assertTrue(fuzzy is ContactLookupResult.SingleMatch)
        assertEquals("+923001112233", (fuzzy as ContactLookupResult.SingleMatch).contact.normalizedPhone)
    }

    @Test
    fun contactMatcherDeduplicatesPlusAndZeroPhoneVariants() {
        val contacts = listOf(
            ContactEntry("Mukarram", "03001112233", "03001112233"),
            ContactEntry("Mukarram Bhai", "+923001112233", "+923001112233")
        )
        val result = ContactMatcher.match("Mukarram", contacts)
        assertTrue(result is ContactLookupResult.SingleMatch)
        assertEquals("+923001112233", (result as ContactLookupResult.SingleMatch).contact.normalizedPhone)
    }

    @Test
    fun duplicateGuardDoesNotConsumeEntryUntilActionRecordedAndSeparatesNamedRecipients() {
        var now = 1_000_000L
        val guard = MessagingDuplicateGuard(now = { now }, windowMs = 60_000L)
        assertFalse(guard.isDuplicate("Mukarram", "Salam"))
        // Checking repeatedly must not record or block anything.
        assertFalse(guard.isDuplicate("Mukarram", "Salam"))
        assertFalse(guard.isDuplicate("Ali", "Salam"))

        guard.recordAttempt("Mukarram", "Salam")
        assertTrue(guard.isDuplicate("Mukarram", "  salam  "))
        assertFalse("Same text to a different named recipient must not collide", guard.isDuplicate("Ali", "Salam"))
        assertFalse(guard.isDuplicate("Mukarram", "Different text"))

        now += 61_000L
        assertFalse(guard.isDuplicate("Mukarram", "Salam"))
    }

    @Test
    fun outgoingVerifierRequiresClearedComposerAndNewlyVisibleMatchingMessage() {
        assertFalse(OutgoingMessageVerifier.inputFieldCleared("Hello"))
        assertTrue(OutgoingMessageVerifier.inputFieldCleared("   "))
        assertTrue(OutgoingMessageVerifier.inputFieldCleared(""))

        assertFalse(
            "Non-empty composer must fail verification",
            OutgoingMessageVerifier.verify(
                inputCleared = false,
                expectedText = "Hello",
                visibleTextsBefore = emptyList(),
                visibleTextsAfter = listOf("Hello")
            )
        )
        assertFalse(
            "An older identical message must not count as the newly sent one",
            OutgoingMessageVerifier.verify(
                inputCleared = true,
                expectedText = "Hello",
                visibleTextsBefore = listOf("Hello"),
                visibleTextsAfter = listOf("Hello")
            )
        )
        assertTrue(
            OutgoingMessageVerifier.verify(
                inputCleared = true,
                expectedText = "Hello  there",
                visibleTextsBefore = listOf("Hello there"),
                visibleTextsAfter = listOf("Hello there", "hello there")
            )
        )
        assertTrue(OutgoingMessageVerifier.matchesOutgoingText("Hello", "Hello 10:30"))
        assertFalse(OutgoingMessageVerifier.matchesOutgoingText("Hello", "Hello this is a much longer preview message"))
    }

    @Test
    fun chatTitleMatchingRejectsSearchChromeAndPrefixLookalikes() {
        assertTrue(ChatTitleMatcher.matches("Mukarram", "Mukarram Bhai"))
        assertTrue(ChatTitleMatcher.matches("mukarram bhai", "Mukarram"))
        assertFalse(ChatTitleMatcher.matches("Ali", "Alina"))
        assertTrue(ChatTitleMatcher.isLikelyChatTitle("Ali Raza", "Ali"))
        assertFalse(ChatTitleMatcher.isLikelyChatTitle("Ali", "Ali"))
        assertTrue(ChatTitleMatcher.isLikelyChatTitle("Ali", "Ali", titleHint = true))
        assertFalse(ChatTitleMatcher.isLikelyChatTitle("10:30", "Ali"))
        assertFalse(ChatTitleMatcher.isLikelyChatTitle("Search", "Ali"))
        assertFalse(ChatTitleMatcher.isLikelyChatTitle("You: hello", "Ali"))
        assertFalse(ChatTitleMatcher.isLikelyChatTitle("Ali: hello", "Ali"))
        assertFalse(ChatTitleMatcher.isLikelyChatTitle("Line one\nLine two", "Ali"))
    }
}
