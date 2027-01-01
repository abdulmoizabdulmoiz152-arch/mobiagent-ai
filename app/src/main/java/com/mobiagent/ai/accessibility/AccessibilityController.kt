package com.mobiagent.ai.accessibility

import com.mobiagent.ai.util.FatalErrors
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mobiagent.ai.data.PreferencesStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

/** Pure safety rules for accessibility automation, unit-testable without Android. */
object AccessibilitySafety {
    private val restrictedKeywords = listOf(
        "bank", "banking", "paypal", "wallet", "payment", "upi", "authenticator",
        "password", "keyguard", "lockscreen", "otp", "crypto", "binance", "stripe"
    )

    fun isRestrictedPackage(packageName: String?): Boolean {
        val p = packageName?.lowercase().orEmpty()
        if (p.isBlank()) return false
        return restrictedKeywords.any { p.contains(it) }
    }

    fun gate(packageName: String?, allowlist: Set<String>, serviceEnabled: Boolean): String? =
        gate(packageName, allowlist, settingsEnabled = serviceEnabled, serviceConnected = serviceEnabled)

    fun gate(
        packageName: String?,
        allowlist: Set<String>,
        settingsEnabled: Boolean,
        serviceConnected: Boolean
    ): String? = when {
        !settingsEnabled && !serviceConnected ->
            "Accessibility service is not enabled in Android Settings. Enable MobiAgent in Settings > Accessibility."
        settingsEnabled && !serviceConnected ->
            "Accessibility service is enabled in Settings, but not connected yet. Wait a moment or toggle it off and on in Android Settings."
        packageName.isNullOrBlank() -> "No active app window is available."
        isRestrictedPackage(packageName) -> "Automation is blocked in banking/payment/credential apps. Please complete this step manually."
        !allowlist.contains(packageName) -> "The active app ($packageName) is not in the MobiAgent allowlist. Add it in the Apps tab first."
        else -> null
    }

    /** Exact colon-separated ComponentName parser so partial names never cause false positives. */
    fun isServiceEnabledInSettingString(
        enabledServices: String?,
        packageName: String,
        serviceClassName: String
    ): Boolean {
        if (enabledServices.isNullOrBlank()) return false
        val fullTarget = "$packageName/$serviceClassName"
        val shortTarget = if (serviceClassName.startsWith("$packageName.")) {
            "$packageName/${serviceClassName.removePrefix(packageName)}"
        } else fullTarget
        return enabledServices.split(':').any { entry ->
            val trimmed = entry.trim()
            trimmed.equals(fullTarget, ignoreCase = true) ||
                trimmed.equals(shortTarget, ignoreCase = true)
        }
    }
}

data class AccessibilitySnapshot(
    val packageName: String,
    val text: String,
    val nodeCount: Int,
    val editableNodeCount: Int
)

data class AccessibilityActionResult(
    val success: Boolean,
    val message: String,
    val evidence: String = ""
)

/**
 * Executes user-approved accessibility actions in allowlisted apps only:
 * read visible text, find/tap, type into an editable field, scroll, and back.
 * The AccessibilityService itself is enabled by the user in Android Settings.
 */
