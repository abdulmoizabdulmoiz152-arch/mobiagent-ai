package com.mobiagent.ai.tools

import com.mobiagent.ai.accessibility.AccessibilityController
import com.mobiagent.ai.memory.MemoryPolicy
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Reads visible UI text from the active allowlisted app (transient, not stored). */
class ReadScreenTool(private val controller: AccessibilityController) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "read_screen",
        displayName = "Read screen",
        description = "Read visible text and fields in the active allowlisted app using Accessibility.",
        inputHint = "{}",
        requiredArgs = emptyList(),
        risk = RiskLevel.R0_READ_ONLY,
        requiresConfirmation = false,
        expectedPostcondition = "Visible text from the active allowlisted window returned."
    )

    override fun validate(arguments: JSONObject): String? {
        if (!controller.checkServiceEnabled()) return "Accessibility service is not enabled. Enable it in Android Settings."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.PERMISSION_REQUIRED) }
        return try {
            val (snapshot, error) = controller.snapshot()
            if (snapshot == null) {
                val denied = error?.contains("allowlist", ignoreCase = true) == true ||
                    error?.contains("blocked", ignoreCase = true) == true
                return ToolResult(
                    false,
                    error ?: "Could not read the screen.",
                    errorCode = if (denied) ToolErrorCode.PERMISSION_REQUIRED else ToolErrorCode.PLATFORM_UNSUPPORTED
                )
            }
            val text = if (snapshot.text.isBlank()) "(No readable text found on this screen.)" else snapshot.text
            ToolResult(
                success = true,
                message = "Visible text in ${snapshot.packageName}:\n$text",
                evidence = "Accessibility snapshot: ${snapshot.nodeCount} nodes, ${snapshot.editableNodeCount} editable",
                data = JSONObject().apply {
                    put("package", snapshot.packageName)
                    put("text", snapshot.text)
                    put("nodeCount", snapshot.nodeCount)
                    put("editableFieldCount", snapshot.editableNodeCount)
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not read screen (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Finds and taps a visible control by text or view id. Requires approval because taps can have effects. */
class TapScreenTool(private val controller: AccessibilityController) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "tap_screen",
        displayName = "Tap control",
        description = "Tap a visible control by its text/content description or Android view id in an allowlisted app.",
        inputHint = "{\"text\":\"Wi-Fi\"} or {\"view_id\":\"com.android.settings:id/action_bar\"}",
        requiredArgs = emptyList(),
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        requiresConfirmation = true,
        expectedPostcondition = "ACTION_CLICK accepted by a single matching node in the allowlisted app."
    )

    override fun validate(arguments: JSONObject): String? {
        val text = arguments.optString("text").trim()
        val viewId = arguments.optString("view_id").trim()
        if (text.isEmpty() && viewId.isEmpty()) return "Provide 'text' or 'view_id' of the control to tap."
        if (text.length > 200 || viewId.length > 250) return "Target description is too long."
        if (!controller.checkServiceEnabled()) return "Accessibility service is not enabled. Enable it in Android Settings."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val viewId = arguments.optString("view_id").trim()
        val text = arguments.optString("text").trim()
        return try {
            val result = if (viewId.isNotEmpty()) controller.tap(viewId, byViewId = true) else controller.tap(text, byViewId = false)
            ToolResult(
                success = result.success,
                message = result.message,
                evidence = result.evidence.ifBlank { null },
                errorCode = if (result.success) null else ToolErrorCode.PERMISSION_REQUIRED
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not tap control (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Types non-secret text into an editable field in an allowlisted app after approval. */
class TypeTextTool(private val controller: AccessibilityController) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "type_text",
        displayName = "Type text",
        description = "Type non-sensitive text into an editable field of the active allowlisted app (optional field hint).",
        inputHint = "{\"text\":\"Hello\",\"field\":\"Message\"}",
        requiredArgs = listOf("text"),
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        requiresConfirmation = true,
        expectedPostcondition = "ACTION_SET_TEXT accepted by an editable node in the allowlisted app."
    )

    override fun validate(arguments: JSONObject): String? {
        val text = arguments.optString("text")
        val field = arguments.optString("field").trim()
        if (text.isBlank()) return "Provide non-empty 'text' to type."
        if (text.length > 2000) return "Text is too long (max 2000 characters)."
        if (MemoryPolicy.isSecretLike(text)) return "Passwords, OTPs and secret-like values cannot be typed automatically."
        if (field.length > 200) return "Field hint is too long."
        if (!controller.checkServiceEnabled()) return "Accessibility service is not enabled. Enable it in Android Settings."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        return try {
            val result = controller.typeText(
                target = arguments.optString("field").trim().takeIf { it.isNotEmpty() },
                text = arguments.optString("text")
            )
            ToolResult(
                success = result.success,
                message = result.message,
                evidence = result.evidence.ifBlank { null },
                errorCode = if (result.success) null else ToolErrorCode.PLATFORM_UNSUPPORTED
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not type text (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Scrolls the active allowlisted screen. */
class ScrollScreenTool(private val controller: AccessibilityController) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "scroll_screen",
        displayName = "Scroll screen",
        description = "Scroll the active allowlisted app up or down by one page.",
        inputHint = "{\"direction\":\"down\"} or {\"direction\":\"up\"}",
        requiredArgs = listOf("direction"),
        risk = RiskLevel.R2_LOCAL_WRITE,
        requiresConfirmation = false,
        expectedPostcondition = "Scroll action accepted by a scrollable node."
    )

    override fun validate(arguments: JSONObject): String? {
        val direction = arguments.optString("direction").trim().lowercase()
        if (direction != "up" && direction != "down") return "Provide direction 'up' or 'down'."
        if (!controller.checkServiceEnabled()) return "Accessibility service is not enabled. Enable it in Android Settings."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val backward = arguments.optString("direction").trim().equals("up", ignoreCase = true)
        return try {
            val result = controller.scroll(backward)
            ToolResult(
                success = result.success,
                message = result.message,
                evidence = result.evidence.ifBlank { null },
                errorCode = if (result.success) null else ToolErrorCode.PLATFORM_UNSUPPORTED
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not scroll (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Navigates back one screen in the active allowlisted app via Accessibility global back. */
class PressBackTool(private val controller: AccessibilityController) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "press_back",
        displayName = "Press Back",
        description = "Navigate back one screen in the active allowlisted app using Android's global Back action.",
        inputHint = "{}",
        requiredArgs = emptyList(),
        risk = RiskLevel.R2_LOCAL_WRITE,
        requiresConfirmation = false,
        expectedPostcondition = "GLOBAL_ACTION_BACK accepted by the Accessibility service."
    )

    override fun validate(arguments: JSONObject): String? {
        if (!controller.checkServiceEnabled()) return "Accessibility service is not enabled. Enable it in Android Settings."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.PERMISSION_REQUIRED) }
        return try {
            val result = controller.pressBack()
            val denied = result.message.contains("allowlist", ignoreCase = true) ||
                result.message.contains("blocked", ignoreCase = true) ||
                result.message.contains("not enabled", ignoreCase = true) ||
                result.message.contains("not connected", ignoreCase = true)
            ToolResult(
                success = result.success,
                message = result.message,
                evidence = result.evidence.ifBlank { null },
                errorCode = if (result.success) null else if (denied) ToolErrorCode.PERMISSION_REQUIRED else ToolErrorCode.PLATFORM_UNSUPPORTED
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not press Back (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}
