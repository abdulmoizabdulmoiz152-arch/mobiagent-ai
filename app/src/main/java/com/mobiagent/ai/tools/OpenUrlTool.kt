package com.mobiagent.ai.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.mobiagent.ai.data.LocalNoteDao
import com.mobiagent.ai.data.LocalNoteEntity
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.net.URLEncoder

/** Opens an allowlisted URI via Android's implicit intent resolver (R1 handoff). */
class OpenUriTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "open_uri",
        displayName = "Open link",
        description = "Open a validated web/mailto/geo/tel URI in another app.",
        inputHint = "{\"uri\":\"https://example.com\"}",
        requiredArgs = listOf("uri"),
        risk = RiskLevel.R1_LOW_REVERSIBLE,
        requiresConfirmation = false,
        expectedPostcondition = "Resolver accepted the VIEW intent; page content is not observed."
    )

    override fun validate(arguments: JSONObject): String? {
        basicValidation(arguments)?.let { return it }
        return UriValidator.validate(arguments.optString("uri"))
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val raw = arguments.optString("uri").trim()
        UriValidator.validate(raw)?.let {
            return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS)
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(raw)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) {
                return ToolResult(false, "No app can handle this link", errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED)
            }
            context.startActivity(intent)
            ToolResult(
                success = true,
                message = "Opened link in the handling app (handoff). Content not read.",
                evidence = "VIEW intent accepted by resolver"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not open link (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Launches an installed app from a fixed allowlist (R1). */
class OpenAppTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "open_app",
        displayName = "Open app",
        description = "Launch an allowlisted installed app by friendly name or package.",
        inputHint = "{\"app\":\"chrome\"} or {\"package\":\"com.android.chrome\"}",
        requiredArgs = emptyList(),
        risk = RiskLevel.R1_LOW_REVERSIBLE,
        requiresConfirmation = false,
        expectedPostcondition = "Launch intent was started; screen state is not observed."
    )

    override fun validate(arguments: JSONObject): String? {
        val app = arguments.optString("app").trim().lowercase()
        val pkg = arguments.optString("package").trim()
        if (app.isEmpty() && pkg.isEmpty()) return "Provide 'app' or 'package'"
        val catalog = com.mobiagent.ai.apps.AppCatalog(context)
        val launchable = catalog.listLaunchable()
        if (app.isNotEmpty() && launchable.none { it.label.lowercase() == app || it.packageName == app }) {
            return "App not installed or not launchable: $app"
        }
        if (pkg.isNotEmpty() && context.packageManager.getLaunchIntentForPackage(pkg) == null) {
            return "Package not installed or not launchable: $pkg"
        }
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val app = arguments.optString("app").trim().lowercase()
        val candidates: List<String> = when {
            app.isNotEmpty() && app == "phone" -> listOf("com.google.android.dialer", "com.android.dialer")
            app.isNotEmpty() -> listOfNotNull(ALLOWED_APPS[app])
            else -> listOf(arguments.optString("package").trim())
        }
        if (candidates.isEmpty()) {
            return ToolResult(false, "App not in allowlist", errorCode = ToolErrorCode.INVALID_ARGUMENTS)
        }
        val pm = context.packageManager
        for (pkg in candidates) {
            val launchIntent = pm.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                return try {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                    ToolResult(
                        success = true,
                        message = "Launched ${app.ifEmpty { pkg }} (launch intent accepted).",
                        evidence = "Launch intent started for $pkg"
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ToolResult(false, "Could not launch $pkg (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
                }
            }
        }
        return ToolResult(
            success = false,
            message = "App is not installed or unavailable on this device.",
            errorCode = ToolErrorCode.APP_NOT_INSTALLED
        )
    }

    companion object {
        val ALLOWED_APPS: Map<String, String> = linkedMapOf(
            "chrome" to "com.android.chrome",
            "browser" to "com.android.chrome",
            "youtube" to "com.google.android.youtube",
            "settings" to "com.android.settings",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "phone" to "com.google.android.dialer",
            "calendar" to "com.google.android.calendar",
            "whatsapp" to "com.whatsapp"
        )
        val ALLOWED_PACKAGES: Set<String> = ALLOWED_APPS.values.toSet() + "com.android.dialer"
    }
}

/** Creates a local note in Room and verifies the row exists (R2). */
class CreateLocalNoteTool(private val noteDao: LocalNoteDao) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "create_local_note",
        displayName = "Create local note",
        description = "Save a note in MobiAgent's local Room database.",
        inputHint = "{\"title\":\"Groceries\",\"body\":\"Milk, eggs\"}",
        requiredArgs = listOf("body"),
        risk = RiskLevel.R2_LOCAL_WRITE,
        requiresConfirmation = false,
        expectedPostcondition = "Note row exists in the local Room database with expected body."
    )

    override fun validate(arguments: JSONObject): String? = basicValidation(arguments)

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val title = arguments.optString("title").trim().ifEmpty { "Quick note" }.take(120)
        val body = arguments.optString("body").trim()
        return try {
            val id = noteDao.insert(LocalNoteEntity(title = title, body = body))
            val stored = noteDao.getById(id)
            if (stored != null && stored.body == body && stored.title == title) {
                ToolResult(
                    success = true,
                    message = "Saved local note \"$title\".",
                    evidence = "Room row id=$id verified"
                )
            } else {
                ToolResult(
                    success = false,
                    message = "Note could not be verified after saving.",
                    errorCode = ToolErrorCode.POSTCONDITION_NOT_MET
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not save note (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Opens the Android Sharesheet for user-directed handoff (R3). Never claims delivery. */
class ShareTextTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "share_text_to_app",
        displayName = "Share text",
        description = "Open the Android share sheet with draft text; the user picks the recipient and sends.",
        inputHint = "{\"text\":\"Draft message\"}",
        requiredArgs = listOf("text"),
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        requiresConfirmation = true,
        expectedPostcondition = "Share chooser opened with exact text; delivery is not claimed."
    )

    override fun validate(arguments: JSONObject): String? = basicValidation(arguments)

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val text = arguments.optString("text")
        return try {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(send, "Share draft").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            ToolResult(
                success = true,
                message = "Share sheet opened with your draft. Nothing is sent until you choose a recipient and send.",
                evidence = "Chooser started; delivery not claimed"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not open share sheet (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Opens WhatsApp with a prefilled recipient and draft message (R3 handoff). Never claims delivery. */
class WhatsAppSendTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "whatsapp_send",
        displayName = "WhatsApp send",
        description = "Open WhatsApp with a draft message for the user to review and send. Delivery is not claimed by MobiAgent.",
        inputHint = "{\"recipient\":\"+1234567890\",\"text\":\"Hello\"}",
        requiredArgs = listOf("recipient", "text"),
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        requiresConfirmation = true,
        expectedPostcondition = "WhatsApp opened with draft; user must tap Send in WhatsApp."
    )

    override fun validate(arguments: org.json.JSONObject): String? {
        val recipient = arguments.optString("recipient").trim()
        val text = arguments.optString("text").trim()
        if (recipient.isEmpty()) return "Provide 'recipient' (phone number or WhatsApp ID)"
        if (text.isEmpty()) return "Provide 'text' (message body)"
        val pm = context.packageManager
        if (pm.getLaunchIntentForPackage("com.whatsapp") == null) {
            return "WhatsApp is not installed on this device."
        }
        return null
    }

    override suspend fun execute(arguments: org.json.JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val recipient = arguments.optString("recipient").trim()
        val text = arguments.optString("text").trim()
        return try {
            val uri = Uri.parse("https://wa.me/$recipient?text=" + java.net.URLEncoder.encode(text, "UTF-8"))
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) {
                return ToolResult(false, "Could not open WhatsApp", errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED)
            }
            context.startActivity(intent)
            ToolResult(
                success = true,
                message = "WhatsApp opened with draft for $recipient. Review and tap Send in WhatsApp — MobiAgent does not claim delivery.",
                evidence = "WhatsApp VIEW intent started"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not open WhatsApp (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Creates or overwrites a project file in the local workspace (R2 local write). */
class CreateProjectFileTool(private val builder: com.mobiagent.ai.project.ProjectBuilder) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "create_project_file",
        displayName = "Create project file",
        description = "Create or overwrite a file in the MobiAgent project workspace.",
        inputHint = "{\"path\":\"index.html\",\"content\":\"<h1>Hello</h1>\"}",
        requiredArgs = listOf("path", "content"),
        risk = RiskLevel.R2_LOCAL_WRITE,
        requiresConfirmation = false,
        expectedPostcondition = "File saved in the local project workspace."
    )

    override fun validate(arguments: org.json.JSONObject): String? {
        val path = arguments.optString("path").trim()
        val content = arguments.optString("content")
        if (path.isEmpty()) return "Provide 'path' (e.g., index.html)"
        if (content.isNullOrEmpty()) return "Provide 'content' (file body)"
        return null
    }

    override suspend fun execute(arguments: org.json.JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val path = arguments.optString("path").trim()
        val content = arguments.optString("content")
        return try {
            val ok = builder.createFile(path, content)
            if (ok) {
                ToolResult(
                    success = true,
                    message = "Created project file: $path",
                    evidence = "Local file written"
                )
            } else {
                ToolResult(false, "Could not create project file: $path", errorCode = ToolErrorCode.INTERNAL_ERROR)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not create project file (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Browser handoff search (no custom scraper; docs/05 section 8). */
class WebSearchHandoffTool(private val context: Context) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "web_search",
        displayName = "Web search (browser handoff)",
        description = "Open a web search query in the browser. Clearly a handoff: the agent does not read results.",
        inputHint = "{\"query\":\"today's weather\"}",
        requiredArgs = listOf("query"),
        risk = RiskLevel.R1_LOW_REVERSIBLE,
        requiresConfirmation = false,
        expectedPostcondition = "Browser opened with the query; search results are not read by the agent."
    )

    override fun validate(arguments: JSONObject): String? = basicValidation(arguments)

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val query = arguments.optString("query").trim()
        val url = "https://duckduckgo.com/?q=" + URLEncoder.encode(query, "UTF-8")
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) {
                return ToolResult(false, "No browser available for search handoff", errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED)
            }
            context.startActivity(intent)
            ToolResult(
                success = true,
                message = "Opened a browser search for \"$query\" (handoff only — I have not read the results).",
                evidence = "Browser VIEW intent accepted for encoded query"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not open browser (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }
}

/** Speaks/returns the assistant's reply text (R0). TTS playback is handled by the voice layer. */
class SpeakResponseTool : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "speak_response",
        displayName = "Show/speak response",
        description = "Deliver the assistant's reply text to the user (shown on screen and spoken if voice output is on).",
        inputHint = "{\"text\":\"Your answer here\"}",
        requiredArgs = listOf("text"),
        risk = RiskLevel.R0_READ_ONLY,
        requiresConfirmation = false,
        expectedPostcondition = "Reply text produced for the user."
    )

    override fun validate(arguments: JSONObject): String? = basicValidation(arguments)

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val text = arguments.optString("text").trim()
        if (text.isEmpty()) {
            return ToolResult(false, "Empty response text", errorCode = ToolErrorCode.INVALID_ARGUMENTS)
        }
        return ToolResult(
            success = true,
            message = text,
            evidence = "Response text ready for display"
        )
    }
}
