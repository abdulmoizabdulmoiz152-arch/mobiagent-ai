package com.mobiagent.ai.tools

import org.json.JSONObject

enum class RiskLevel { READ_ONLY, LOW, MEDIUM, HIGH, BLOCKED }

data class ToolDescriptor(
    val id: String,
    val displayName: String,
    val risk: RiskLevel,
    val requiresConfirmation: Boolean
)

data class ToolResult(val success: Boolean, val message: String, val data: JSONObject? = null)

interface DeviceTool {
    val descriptor: ToolDescriptor
    suspend fun execute(arguments: JSONObject): ToolResult
}

class ToolRegistry {
    private val tools = mutableMapOf<String, DeviceTool>()
    fun register(tool: DeviceTool) { tools[tool.descriptor.id] = tool }
    fun get(id: String): DeviceTool? = tools[id]
    fun all(): List<DeviceTool> = tools.values.toList()
}