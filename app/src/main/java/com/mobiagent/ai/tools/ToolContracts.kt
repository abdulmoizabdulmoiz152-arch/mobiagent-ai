package com.mobiagent.ai.tools

import org.json.JSONObject

/**
 * Risk levels per docs/06. The policy engine may only raise a level, never lower it.
 */
enum class RiskLevel(val label: String) {
    R0_READ_ONLY("Read only"),
    R1_LOW_REVERSIBLE("Low risk (reversible)"),
    R2_LOCAL_WRITE("Local write"),
    R3_EXTERNAL_SIDE_EFFECT("External side effect"),
    R4_PROHIBITED_OR_HANDOFF("Prohibited / handoff only");

    fun rank(): Int = ordinal

    companion object {
        fun fromSpec(value: String?): RiskLevel =
            entries.firstOrNull { it.name == value } ?: R4_PROHIBITED_OR_HANDOFF

        fun maxOf(a: RiskLevel, b: RiskLevel): RiskLevel = if (a.rank() >= b.rank()) a else b
    }
}

enum class ToolErrorCode {
    PERMISSION_REQUIRED,
    PLATFORM_UNSUPPORTED,
    APP_NOT_INSTALLED,
    INVALID_ARGUMENTS,
    USER_CONFIRMATION_REQUIRED,
    USER_CANCELLED,
    NETWORK_UNAVAILABLE,
    POSTCONDITION_NOT_MET,
    OUTCOME_UNKNOWN,
    PROHIBITED_ACTION,
    TASK_TIMEOUT,
    INTERNAL_ERROR
}

data class ToolDescriptor(
    val id: String,
    val version: Int = 1,
    val displayName: String,
    val description: String,
    val inputHint: String,
    val requiredArgs: List<String>,
    val risk: RiskLevel,
    val requiresConfirmation: Boolean,
    val timeoutMs: Long = 15_000,
    val expectedPostcondition: String
)

data class ToolResult(
    val success: Boolean,
    val message: String,
    val evidence: String? = null,
    val errorCode: ToolErrorCode? = null,
    val outcomeUnknown: Boolean = false,
    val data: JSONObject? = null
)

interface DeviceTool {
    val descriptor: ToolDescriptor

    /** Return a human-readable validation error, or null if arguments are acceptable. */
    fun validate(arguments: JSONObject): String?

    suspend fun execute(arguments: JSONObject): ToolResult
}

fun DeviceTool.basicValidation(arguments: JSONObject): String? {
    for (key in descriptor.requiredArgs) {
        val value = arguments.opt(key)
        if (value == null || value == JSONObject.NULL || (value is String && value.isBlank())) {
            return "Missing required argument '$key'"
        }
    }
    return null
}

class ToolRegistry {
    private val tools = linkedMapOf<String, DeviceTool>()

    fun register(tool: DeviceTool) {
        tools[tool.descriptor.id] = tool
    }

    fun get(id: String): DeviceTool? = tools[id]
    fun contains(id: String): Boolean = tools.containsKey(id)
    fun all(): List<DeviceTool> = tools.values.toList()

    /** Compact tool list injected into the model's system instruction. */
    fun promptCatalog(): String = tools.values.joinToString("\n") { tool ->
        val d = tool.descriptor
        "- ${d.id} (risk ${d.risk.name}): ${d.description} Arguments JSON: ${d.inputHint}"
    }
}
