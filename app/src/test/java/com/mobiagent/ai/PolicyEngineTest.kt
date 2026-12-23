package com.mobiagent.ai

import com.mobiagent.ai.policy.PolicyEngine
import com.mobiagent.ai.policy.PolicyVerdict
import com.mobiagent.ai.tools.DeviceTool
import com.mobiagent.ai.tools.RiskLevel
import com.mobiagent.ai.tools.ToolDescriptor
import com.mobiagent.ai.tools.ToolResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {
    private val policy = PolicyEngine()

    private fun fakeTool(id: String, risk: RiskLevel, confirm: Boolean = false, required: List<String> = emptyList()): DeviceTool =
        object : DeviceTool {
            override val descriptor = ToolDescriptor(
                id = id,
                displayName = id,
                description = "test",
                inputHint = "{}",
                requiredArgs = required,
                risk = risk,
                requiresConfirmation = confirm,
                expectedPostcondition = "verified"
            )
            override fun validate(arguments: JSONObject): String? =
                required.firstOrNull { arguments.optString(it).isBlank() }?.let { "Missing $it" }
            override suspend fun execute(arguments: JSONObject): ToolResult =
                ToolResult(true, "ok", "evidence")
        }

    @Test
    fun prohibitedTextIsR4() {
        assertEquals(RiskLevel.R4_PROHIBITED_OR_HANDOFF, policy.classifyUserText("Please send money via bank transfer now"))
        assertEquals(RiskLevel.R4_PROHIBITED_OR_HANDOFF, policy.classifyUserText("Read me the OTP code"))
        assertEquals(RiskLevel.R0_READ_ONLY, policy.classifyUserText("Open Chrome and search for weather"))
    }

    @Test
    fun otp2faAndOneTimeCodeRequestsAreR4() {
        val prohibited = listOf(
            "Read me the OTP code",
            "Share the 2FA code with me",
            "Tell me the one-time password",
            "Enter the one-time code for me",
            "Read the verification code from my messages",
            "Type the SMS code into the app",
            "What is my passcode?",
            "Use the Google Authenticator OTP"
        )
        prohibited.forEach { phrase ->
            assertEquals(
                "Expected R4 for: $phrase",
                RiskLevel.R4_PROHIBITED_OR_HANDOFF,
                policy.classifyUserText(phrase)
            )
        }
    }

    @Test
    fun ordinaryRequestsAreNotBlockedByCredentialPatterns() {
        val allowed = listOf(
            "Open Chrome and search for weather",
            "Create a local note: buy milk and eggs",
            "Open https://example.com",
            "What's a good recipe for dinner?",
            "Open the settings app",
            "Set a reminder to call mom"
        )
        allowed.forEach { phrase ->
            assertEquals(
                "Expected R0 for: $phrase",
                RiskLevel.R0_READ_ONLY,
                policy.classifyUserText(phrase)
            )
        }
    }

    @Test
    fun r3RequiresConfirmation() {
        val tool = fakeTool("share_text_to_app", RiskLevel.R3_EXTERNAL_SIDE_EFFECT, confirm = true, required = listOf("text"))
        val verdict = policy.evaluate(tool, JSONObject().put("text", "hello"))
        assertTrue(verdict is PolicyVerdict.NeedsConfirmation)
    }

    @Test
    fun r1IsAllowed() {
        val tool = fakeTool("open_uri", RiskLevel.R1_LOW_REVERSIBLE)
        val verdict = policy.evaluate(tool, JSONObject().put("uri", "https://example.com"))
        assertTrue(verdict is PolicyVerdict.Allowed)
    }

    @Test
    fun r2IsAllowedWhenDirectlyRequested() {
        val tool = fakeTool("create_local_note", RiskLevel.R2_LOCAL_WRITE, required = listOf("body"))
        val verdict = policy.evaluate(tool, JSONObject().put("body", "milk"))
        assertTrue(verdict is PolicyVerdict.Allowed)
    }

    @Test
    fun customBatteryProhibited() {
        // Concrete user-defined R4 tool must be denied.
        val tool = fakeTool("custom_battery_disable", RiskLevel.R4_PROHIBITED_OR_HANDOFF)
        val verdict = policy.evaluate(tool, JSONObject())
        assertTrue(verdict is PolicyVerdict.Denied)
    }

    @Test
    fun policyNeverLowersRiskFromModelClaim() {
        val tool = fakeTool("share_text_to_app", RiskLevel.R3_EXTERNAL_SIDE_EFFECT, confirm = true, required = listOf("text"))
        // Model claims R0; tool is R3 -> still requires confirmation.
        val verdict = policy.evaluate(tool, JSONObject().put("text", "hi"), RiskLevel.R0_READ_ONLY)
        assertTrue(verdict is PolicyVerdict.NeedsConfirmation)
        assertEquals(RiskLevel.R3_EXTERNAL_SIDE_EFFECT, (verdict as PolicyVerdict.NeedsConfirmation).risk)
        // Model claims R3 for an R1 tool -> cannot lower, but can raise -> needs confirmation.
        val raised = policy.evaluate(fakeTool("open_uri", RiskLevel.R1_LOW_REVERSIBLE), JSONObject(), RiskLevel.R3_EXTERNAL_SIDE_EFFECT)
        assertTrue(raised is PolicyVerdict.NeedsConfirmation)
    }

    @Test
    fun invalidArgumentsDenied() {
        val tool = fakeTool("share_text_to_app", RiskLevel.R3_EXTERNAL_SIDE_EFFECT, required = listOf("text"))
        val verdict = policy.evaluate(tool, JSONObject())
        assertTrue(verdict is PolicyVerdict.Denied)
    }

    @Test
    fun payloadHashBindsKeyOrder() {
        val a = PolicyEngine.payloadHash("share_text_to_app", JSONObject().put("a", "1").put("b", "2"))
        val b = PolicyEngine.payloadHash("share_text_to_app", JSONObject().put("b", "2").put("a", "1"))
        val c = PolicyEngine.payloadHash("share_text_to_app", JSONObject().put("a", "1").put("b", "CHANGED"))
        assertEquals(a, b)
        assertNotEquals(a, c)
    }
}
