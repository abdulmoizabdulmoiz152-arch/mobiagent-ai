package com.mobiagent.ai

import com.mobiagent.ai.agent.PlanParseResult
import com.mobiagent.ai.agent.TaskPlanValidator
import com.mobiagent.ai.tools.DeviceTool
import com.mobiagent.ai.tools.RiskLevel
import com.mobiagent.ai.tools.ToolDescriptor
import com.mobiagent.ai.tools.ToolRegistry
import com.mobiagent.ai.tools.ToolResult
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskPlanValidatorTest {
    private fun registry(): ToolRegistry {
        val reg = ToolRegistry()
        for (id in listOf("speak_response", "open_uri", "create_local_note", "share_text_to_app")) {
            reg.register(object : DeviceTool {
                override val descriptor = ToolDescriptor(
                    id = id,
                    displayName = id,
                    description = "test",
                    inputHint = "{}",
                    requiredArgs = emptyList(),
                    risk = RiskLevel.R1_LOW_REVERSIBLE,
                    requiresConfirmation = false,
                    expectedPostcondition = "verified"
                )
                override fun validate(arguments: JSONObject): String? = null
                override suspend fun execute(arguments: JSONObject): ToolResult = ToolResult(true, "ok", "evidence")
            })
        }
        return reg
    }

    private fun validJson(): String = """
        {"taskId":"t1","userSummary":"Opening a link","responseLocale":"en-US","riskLevel":"R1_LOW_REVERSIBLE",
         "steps":[
           {"stepId":"s1","toolId":"speak_response","arguments":{"text":"Opening the link now."},"riskLevel":"R0_READ_ONLY","userVisibleReason":"Reply to user"},
           {"stepId":"s2","toolId":"open_uri","arguments":{"uri":"https://example.com"},"riskLevel":"R1_LOW_REVERSIBLE","userVisibleReason":"Open the requested link","expectedPostcondition":"Resolver accepted"}
         ]}
    """.trimIndent()

    @Test
    fun validPlanParses() {
        val result = TaskPlanValidator.parse("```json\n" + validJson() + "\n```", registry())
        assertTrue(result is PlanParseResult.Valid)
        val plan = (result as PlanParseResult.Valid).plan
        assertEquals("t1", plan.taskId)
        assertEquals(2, plan.steps.size)
        assertEquals("open_uri", plan.steps[1].toolId)
    }

    @Test
    fun unknownToolRejected() {
        val json = validJson().replace("open_uri", "run_shell_command")
        val result = TaskPlanValidator.parse(json, registry())
        assertTrue(result is PlanParseResult.Invalid && result.reason.contains("Unknown or unregistered tool"))
    }

    @Test
    fun unknownTopLevelFieldRejected() {
        val json = validJson().replace("\"taskId\":\"t1\",", "\"taskId\":\"t1\",\"extra\":true,")
        val result = TaskPlanValidator.parse(json, registry())
        assertTrue(result is PlanParseResult.Invalid && result.reason.contains("Unknown plan field"))
    }

    @Test
    fun missingRequiredFieldRejected() {
        val json = validJson().replace("\"userVisibleReason\":\"Reply to user\"", "\"foo\":\"bar\"")
        val result = TaskPlanValidator.parse(json, registry())
        assertTrue(result is PlanParseResult.Invalid)
    }

    @Test
    fun r4PlanRejected() {
        val json = validJson().replace("\"riskLevel\":\"R1_LOW_REVERSIBLE\",\n", "\"riskLevel\":\"R4_PROHIBITED_OR_HANDOFF\",\n")
        val result = TaskPlanValidator.parse(json, registry())
        assertTrue(result is PlanParseResult.Invalid)
    }

    @Test
    fun duplicateStepIdsRejected() {
        val json = validJson().replace("\"s2\"", "\"s1\"")
        val result = TaskPlanValidator.parse(json, registry())
        assertTrue(result is PlanParseResult.Invalid && result.reason.contains("Duplicate stepId"))
    }

    @Test
    fun expiredPlanRejected() {
        val json = validJson().replace("\"taskId\":\"t1\",", "\"taskId\":\"t1\",\"expiresAtEpochMs\":1000,")
        val result = TaskPlanValidator.parse(json, registry(), nowMs = 5000)
        assertTrue(result is PlanParseResult.Invalid && result.reason.contains("expired"))
    }

    @Test
    fun nonJsonRejected() {
        val result = TaskPlanValidator.parse("I will open the app for you.", registry())
        assertTrue(result is PlanParseResult.Invalid)
    }

    @Test
    fun missingStepsRejected() {
        val result = TaskPlanValidator.parse("""{"taskId":"t1","userSummary":"x","responseLocale":"en-US","riskLevel":"R0_READ_ONLY","steps":[]}""", registry())
        assertTrue(result is PlanParseResult.Invalid)
    }

    @Test
    fun clarifyingQuestionPlanParses() {
        val json = """
            {"taskId":"t2","userSummary":"Need details","responseLocale":"en-US","riskLevel":"R0_READ_ONLY",
             "clarifyingQuestion":"Which note should I create?",
             "steps":[{"stepId":"s1","toolId":"speak_response","arguments":{"text":"Which note should I create?"},"riskLevel":"R0_READ_ONLY","userVisibleReason":"Ask user to clarify"}]}
        """.trimIndent()
        val result = TaskPlanValidator.parse(json, registry())
        assertTrue(result is PlanParseResult.Valid)
        val plan = (result as PlanParseResult.Valid).plan
        assertEquals("Which note should I create?", plan.clarifyingQuestion)
        assertEquals(1, plan.steps.size)
    }
}
