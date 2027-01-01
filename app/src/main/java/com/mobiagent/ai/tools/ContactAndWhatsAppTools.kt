package com.mobiagent.ai.tools

import com.mobiagent.ai.util.FatalErrors
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.mobiagent.ai.accessibility.AccessibilityController
import com.mobiagent.ai.contacts.ContactLookup
import com.mobiagent.ai.contacts.ContactLookupResult
import com.mobiagent.ai.data.PreferencesStore
import com.mobiagent.ai.memory.MemoryPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Looks up a saved contact by name when the optional READ_CONTACTS permission is granted.
 * Never fabricates numbers; reports PermissionRequired or MultipleMatches honestly.
 */
class LookupContactTool(private val contactLookup: ContactLookup) : DeviceTool {
    override val descriptor = ToolDescriptor(
        id = "lookup_contact",
        displayName = "Find saved contact",
        description = "Look up a saved phone contact by name (requires optional Contacts permission). Returns exact match, multiple matches to disambiguate, or not found.",
        inputHint = "{\"name\":\"Mukarram\"}",
        requiredArgs = listOf("name"),
        risk = RiskLevel.R0_READ_ONLY,
        requiresConfirmation = false,
        expectedPostcondition = "Matching saved contact(s) returned, or honest permission/not-found status."
    )

    override fun validate(arguments: JSONObject): String? {
        basicValidation(arguments)?.let { return it }
        val name = arguments.optString("name").trim()
        if (name.length > 100) return "Contact name is too long."
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val name = arguments.optString("name").trim()
        return when (val result = contactLookup.searchByName(name)) {
            is ContactLookupResult.PermissionRequired -> ToolResult(
                success = false,
                message = "Contacts permission is not granted. Enable Contacts in Settings > Permissions to look up saved contact names, or provide the phone number.",
                errorCode = ToolErrorCode.PERMISSION_REQUIRED
            )
            is ContactLookupResult.NotFound -> ToolResult(
                success = false,
                message = "No saved contact matched \"$name\".",
                errorCode = ToolErrorCode.POSTCONDITION_NOT_MET
            )
            is ContactLookupResult.SingleMatch -> {
                val c = result.contact
                ToolResult(
                    success = true,
                    message = "Found contact: ${c.displayName} (${c.normalizedPhone}).",
                    evidence = "ContactsContract match verified",
                    data = JSONObject()
                        .put("displayName", c.displayName)
                        .put("phone", c.normalizedPhone)
                )
            }
            is ContactLookupResult.MultipleMatches -> {
                val arr = JSONArray()
                result.candidates.forEach { c ->
                    arr.put(JSONObject().put("displayName", c.displayName).put("phone", c.normalizedPhone))
                }
                val summary = result.candidates.joinToString(", ") { "${it.displayName} (${it.normalizedPhone})" }
                ToolResult(
                    success = false,
                    message = "Multiple contacts match \"$name\": $summary. Ask the owner which one to message.",
                    errorCode = ToolErrorCode.INVALID_ARGUMENTS,
                    data = JSONObject().put("candidates", arr)
                )
            }
        }
    }
}

/**
 * Approval-gated WhatsApp / WhatsApp Business contact-by-name messaging workflow.
 *
 * Flow:
 * 1. Explicit R3 owner confirmation is collected BEFORE execute() runs (AgentEngine preflight).
 * 2. Verifies WhatsApp/WhatsApp Business is installed and allowlisted.
 * 3. Checks duplicate-send guard.
 * 4. Resolves recipient via authorized Contacts lookup if READ_CONTACTS is granted,
 *    OR searches WhatsApp's visible UI via Accessibility when Contacts permission is absent.
 * 5. Never guesses when multiple contacts match — stops and reports candidates.
 * 6. Enters the approved text into WhatsApp's message field, taps Send (only if Accessibility
 *    is connected and single match confirmed), and independently verifies whether the outgoing
 *    message appeared and input cleared. Reports OUTCOME_UNKNOWN honestly if unverified.
 */
