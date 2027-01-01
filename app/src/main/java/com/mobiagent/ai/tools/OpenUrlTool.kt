package com.mobiagent.ai.tools

import com.mobiagent.ai.util.FatalErrors
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.mobiagent.ai.accessibility.AccessibilityController
import com.mobiagent.ai.data.LocalNoteDao
import com.mobiagent.ai.data.LocalNoteEntity
import com.mobiagent.ai.data.PreferencesStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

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

/** Launches an installed app only when it is selected in the user's MobiAgent allowlist (R1). */
class OpenAppTool(
    private val context: Context,
    private val prefsStore: PreferencesStore,
    private val accessibilityController: AccessibilityController? = null
) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "open_app",
        displayName = "Open app",
        description = "Launch an installed app that is explicitly enabled in the MobiAgent app allowlist.",
        inputHint = "{\"app\":\"Chrome\"} or {\"package\":\"com.android.chrome\"}",
        requiredArgs = emptyList(),
        risk = RiskLevel.R1_LOW_REVERSIBLE,
        requiresConfirmation = false,
        expectedPostcondition = "Launch intent was started for an allowlisted package; screen state is not observed."
    )

    private suspend fun allowlist(): Set<String> =
        FatalErrors.runCatchingNonFatal { prefsStore.prefs.first().allowedPackages }.getOrDefault(emptySet())

    private fun resolvePackages(appRaw: String, pkgRaw: String): List<String> {
        if (pkgRaw.isNotEmpty()) return listOf(pkgRaw)
        val app = appRaw.trim().lowercase()
        if (app.isEmpty()) return emptyList()
        val canonical = APP_ALIASES[app] ?: app
        if (canonical == "phone") return listOf("com.google.android.dialer", "com.android.dialer")
        if (canonical == "whatsapp") return listOf("com.whatsapp", "com.whatsapp.w4b")
        ALLOWED_APPS[canonical]?.let { return listOf(it) }
        val launchable = com.mobiagent.ai.apps.AppCatalog(context).listLaunchable()
        val match = launchable.firstOrNull {
            it.label.lowercase() == canonical
        } ?: launchable.firstOrNull {
            it.label.lowercase().startsWith(canonical)
        } ?: launchable.firstOrNull {
            it.label.lowercase().contains(canonical)
        }
        return listOfNotNull(match?.packageName)
    }

    private fun resolvePackagesBlocking(arguments: JSONObject): List<String> =
        resolvePackages(arguments.optString("app"), arguments.optString("package").trim())

    override fun validate(arguments: JSONObject): String? {
        val app = arguments.optString("app").trim()
        val pkg = arguments.optString("package").trim()
        if (app.isEmpty() && pkg.isEmpty()) return "Provide 'app' or 'package'"
        val packages = resolvePackagesBlocking(arguments)
        if (packages.isEmpty()) return "App not installed or not launchable: ${app.ifEmpty { pkg }}"
        val pm = context.packageManager
        val launchable = packages.filter { pm.getLaunchIntentForPackage(it) != null }
        if (launchable.isEmpty()) return "Package not installed or not launchable: ${packages.joinToString()}"
        val allowed = FatalErrors.runCatchingNonFatal { kotlinx.coroutines.runBlocking { allowlist() } }.getOrDefault(emptySet())
        if (launchable.none { it in allowed }) {
            return "App (${launchable.joinToString()}) is installed, but not enabled in MobiAgent's App Allowlist. Open the Apps tab and allow it first."
        }
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val app = arguments.optString("app").trim()
        val pkg = arguments.optString("package").trim()
        if (app.isEmpty() && pkg.isEmpty()) {
            return ToolResult(false, "Provide 'app' or 'package'", errorCode = ToolErrorCode.INVALID_ARGUMENTS)
        }
        val allowed = allowlist()
        val packages = resolvePackages(app, pkg)
        if (packages.isEmpty()) {
            return ToolResult(false, "App not installed or not launchable: ${app.ifEmpty { pkg }}", errorCode = ToolErrorCode.APP_NOT_INSTALLED)
        }
        val pm = context.packageManager
        val allowedLaunchable = packages.filter { it in allowed && pm.getLaunchIntentForPackage(it) != null }
        if (allowedLaunchable.isEmpty()) {
            val installedLaunchable = packages.filter { pm.getLaunchIntentForPackage(it) != null }
            return if (installedLaunchable.isNotEmpty()) {
                ToolResult(
                    false,
                    "App (${installedLaunchable.joinToString()}) is installed, but not enabled in MobiAgent's App Allowlist. Open the Apps tab and allow it first.",
                    errorCode = ToolErrorCode.PERMISSION_REQUIRED
                )
            } else {
                ToolResult(false, "App is not installed or unavailable on this device.", errorCode = ToolErrorCode.APP_NOT_INSTALLED)
            }
        }
        val target = allowedLaunchable.first()
        val launchIntent = pm.getLaunchIntentForPackage(target)
            ?: return ToolResult(false, "App is not installed or unavailable on this device.", errorCode = ToolErrorCode.APP_NOT_INSTALLED)
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            val controller = accessibilityController
            if (controller != null && controller.isServiceConnected()) {
                val observed = controller.awaitForegroundPackage(setOf(target))
                if (observed) {
                    ToolResult(
                        success = true,
                        message = "Opened ${app.ifEmpty { target }}.",
                        evidence = "Foreground package verified by Accessibility: $target"
                    )
                } else {
                    ToolResult(
                        success = false,
                        message = "Launch intent was sent for $target but the app did not appear in the foreground. Nothing was tapped or typed.",
                        errorCode = ToolErrorCode.POSTCONDITION_NOT_MET
                    )
                }
            } else {
                ToolResult(
                    success = true,
                    message = "Launched ${app.ifEmpty { target }} (launch intent accepted; enable Accessibility to verify the foreground app).",
                    evidence = "Launch intent started for allowlisted package $target; foreground not observed (Accessibility unavailable)"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(false, "Could not launch $target (${e.javaClass.simpleName}).", errorCode = ToolErrorCode.INTERNAL_ERROR)
        }
    }

    companion object {
        val APP_ALIASES: Map<String, String> = mapOf(
            "واٹس ایپ" to "whatsapp",
            "وٹس ایپ" to "whatsapp",
            "whats app" to "whatsapp",
            "wa" to "whatsapp",
            "whatsapp business" to "whatsapp business",
            "کروم" to "chrome",
            "یوٹیوب" to "youtube",
            "سیٹنگز" to "settings",
            "میپس" to "maps",
            "جی میل" to "gmail",
            "فون" to "phone",
            "کیلنڈر" to "calendar"
        )
        val ALLOWED_APPS: Map<String, String> = linkedMapOf(
            "chrome" to "com.android.chrome",
            "browser" to "com.android.chrome",
            "youtube" to "com.google.android.youtube",
            "settings" to "com.android.settings",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "phone" to "com.google.android.dialer",
            "calendar" to "com.google.android.calendar",
            "whatsapp" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b"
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

/** Pure, testable duplicate-draft guard for messaging handoffs. */
class MessagingDuplicateGuard(
    private val now: () -> Long = { System.currentTimeMillis() },
    private val windowMs: Long = 10 * 60 * 1000L,
    private val persistence: (String) -> String? = { null },
    private val persist: (String) -> Unit = {}
) {
    private val recent = ConcurrentHashMap<String, Long>()
    private val lock = Any()

    private fun recipientKey(recipient: String): String {
        val digits = recipient.filter { it.isDigit() }
        return if (digits.length >= 5) {
            digits.takeLast(10)
        } else {
            recipient.trim().lowercase().replace(Regex("\\s+"), " ")
        }
    }

    private fun key(recipient: String, text: String): String {
        val normalized = recipientKey(recipient) + "|" + text.trim().lowercase().replace(Regex("\\s+"), " ")
        return MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** Returns true if an identical recipient/message attempt happened within the guard window. */
    fun isDuplicate(recipient: String, text: String): Boolean = synchronized(lock) {
        val k = key(recipient, text)
        val current = now()
        val last = recent[k] ?: persistence(k)?.toLongOrNull()
        last != null && current - last in 0..windowMs
    }

    /** Records an attempt only after the send/draft action was actually attempted (or accepted). */
    fun recordAttempt(recipient: String, text: String) = synchronized(lock) {
        val k = key(recipient, text)
        val current = now()
        recent[k] = current
        persist("$k=$current")
        Unit
    }

    /**
     * Compatibility helper for callers that check-and-record atomically (e.g. handoffs).
     * New send flows should call [isDuplicate] early and [recordAttempt] only after the actual
     * send/draft action so failed validation or UI preparation never consumes the guard.
     */
    fun checkAndRecord(recipient: String, text: String): Boolean = synchronized(lock) {
        if (isDuplicate(recipient, text)) return@synchronized true
        recordAttempt(recipient, text)
        false
    }
}

/**
 * Persists duplicate-draft timestamps in app-private SharedPreferences. Only a SHA-256 key and
 * timestamp are stored (never the message text or recipient number in clear form).
 */
class PersistentSendGuardStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mobiagent_send_guard", Context.MODE_PRIVATE)

    fun load(key: String): String? = if (prefs.contains(key)) prefs.getLong(key, 0L).toString() else null

    fun save(entry: String) {
        val key = entry.substringBefore("=", "")
        val timestamp = entry.substringAfter("=", "").toLongOrNull() ?: return
        if (key.length != 64) return
        val now = System.currentTimeMillis()
        val editor = prefs.edit()
        // Prune entries older than 7 days to keep the guard bounded.
        for (storedKey in prefs.all.keys) {
            val storedTs = prefs.getLong(storedKey, 0L)
            if (now - storedTs > 7L * 24 * 3600 * 1000) editor.remove(storedKey)
        }
        editor.putLong(key, timestamp).apply()
    }
}

/** Opens WhatsApp with a prefilled recipient and draft message (R3 handoff). Never claims delivery. */
class WhatsAppSendTool(
    private val context: Context,
    private val prefsStore: PreferencesStore? = null,
    private val duplicateGuard: MessagingDuplicateGuard = MessagingDuplicateGuard()
) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "whatsapp_send",
        displayName = "WhatsApp send",
        description = "Open WhatsApp with a prefilled international phone number and draft message for review. Delivery is not claimed by MobiAgent. For a saved contact name, use whatsapp_prepare_message instead.",
        inputHint = "{\"recipient\":\"+923001234567\",\"text\":\"Hello\"}",
        requiredArgs = listOf("recipient", "text"),
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        requiresConfirmation = true,
        expectedPostcondition = "WhatsApp opened with draft; user must review and tap Send inside WhatsApp."
    )

    private suspend fun allowlist(): Set<String>? =
        prefsStore?.let { store -> FatalErrors.runCatchingNonFatal { store.prefs.first().allowedPackages }.getOrDefault(emptySet()) }

    private fun normalizedPhone(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 24) return null
        if (!trimmed.matches(Regex("^[+0-9\\-\\s()]+$"))) return null
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length !in 5..15) return null
        return if (trimmed.startsWith("+")) "+$digits" else digits
    }

    override fun validate(arguments: JSONObject): String? {
        val recipient = arguments.optString("recipient").trim()
        val text = arguments.optString("text").trim()
        if (recipient.isEmpty()) return "Provide 'recipient' as an international phone number (e.g., +923001234567). To message a saved contact by name, use whatsapp_prepare_message."
        if (normalizedPhone(recipient) == null) return "'recipient' must be a phone number (5-15 digits, optional +)."
        if (text.isEmpty()) return "Provide 'text' (message body)"
        if (text.length > 4096) return "Message is too long (max 4096 characters)."
        val pm = context.packageManager
        val whatsappPkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            ?: return "WhatsApp is not installed on this device."
        val allowed = FatalErrors.runCatchingNonFatal { prefsStore?.let { kotlinx.coroutines.runBlocking { allowlist() } } }.getOrNull()
        if (allowed != null && whatsappPkg !in allowed) {
            return "WhatsApp ($whatsappPkg) is installed, but not enabled in MobiAgent's App Allowlist. Open the Apps tab and allow it first."
        }
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val recipientRaw = arguments.optString("recipient").trim()
        val recipient = normalizedPhone(recipientRaw) ?: recipientRaw
        val text = arguments.optString("text").trim()
        if (duplicateGuard.isDuplicate(recipient, text)) {
            return ToolResult(
                success = false,
                message = "This exact WhatsApp draft was already opened recently. Check WhatsApp before retrying; delivery is NOT confirmed by MobiAgent.",
                evidence = "Duplicate handoff blocked by send guard",
                errorCode = ToolErrorCode.OUTCOME_UNKNOWN,
                outcomeUnknown = true
            )
        }
        return try {
            val uri = Uri.parse("https://wa.me/${recipient.trimStart('+')}?text=" + URLEncoder.encode(text, "UTF-8"))
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) {
                return ToolResult(false, "Could not open WhatsApp", errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED)
            }
            context.startActivity(intent)
            // Record only after the draft handoff intent was actually accepted.
            duplicateGuard.recordAttempt(recipient, text)
            ToolResult(
                success = true,
                message = "WhatsApp opened with a draft for $recipient ($text). Review and tap Send inside WhatsApp. Delivery status: NOT CONFIRMED — MobiAgent cannot verify that the message was sent.",
                evidence = "WhatsApp VIEW intent started; no send confirmation API invoked",
                data = JSONObject().apply {
                    put("recipient", recipient)
                    put("draftText", text)
                    put("deliveryStatus", "NOT_CONFIRMED")
                }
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

    override fun validate(arguments: JSONObject): String? {
        val path = arguments.optString("path").trim()
        val content = arguments.optString("content")
        if (path.isEmpty()) return "Provide 'path' (e.g., index.html)"
        if (content.isNullOrEmpty()) return "Provide 'content' (file body)"
        if (path.length > 300) return "Path is too long"
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val path = arguments.optString("path").trim()
        val content = arguments.optString("content")
        return try {
            val ok = builder.createFile(path, content)
            if (ok) {
                ToolResult(
                    success = true,
                    message = "Created project file: $path",
                    evidence = "Local file written and verified"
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
