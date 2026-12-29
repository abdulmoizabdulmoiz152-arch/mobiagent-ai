package com.mobiagent.ai

import com.mobiagent.ai.agent.AgentPrompt
import com.mobiagent.ai.agent.buildUserPrompt
import com.mobiagent.ai.tools.DeviceTool
import com.mobiagent.ai.tools.RiskLevel
import com.mobiagent.ai.tools.ToolDescriptor
import com.mobiagent.ai.tools.ToolRegistry
import com.mobiagent.ai.tools.ToolResult
import com.mobiagent.ai.voice.UtteranceTracker
import com.mobiagent.ai.wake.WakeWordArchive
import com.mobiagent.ai.wake.WakeWordMatcher
import com.mobiagent.ai.wake.WakeWordModelProvisioner
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V2AppControlVoiceFixTest {

    @Test
    fun bundledWakeWordAssetMatchesVerifiedSpec() {
        val asset = File("src/main/assets/${com.mobiagent.ai.wake.WakeWordModelDownloader.BUNDLED_ASSET_NAME}")
        assertTrue("Bundled wake model asset must exist at ${asset.absolutePath}", asset.isFile)
        assertEquals(WakeWordModelProvisioner.SPEC.sizeBytes, asset.length())
        assertEquals(
            WakeWordModelProvisioner.SPEC.expectedMd5.lowercase(),
            WakeWordArchive.checksum(asset, "MD5").lowercase()
        )
        assertEquals(
            WakeWordModelProvisioner.SPEC.expectedSha256.lowercase(),
            WakeWordArchive.checksum(asset, "SHA-256").lowercase()
        )
        assertNull(WakeWordArchive.verifyZipSafe(asset, WakeWordModelProvisioner.SPEC))
    }

    @Test
    fun utteranceTrackerIgnoresStaleCallbacksAfterNewUtteranceOrStop() {
        val tracker = UtteranceTracker()
        val first = tracker.start()
        assertTrue(tracker.isActive(first))
        val second = tracker.start()
        assertFalse(tracker.isActive(first))
        assertFalse(tracker.complete(first))
        assertTrue(tracker.isActive(second))
        assertTrue(tracker.complete(second))
        assertFalse(tracker.isActive(second))
        assertFalse(tracker.complete(second))

        val third = tracker.start()
        tracker.clear()
        assertFalse(tracker.complete(third))
    }

    @Test
    fun wakeMatcherCoversCommonVoskSpellings() {
        assertTrue(WakeWordMatcher.matches("hey mo be"))
        assertTrue(WakeWordMatcher.matches("hey mo bee"))
        assertTrue(WakeWordMatcher.matches("hey mobee"))
        assertTrue(WakeWordMatcher.matches("hi mo bi"))
        assertFalse(WakeWordMatcher.matches("hey there"))
    }

    @Test
    fun plannerPromptRequiresActionsFirstAndReplyLast() {
        val prompt = AgentPrompt.SYSTEM_INSTRUCTION
        assertTrue(prompt.contains("action steps FIRST"))
        assertTrue(prompt.contains("speak_response step LAST"))
        assertTrue(prompt.contains("open_app"))
        assertTrue(prompt.contains("tap_screen"))
        assertTrue(prompt.contains("type_text"))
        assertTrue(prompt.contains("press_back"))
        assertFalse(prompt.contains("first step with toolId \"speak_response\""))
    }

    @Test
    fun userPromptKeepsFullAccessibilityContext() {
        val registry = ToolRegistry().apply {
            register(object : DeviceTool {
                override val descriptor = ToolDescriptor(
                    id = "noop",
                    displayName = "Noop",
                    description = "Noop",
                    inputHint = "{}",
                    requiredArgs = emptyList(),
                    risk = RiskLevel.R0_READ_ONLY,
                    requiresConfirmation = false,
                    expectedPostcondition = "none"
                )
                override fun validate(arguments: JSONObject): String? = null
                override suspend fun execute(arguments: JSONObject): ToolResult = ToolResult(true, "ok")
            })
        }
        val marker = "UNIQUE_SCREEN_MARKER_NEAR_END"
        val context = "X".repeat(3000) + marker
        val prompt = buildUserPrompt("open chrome", "en-US", registry, context)
        assertTrue("Prompt must not truncate accessibility context at 1200 chars", prompt.contains(marker))
    }
}