class WhatsAppPrepareMessageTool(
    private val context: Context,
    private val prefsStore: PreferencesStore,
    private val accessibilityController: AccessibilityController,
    private val contactLookup: ContactLookup,
    private val duplicateGuard: MessagingDuplicateGuard = MessagingDuplicateGuard()
) : DeviceTool {

    override val descriptor = ToolDescriptor(
        id = "whatsapp_prepare_message",
        displayName = "WhatsApp message by name",
        description = "Find a WhatsApp contact by name (using Contacts if permitted, else WhatsApp UI search), enter the approved message, send only after approval, and verify result. Never guesses among multiple matches.",
        inputHint = "{\"recipient_name\":\"Mukarram\",\"text\":\"Salam\"}",
        requiredArgs = listOf("recipient_name", "text"),
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        requiresConfirmation = true,
        timeoutMs = 30_000L,
        expectedPostcondition = "Message observed in WhatsApp conversation after explicit approval, or honest blocker/disambiguation reported."
    )

    private suspend fun allowlist(): Set<String> =
        FatalErrors.runCatchingNonFatal { prefsStore.prefs.first().allowedPackages }.getOrDefault(emptySet())

    private fun installedWhatsAppPackage(preferred: String): String? {
        val pm = context.packageManager
        val order = if (preferred == "com.whatsapp.w4b") {
            listOf("com.whatsapp.w4b", "com.whatsapp")
        } else {
            listOf("com.whatsapp", "com.whatsapp.w4b")
        }
        return order.firstOrNull { pm.getLaunchIntentForPackage(it) != null }
    }

    override fun validate(arguments: JSONObject): String? {
        val name = arguments.optString("recipient_name").trim()
        val text = arguments.optString("text").trim()
        if (name.isEmpty() || name.length > 100) return "Provide 'recipient_name' (1-100 characters)."
        if (text.isEmpty() || text.length > 4096) return "Provide 'text' (1-4096 characters)."
        if (MemoryPolicy.isSecretLike(text)) return "Passwords, OTPs and secret-like values cannot be sent automatically."
        val pkg = installedWhatsAppPackage(arguments.optString("package").trim())
            ?: return "WhatsApp (or WhatsApp Business) is not installed on this device."
        val allowed = FatalErrors.runCatchingNonFatal { kotlinx.coroutines.runBlocking { allowlist() } }.getOrDefault(emptySet())
        if (pkg !in allowed) {
            return "WhatsApp ($pkg) is installed, but not enabled in MobiAgent's App Allowlist. Open the Apps tab and allow it first."
        }
        return null
    }

    override suspend fun execute(arguments: JSONObject): ToolResult {
        validate(arguments)?.let { return ToolResult(false, it, errorCode = ToolErrorCode.INVALID_ARGUMENTS) }
        val name = arguments.optString("recipient_name").trim()
        val text = arguments.optString("text").trim()
        val pkg = installedWhatsAppPackage(arguments.optString("package").trim())
            ?: return ToolResult(false, "WhatsApp is not installed.", errorCode = ToolErrorCode.APP_NOT_INSTALLED)

        // Check duplicate-send protection early, but only record after an actual Send tap.
        if (duplicateGuard.isDuplicate(name, text)) {
            return ToolResult(
                success = false,
                message = "This exact message to \"$name\" was already attempted recently. Check WhatsApp before retrying.",
                evidence = "Duplicate send blocked by persistent send guard",
                errorCode = ToolErrorCode.OUTCOME_UNKNOWN,
                outcomeUnknown = true
            )
        }

        return try {
            // Path A: Try authorized ContactsContract lookup if READ_CONTACTS is granted.
            if (contactLookup.hasPermission()) {
                when (val lookup = contactLookup.searchByName(name)) {
                    is ContactLookupResult.SingleMatch -> {
                        val phone = lookup.contact.normalizedPhone.filter { it.isDigit() }
                        val uri = Uri.parse("https://wa.me/$phone?text=" + URLEncoder.encode(text, "UTF-8"))
                        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                            setPackage(pkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (intent.resolveActivity(context.packageManager) == null) {
                            intent.setPackage(null)
                        }
                        context.startActivity(intent)
                        val connected = accessibilityController.isServiceConnected()
                        if (!connected) {
                            // A draft opened, but MobiAgent did not send and cannot verify delivery.
                            // Never report success for an unverified, unsent draft.
                            return ToolResult(
                                success = false,
                                message = "Opened a WhatsApp draft for ${lookup.contact.displayName} (${lookup.contact.normalizedPhone}), but MobiAgent did NOT send it because Accessibility is not connected. Review and tap Send manually inside WhatsApp; delivery is NOT confirmed.",
                                evidence = "wa.me draft opened for Contacts match; no Send action performed; Accessibility not connected",
                                errorCode = ToolErrorCode.PERMISSION_REQUIRED,
                                data = JSONObject()
                                    .put("recipient", lookup.contact.displayName)
                                    .put("phone", lookup.contact.normalizedPhone)
                                    .put("deliveryStatus", "NOT_SENT_AWAITING_MANUAL_SEND")
                            )
                        }
                        val appeared = accessibilityController.awaitForegroundPackage(setOf(pkg))
                        if (!appeared) {
                            return ToolResult(
                                success = false,
                                message = "WhatsApp did not come to the foreground. Nothing was sent.",
                                errorCode = ToolErrorCode.POSTCONDITION_NOT_MET
                            )
                        }
                        delay(500L)
                        // Re-enter the exact approved payload in case the wa.me intent was
                        // truncated or WhatsApp ignored prefilled text.
                        val inputResult = accessibilityController.typeIntoMessageInput(text)
                        if (!inputResult.success) {
                            return ToolResult(
                                success = false,
                                message = "Opened chat with ${lookup.contact.displayName}, but could not enter the approved message (${inputResult.message}). Nothing was sent.",
                                errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED
                            )
                        }
                        return attemptSendAndVerify(
                            recipientLabel = lookup.contact.displayName,
                            guardRecipient = lookup.contact.normalizedPhone,
                            text = text
                        )
                    }
                    is ContactLookupResult.MultipleMatches -> {
                        val options = lookup.candidates.joinToString(", ") { "${it.displayName} (${it.normalizedPhone})" }
                        return ToolResult(
                            success = false,
                            message = "Multiple contacts match \"$name\": $options. Please tell me which contact to message — nothing was sent.",
                            errorCode = ToolErrorCode.INVALID_ARGUMENTS
                        )
                    }
                    else -> {
                        // Fall through to WhatsApp UI search if not found in Contacts.
                    }
                }
            }

            // Path B: WhatsApp UI search via Accessibility (requires connected service).
            if (!accessibilityController.checkServiceEnabled() || !accessibilityController.isServiceConnected()) {
                return ToolResult(
                    success = false,
                    message = "Cannot find \"$name\" in WhatsApp yet: grant Contacts permission in Settings OR enable and connect MobiAgent Accessibility Service so WhatsApp can be searched.",
                    errorCode = ToolErrorCode.PERMISSION_REQUIRED
                )
            }
            val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                ?: return ToolResult(false, "Could not launch WhatsApp.", errorCode = ToolErrorCode.APP_NOT_INSTALLED)
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            if (!accessibilityController.awaitForegroundPackage(setOf(pkg))) {
                return ToolResult(
                    success = false,
                    message = "WhatsApp was launched but did not appear in the foreground. Nothing was sent.",
                    errorCode = ToolErrorCode.POSTCONDITION_NOT_MET
                )
            }
            delay(500L)
            val searchTapped = accessibilityController.tapSearchControl()
            if (!searchTapped.success) {
                return ToolResult(
                    success = false,
                    message = "Opened WhatsApp, but could not open Search (${searchTapped.message}). Grant Contacts permission in Settings or open the chat manually.",
                    errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED
                )
            }
            delay(350L)
            val typedSearch = accessibilityController.typeText(target = null, text = name)
            if (!typedSearch.success) {
                return ToolResult(
                    success = false,
                    message = "Opened WhatsApp Search, but could not enter \"$name\" (${typedSearch.message}). Nothing was sent.",
                    errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED
                )
            }
            delay(700L)
            val matches = accessibilityController.findMatchingChatTitles(name)
            when {
                matches.isEmpty() -> ToolResult(
                    success = false,
                    message = "No matching WhatsApp chat found for \"$name\". Check the spelling or grant Contacts permission in Settings.",
                    errorCode = ToolErrorCode.POSTCONDITION_NOT_MET
                )
                matches.size > 1 -> ToolResult(
                    success = false,
                    message = "Multiple WhatsApp chats match \"$name\": ${matches.take(5).joinToString(", ")}. Please specify the exact name — nothing was sent.",
                    errorCode = ToolErrorCode.INVALID_ARGUMENTS
                )
                else -> {
                    val chosen = matches.first()
                    val tapResult = accessibilityController.tap(chosen)
                    if (!tapResult.success) {
                        return ToolResult(
                            success = false,
                            message = "Found \"$chosen\" in WhatsApp, but could not open the chat (${tapResult.message}).",
                            errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED
                        )
                    }
                    delay(500L)
                    val inputResult = accessibilityController.typeIntoMessageInput(text)
                    if (!inputResult.success) {
                        return ToolResult(
                            success = false,
                            message = "Opened chat with \"$chosen\", but could not enter the message (${inputResult.message}). Nothing was sent.",
                            errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED
                        )
                    }
                    attemptSendAndVerify(
                        recipientLabel = chosen,
                        guardRecipient = chosen,
                        text = text
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult(
                success = false,
                message = "WhatsApp workflow failed (${e.javaClass.simpleName}). Nothing confirmed sent.",
                errorCode = ToolErrorCode.INTERNAL_ERROR
            )
        }
    }

    private suspend fun attemptSendAndVerify(
        recipientLabel: String,
        guardRecipient: String,
        text: String
    ): ToolResult {
        // Second check by the resolved recipient catches the same phone/chat under a different
        // spelling before any Send tap is attempted.
        if (duplicateGuard.isDuplicate(guardRecipient, text)) {
            return ToolResult(
                success = false,
                message = "This exact message to \"$recipientLabel\" was already attempted recently. Nothing was sent again; check WhatsApp before retrying.",
                evidence = "Duplicate send blocked by persistent send guard",
                errorCode = ToolErrorCode.OUTCOME_UNKNOWN,
                outcomeUnknown = true
            )
        }
        val baselineCount = accessibilityController.countVisibleMessageOccurrences(text)
        val sent = accessibilityController.tapSendButton()
        if (!sent.success) {
            return ToolResult(
                success = false,
                message = "Prepared draft for \"$recipientLabel\" in WhatsApp, but could not tap Send automatically (${sent.message}). Review and tap Send inside WhatsApp.",
                errorCode = ToolErrorCode.PLATFORM_UNSUPPORTED
            )
        }
        // ACTION_CLICK was accepted by Send; record the attempt now, never before this point.
        duplicateGuard.recordAttempt(guardRecipient, text)
        val verified = accessibilityController.verifyOutgoingMessage(
            expectedText = text,
            baselineCount = baselineCount
        )
        return if (verified) {
            ToolResult(
                success = true,
                message = "Sent message to \"$recipientLabel\" in WhatsApp.",
                evidence = "Message composer cleared and a new matching message appeared in chat history"
            )
        } else {
            ToolResult(
                success = false,
                message = "Tapped Send for \"$recipientLabel\" in WhatsApp, but delivery could not be verified on screen. Check WhatsApp before retrying.",
                evidence = "ACTION_CLICK on Send accepted; post-send UI verification inconclusive",
                errorCode = ToolErrorCode.OUTCOME_UNKNOWN,
                outcomeUnknown = true
            )
        }
    }
}