class AccessibilityController(
    private val context: Context,
    private val prefsStore: PreferencesStore
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled

    private val _isEnabledInSettings = MutableStateFlow(false)
    val isEnabledInSettings: StateFlow<Boolean> = _isEnabledInSettings

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected

    private var lastEvent: AccessibilityEvent? = null
    private val eventHandlers = ConcurrentHashMap<String, (AccessibilityEvent) -> Unit>()

    init {
        checkServiceEnabled()
    }

    fun checkServiceEnabled(): Boolean {
        val inSettings = isAccessibilityServiceEnabled()
        val connected = MobiAccessibilityService.instance != null
        _isEnabledInSettings.value = inSettings
        _isConnected.value = connected
        val enabled = inSettings || connected
        _isEnabled.value = enabled
        return enabled
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val services = FatalErrors.runCatchingNonFatal {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull()
        val serviceClass = "${context.packageName}.accessibility.MobiAccessibilityService"
        if (AccessibilitySafety.isServiceEnabledInSettingString(services, context.packageName, serviceClass)) {
            return true
        }
        // Fallback via ComponentName normalization in case OEM formatted the string differently.
        val target = ComponentName(context.packageName, serviceClass)
        return services?.split(':')?.any { raw ->
            FatalErrors.runCatchingNonFatal { ComponentName.unflattenFromString(raw.trim()) == target }.getOrDefault(false)
        } == true
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        FatalErrors.runCatchingNonFatal { context.startActivity(intent) }
    }

    suspend fun allowlist(): Set<String> =
        FatalErrors.runCatchingNonFatal { prefsStore.prefs.first().allowedPackages }.getOrDefault(emptySet())

    fun allowlistBlocking(): Set<String> =
        FatalErrors.runCatchingNonFatal { kotlinx.coroutines.runBlocking { allowlist() } }.getOrDefault(emptySet())

    fun isAllowed(packageName: String): Boolean = allowlistBlocking().contains(packageName)

    private fun activeRoot(): AccessibilityNodeInfo? = MobiAccessibilityService.instance?.activeRoot()

    fun activePackage(): String? = FatalErrors.runCatchingNonFatal { activeRoot()?.packageName?.toString() }.getOrNull()

    fun isServiceConnected(): Boolean = MobiAccessibilityService.instance != null

    suspend fun checkGate(packageName: String?): String? {
        checkServiceEnabled()
        return AccessibilitySafety.gate(
            packageName = packageName,
            allowlist = allowlist(),
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value
        )
    }

    /**
     * Waits for the accessibility service to report one of [packages] as the active window.
     * Used after launching an app so subsequent automated taps never run against the old window.
     */
    suspend fun awaitForegroundPackage(
        packages: Set<String>,
        timeoutMs: Long = FOREGROUND_WAIT_MS,
        pollMs: Long = 150L
    ): Boolean {
        if (packages.isEmpty()) return false
        if (!checkServiceEnabled()) return false
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val pkg = activePackage()
            if (pkg != null && pkg in packages) return true
            if (SystemClock.uptimeMillis() >= deadline) return false
            delay(pollMs)
        }
    }

    /**
     * Waits briefly for the active window root to exist and passes it through the allowlist gate.
     * A definitive gate failure (disabled service, restricted app, non-allowlisted package) is
     * returned immediately; a missing root is retried until [timeoutMs].
     */
    private suspend fun awaitRootWithGate(
        allow: Set<String>,
        settingsEnabled: Boolean,
        serviceConnected: Boolean,
        timeoutMs: Long = NODE_WAIT_MS
    ): Pair<AccessibilityNodeInfo?, String?> {
        if (!settingsEnabled && !serviceConnected) {
            return null to AccessibilitySafety.gate(null, allow, settingsEnabled, serviceConnected)
        }
        if (settingsEnabled && !serviceConnected) {
            return null to AccessibilitySafety.gate(null, allow, settingsEnabled, serviceConnected)
        }
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val root = activeRoot()
            if (root != null) {
                val pkg = root.packageName?.toString()
                val gate = AccessibilitySafety.gate(pkg, allow, settingsEnabled, serviceConnected)
                if (gate != null) return null to gate
                return root to null
            }
            if (SystemClock.uptimeMillis() >= deadline) {
                return null to "No active window is available. Open an allowlisted app first."
            }
            delay(120L)
        }
    }

    /** Read the currently visible accessibility tree without storing it. */
    suspend fun snapshot(): Pair<AccessibilitySnapshot?, String?> {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, rootError) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value,
            timeoutMs = 1_200L
        )
        if (root == null) return null to (rootError ?: "No active window is available.")
        val pkg = root.packageName?.toString()
        val sb = StringBuilder()
        var nodeCount = 0
        var editableCount = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (nodeCount >= 400 || sb.length >= 4000) return
            nodeCount++
            if (node.isEditable) editableCount++
            val isPassword = FatalErrors.runCatchingNonFatal { node.isPassword }.getOrDefault(false)
            val text = if (isPassword) "[password field hidden]" else node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = FatalErrors.runCatchingNonFatal { node.hintText?.toString()?.trim().orEmpty() }.getOrDefault("")
            val shortId = node.viewIdResourceName?.substringAfterLast("/")?.take(32).orEmpty()
            val label = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                hint.isNotEmpty() -> "(hint: $hint)"
                else -> ""
            }
            val tags = buildList {
                if (node.isEditable) add("editable")
                if (node.isClickable) add("clickable")
                if (node.isScrollable) add("scrollable")
                if (shortId.isNotEmpty() && (node.isClickable || node.isEditable || label.isNotEmpty())) add("id=$shortId")
            }
            if (label.isNotEmpty() || tags.contains("editable")) {
                repeat(depth.coerceAtMost(4)) { sb.append(' ') }
                sb.append(label.ifEmpty { "(input)" })
                if (tags.isNotEmpty()) sb.append(" [").append(tags.joinToString(",")).append("]")
                sb.append('\n')
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }
        FatalErrors.runCatchingNonFatal { visit(root, 0) }
        val snapshot = AccessibilitySnapshot(
            packageName = pkg.orEmpty(),
            text = sb.toString().trim().take(4000),
            nodeCount = nodeCount,
            editableNodeCount = editableCount
        )
        return snapshot to null
    }

    private fun findNodes(root: AccessibilityNodeInfo, target: String, byViewId: Boolean): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo) {
            if (found.size >= 20) return
            val matches = if (byViewId) {
                node.viewIdResourceName?.endsWith(target) == true || node.viewIdResourceName == target
            } else {
                node.text?.toString()?.contains(target, ignoreCase = true) == true ||
                    node.contentDescription?.toString()?.contains(target, ignoreCase = true) == true
            }
            if (matches) found += node
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child)
            }
        }
        visit(root)
        return found
    }

    private fun findClickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable || current.isCheckable) return current
            current = current.parent
            depth++
        }
        return null
    }

    /** Find a visible node by text/content description or view id and click it, polling briefly for async UI. */
    suspend fun tap(target: String, byViewId: Boolean = false): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val settingsOn = _isEnabledInSettings.value
        val connected = _isConnected.value
        if (!connected) {
            return AccessibilityActionResult(false, AccessibilitySafety.gate(null, allow, settingsOn, false).orEmpty())
        }
        val deadline = SystemClock.uptimeMillis() + NODE_WAIT_MS
        var lastError = "No active window is available."
        while (true) {
            val root = activeRoot()
            if (root != null) {
                val pkg = root.packageName?.toString()
                AccessibilitySafety.gate(pkg, allow, settingsOn, connected)?.let {
                    return AccessibilityActionResult(false, it)
                }
                val matches = findNodes(root, target, byViewId)
                if (matches.isNotEmpty()) {
                    val clickable = matches.mapNotNull { findClickable(it) }.distinctBy { System.identityHashCode(it) }
                    if (clickable.size > 1) {
                        // Multiple identical matches: tap only if a single actionable node is unambiguous.
                        return AccessibilityActionResult(false, "Multiple matching controls found for \"$target\". Please clarify or use a view id.")
                    }
                    val node = clickable.firstOrNull() ?: matches.firstOrNull()
                    if (node == null) {
                        lastError = "Target control is not actionable."
                    } else {
                        val ok = FatalErrors.runCatchingNonFatal { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                        if (ok) {
                            return AccessibilityActionResult(true, "Tapped \"$target\" in $pkg.", "ACTION_CLICK accepted by node")
                        }
                        lastError = "The control \"$target\" did not accept a tap action."
                    }
                } else {
                    lastError = "Could not find \"$target\" on screen. Nothing was tapped."
                }
            } else {
                lastError = "No active window is available."
            }
            if (SystemClock.uptimeMillis() >= deadline) return AccessibilityActionResult(false, lastError)
            delay(150L)
        }
    }

    /** Type text into an editable node, optionally selected by hint/label, polling briefly for async UI. */
    suspend fun typeText(target: String?, text: String): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val settingsOn = _isEnabledInSettings.value
        val connected = _isConnected.value
        if (!connected) {
            return AccessibilityActionResult(false, AccessibilitySafety.gate(null, allow, settingsOn, false).orEmpty())
        }
        val deadline = SystemClock.uptimeMillis() + NODE_WAIT_MS
        var lastError = "No active window is available."
        while (true) {
            val root = activeRoot()
            if (root != null) {
                val pkg = root.packageName?.toString()
                AccessibilitySafety.gate(pkg, allow, settingsOn, connected)?.let {
                    return AccessibilityActionResult(false, it)
                }
                val node: AccessibilityNodeInfo? = if (target.isNullOrBlank()) {
                    findFirstEditable(root)
                } else {
                    findNodes(root, target, false).firstOrNull { it.isEditable }
                        ?: findNodes(root, target, false).firstOrNull()?.let { findEditableChild(it) }
                }
                if (node == null) {
                    lastError = "No editable field found${if (target != null) " for \"$target\"" else ""}."
                } else {
                    val ok = FatalErrors.runCatchingNonFatal {
                        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                        }
                        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }.getOrDefault(false)
                    if (ok) {
                        return AccessibilityActionResult(true, "Entered text into a field in $pkg.", "ACTION_SET_TEXT accepted")
                    }
                    lastError = "The field did not accept text input."
                }
            } else {
                lastError = "No active window is available."
            }
            if (SystemClock.uptimeMillis() >= deadline) return AccessibilityActionResult(false, lastError)
            delay(150L)
        }
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isEditable) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            findFirstEditable(child)?.let { return it }
        }
        return null
    }

    private fun findEditableChild(node: AccessibilityNodeInfo): AccessibilityNodeInfo? = findFirstEditable(node)

    suspend fun scroll(backward: Boolean): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, rootError) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value
        )
        if (root == null) return AccessibilityActionResult(false, rootError ?: "No active window is available.")
        val pkg = root.packageName?.toString()
        val scrollable = findScrollable(root) ?: root
        val action = if (backward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val ok = FatalErrors.runCatchingNonFatal { scrollable.performAction(action) }.getOrDefault(false)
        return if (ok) {
            AccessibilityActionResult(true, "Scrolled ${if (backward) "up" else "down"} in $pkg.", "Scroll action accepted")
        } else {
            AccessibilityActionResult(false, "This screen could not be scrolled.")
        }
    }

    /** Navigates back one screen using the system Accessibility global back action. */
    suspend fun pressBack(): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, rootError) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value
        )
        if (root == null) return AccessibilityActionResult(false, rootError ?: "No active window is available.")
        val pkg = root.packageName?.toString()
        val service = MobiAccessibilityService.instance
            ?: return AccessibilityActionResult(false, "Accessibility service is not connected.")
        val ok = service.performBack()
        return if (ok) {
            AccessibilityActionResult(true, "Pressed Back in $pkg.", "GLOBAL_ACTION_BACK accepted")
        } else {
            AccessibilityActionResult(false, "Android rejected the Back action.")
        }
    }

    private fun findScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findScrollable(child)?.let { return it }
        }
        return null
    }

    /** Semantically locates and taps a Search button or search bar in an allowlisted app. */
    suspend fun tapSearchControl(): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, rootError) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value
        )
        if (root == null) return AccessibilityActionResult(false, rootError ?: "No active window is available.")
        val pkg = root.packageName?.toString()
        val candidate = findFirstMatching(root) { node ->
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val hint = FatalErrors.runCatchingNonFatal { node.hintText?.toString()?.lowercase().orEmpty() }.getOrDefault("")
            id.endsWith("menuitem_search") || id.endsWith("search_bar") || id.endsWith("search_btn") ||
                id.endsWith("search_src_text") || id.endsWith(":id/search") ||
                desc == "search" || desc.contains("meta ai or search") || desc.contains("search chats") ||
                text.contains("ask meta ai or search") || hint.contains("search")
        }
        if (candidate == null) {
            return AccessibilityActionResult(false, "Could not locate a Search control in $pkg.")
        }
        val clickable = findClickable(candidate) ?: candidate
        val ok = FatalErrors.runCatchingNonFatal { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        return if (ok) {
            AccessibilityActionResult(true, "Opened Search in $pkg.", "Semantic search control clicked")
        } else {
            AccessibilityActionResult(false, "Found Search control in $pkg, but click failed.")
        }
    }

    /** Reads visible non-editable chat/list row titles matching [query] for contact disambiguation. */
    suspend fun findMatchingChatTitles(query: String): List<String> {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, _) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value,
            timeoutMs = 1_500L
        )
        if (root == null || query.isBlank()) return emptyList()
        val hintedTitles = ArrayList<String>()
        val fallbackTitles = ArrayList<String>()
        fun visit(node: AccessibilityNodeInfo) {
            if (!node.isEditable) {
                val text = node.text?.toString()?.trim().orEmpty()
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                // Never treat the search field/bar itself as a chat row result.
                val isSearchControl = id.contains("search_src_text") || id.contains("search_bar") ||
                    id.contains("search_field") || id.contains("search_view")
                val titleHint = id.contains("contact_name") || id.contains("row_name") ||
                    id.contains("conversation") || id.contains("chat_title") ||
                    (id.contains("title") && !id.contains("toolbar")) ||
                    (id.contains("name") && !id.contains("status"))
                if (!isSearchControl &&
                    text.isNotEmpty() &&
                    ChatTitleMatcher.isLikelyChatTitle(text, query, titleHint) &&
                    ChatTitleMatcher.matches(query, text)
                ) {
                    val bucket = if (titleHint) hintedTitles else fallbackTitles
                    if (bucket.size < 8) bucket += text
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child)
            }
        }
        FatalErrors.runCatchingNonFatal { visit(root) }
        // Preserve duplicate rows: two chats with the same visible name are ambiguous and must
        // stop the workflow rather than silently choosing the first one.
        return if (hintedTitles.isNotEmpty()) hintedTitles else fallbackTitles
    }

    /** Types into a messaging input field (matching WhatsApp entry/Message hint when available). */
    suspend fun typeIntoMessageInput(text: String): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, rootError) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value
        )
        if (root == null) return AccessibilityActionResult(false, rootError ?: "No active window is available.")
        val pkg = root.packageName?.toString()
        val preferred = findFirstMatching(root) { node ->
            if (!node.isEditable) return@findFirstMatching false
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val hint = FatalErrors.runCatchingNonFatal { node.hintText?.toString()?.lowercase().orEmpty() }.getOrDefault("")
            id.endsWith("entry") || hint.contains("message") || hint.contains("type a")
        } ?: findFirstEditable(root)
        if (preferred == null) {
            return AccessibilityActionResult(false, "Could not find a message input field in $pkg.")
        }
        val ok = typeTextNode(preferred, text)
        return if (ok) {
            AccessibilityActionResult(true, "Entered message draft in $pkg.", "ACTION_SET_TEXT accepted")
        } else {
            AccessibilityActionResult(false, "The message input field did not accept text in $pkg.")
        }
    }

    /** Locates and taps the Send button semantically (contentDescription "Send" or view id ending "send"). */
    suspend fun tapSendButton(): AccessibilityActionResult {
        val allow = allowlist()
        checkServiceEnabled()
        val (root, rootError) = awaitRootWithGate(
            allow = allow,
            settingsEnabled = _isEnabledInSettings.value,
            serviceConnected = _isConnected.value,
            timeoutMs = 1_500L
        )
        if (root == null) return AccessibilityActionResult(false, rootError ?: "No active window is available.")
        val pkg = root.packageName?.toString()
        val sendNode = findFirstMatching(root) { node ->
            val id = node.viewIdResourceName?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            (id.endsWith(":id/send") || id.endsWith("send_btn") || desc == "send") &&
                (node.isClickable || node.parent?.isClickable == true)
        }
        if (sendNode == null) {
            return AccessibilityActionResult(false, "Could not find Send button in $pkg.")
        }
        val clickable = findClickable(sendNode) ?: sendNode
        val ok = FatalErrors.runCatchingNonFatal { clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        return if (ok) {
            AccessibilityActionResult(true, "Tapped Send in $pkg.", "ACTION_CLICK accepted by Send button")
        } else {
            AccessibilityActionResult(false, "Send button in $pkg did not accept click.")
        }
    }

    /** Counts currently visible non-editable text nodes matching [expectedText]. */
    suspend fun countVisibleMessageOccurrences(expectedText: String): Int {
        if (expectedText.isBlank()) return 0
        val root = activeRoot() ?: return 0
        return OutgoingMessageVerifier.countVisibleMatches(collectVisibleTexts(root), expectedText)
    }

    private fun collectVisibleTexts(root: AccessibilityNodeInfo): List<String> {
        val texts = ArrayList<String>()
        fun visit(node: AccessibilityNodeInfo) {
            if (texts.size >= 600) return
            if (!node.isEditable) {
                val value = node.text?.toString()?.trim().orEmpty()
                if (value.isNotEmpty()) texts += value
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child)
            }
        }
        visit(root)
        return texts
    }

    /**
     * Independently verifies that the composer is empty AND one additional exact/near-exact
     * copy of [expectedText] became visible in chat history compared with [baselineCount]
     * captured before tapping Send. This prevents an older identical message from passing.
     */
    suspend fun verifyOutgoingMessage(
        expectedText: String,
        timeoutMs: Long = 2_500L,
        baselineCount: Int = 0
    ): Boolean {
        val target = expectedText.trim()
        if (target.isEmpty()) return false
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val root = activeRoot()
            if (root != null) {
                val inputNode = findFirstMatching(root) { node ->
                    node.isEditable && (
                        node.viewIdResourceName?.lowercase()?.endsWith("entry") == true ||
                            FatalErrors.runCatchingNonFatal { node.hintText?.toString()?.lowercase()?.contains("message") == true }.getOrDefault(false)
                        )
                }
                val inputText = inputNode?.text?.toString().orEmpty()
                val inputCleared = OutgoingMessageVerifier.inputFieldCleared(inputText)
                val visible = collectVisibleTexts(root)
                if (OutgoingMessageVerifier.verifyWithBaseline(
                        inputCleared = inputCleared,
                        expectedText = target,
                        baselineCount = baselineCount,
                        visibleTextsAfter = visible
                    )
                ) return true
            }
            if (SystemClock.uptimeMillis() >= deadline) return false
            delay(200L)
        }
    }

    private fun findFirstMatching(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (FatalErrors.runCatchingNonFatal { predicate(root) }.getOrDefault(false)) return root
        for (i in 0 until root.childCount) {
            val child = root.getChild(i) ?: continue
            findFirstMatching(child, predicate)?.let { return it }
        }
        return null
    }

    /** Perform a tap on a node. Caller must have already obtained approval. */
    fun tapNode(node: AccessibilityNodeInfo): Boolean =
        FatalErrors.runCatchingNonFatal { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)

    fun typeTextNode(node: AccessibilityNodeInfo, text: String): Boolean =
        FatalErrors.runCatchingNonFatal {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)

    fun scrollNode(node: AccessibilityNodeInfo, backward: Boolean): Boolean =
        FatalErrors.runCatchingNonFatal {
            node.performAction(if (backward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        }.getOrDefault(false)

    fun readNode(node: AccessibilityNodeInfo): String = FatalErrors.runCatchingNonFatal {
        val sb = StringBuilder()
        collectText(node, sb)
        sb.toString().trim()
    }.getOrDefault("")

    private fun collectText(node: AccessibilityNodeInfo, sb: StringBuilder) {
        node.text?.let { sb.append(it).append(' ') }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectText(child, sb)
        }
    }

    fun onEvent(event: AccessibilityEvent) {
        lastEvent = event
        eventHandlers.values.forEach { it(event) }
        checkServiceEnabled()
    }

    fun registerEventHandler(key: String, handler: (AccessibilityEvent) -> Unit) {
        eventHandlers[key] = handler
    }

    fun unregisterEventHandler(key: String) {
        eventHandlers.remove(key)
    }

    companion object {
        const val NODE_WAIT_MS = 2_500L
        const val FOREGROUND_WAIT_MS = 6_000L
    }
}
