package com.mobiagent.ai.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject

class OpenUrlTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "open_url",
        displayName = "Open URL",
        risk = RiskLevel.LOW,
        requiresConfirmation = false
    )
    override suspend fun execute(arguments: JSONObject): ToolResult {
        val url = arguments.optString("url")
        if (url.isBlank()) return ToolResult(false, "Missing url")
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            ToolResult(true, "Opened $url")
        } catch (e: Exception) {
            ToolResult(false, "Failed to open URL: ${e.message}")
        }
    }
}

class CreateLocalNoteTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "create_local_note",
        displayName = "Create local note",
        risk = RiskLevel.LOW,
        requiresConfirmation = false
    )
    override suspend fun execute(arguments: JSONObject): ToolResult {
        val text = arguments.optString("text")
        if (text.isBlank()) return ToolResult(false, "Missing text")
        // Stored in app-private prefs (Room-backed in full build).
        context.getSharedPreferences("mobiagent_notes", Context.MODE_PRIVATE)
            .edit().putString("last_note", text).apply()
        return ToolResult(true, "Saved note")
    }
}