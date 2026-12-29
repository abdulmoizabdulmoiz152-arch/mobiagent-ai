package com.mobiagent.ai.accessibility

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mobiagent.ai.data.PreferencesStore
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

    fun gate(packageName: String?, allowlist: Set<String>, serviceEnabled: Boolean): String? = when {
        !serviceEnabled -> "Accessibility service is not enabled. Enable it in Android Settings."
        packageName.isNullOrBlank() -> "No active app window is available."
        isRestrictedPackage(packageName) -> "Automation is blocked in banking/payment/credential apps. Please complete this step manually."
        !allowlist.contains(packageName) -> "The active app ($packageName) is not in the MobiAgent allowlist. Add it in Settings first."
        else -> null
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

    private var lastEvent: AccessibilityEvent? = null
    private val eventHandlers = ConcurrentHashMap<String, (AccessibilityEvent) -> Unit>()

    init {
        checkServiceEnabled()
    }

    fun checkServiceEnabled(): Boolean {
        val enabled = isAccessibilityServiceEnabled() || MobiAccessibilityService.instance != null
        _isEnabled.value = enabled
        return enabled
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val services = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )
        return services != null && services.contains("${context.packageName}/.accessibility.MobiAccessibilityService")
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        runCatching { context.startActivity(intent) }
    }

    suspend fun allowlist(): Set<String> =
        runCatching { prefsStore.prefs.first().allowedPackages }.getOrDefault(emptySet())

    fun allowlistBlocking(): Set<String> =
        runCatching { kotlinx.coroutines.runBlocking { allowlist() } }.getOrDefault(emptySet())

    fun isAllowed(packageName: String): Boolean = allowlistBlocking().contains(packageName)

    private fun activeRoot(): AccessibilityNodeInfo? = MobiAccessibilityService.instance?.activeRoot()

    suspend fun checkGate(packageName: String?): String? =
        AccessibilitySafety.gate(packageName, allowlist(), checkServiceEnabled())

    /** Read the currently visible accessibility tree without storing it. */
    suspend fun snapshot(): Pair<AccessibilitySnapshot?, String?> {
        val root = activeRoot() ?: return null to "No active window is available. Open an allowlisted app first."
        val pkg = root.packageName?.toString()
        AccessibilitySafety.gate(pkg, allowlist(), checkServiceEnabled())?.let { return null to it }
        val sb = StringBuilder()
        var nodeCount = 0
        var editableCount = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (nodeCount >= 400 || sb.length >= 4000) return
            nodeCount++
            if (node.isEditable) editableCount++
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = when {
                text.isNotEmpty() -> text
                desc.isNotEmpty() -> desc
                else -> ""
            }
            if (label.isNotEmpty()) {
                repeat(depth.coerceAtMost(4)) { sb.append(' ') }
                sb.append(label).append('\n')
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                visit(child, depth + 1)
            }
        }
        runCatching { visit(root, 0) }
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

    /** Find a visible node by text/content description or view id and click it. */
    suspend fun tap(target: String, byViewId: Boolean = false): AccessibilityActionResult {
        val root = activeRoot() ?: return AccessibilityActionResult(false, "No active window is available.")
        val pkg = root.packageName?.toString()
        AccessibilitySafety.gate(pkg, allowlist(), checkServiceEnabled())?.let {
            return AccessibilityActionResult(false, it)
        }
        val matches = findNodes(root, target, byViewId)
        if (matches.isEmpty()) {
            return AccessibilityActionResult(false, "Could not find \"$target\" on screen. Nothing was tapped.")
        }
        val clickable = matches.mapNotNull { findClickable(it) }.distinctBy { System.identityHashCode(it) }
        if (clickable.size > 1) {
            // Multiple identical matches: tap only if a single actionable node is unambiguous.
            return AccessibilityActionResult(false, "Multiple matching controls found for \"$target\". Please clarify or use a view id.")
        }
        val node = clickable.firstOrNull() ?: matches.firstOrNull()
        if (node == null) return AccessibilityActionResult(false, "Target control is not actionable.")
        val ok = runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
        return if (ok) {
            AccessibilityActionResult(true, "Tapped \"$target\" in $pkg.", "ACTION_CLICK accepted by node")
        } else {
            AccessibilityActionResult(false, "The control \"$target\" did not accept a tap action.")
        }
    }

    /** Type text into an editable node, optionally selected by hint/label. */
    suspend fun typeText(target: String?, text: String): AccessibilityActionResult {
        val root = activeRoot() ?: return AccessibilityActionResult(false, "No active window is available.")
        val pkg = root.packageName?.toString()
        AccessibilitySafety.gate(pkg, allowlist(), checkServiceEnabled())?.let {
            return AccessibilityActionResult(false, it)
        }
        val node: AccessibilityNodeInfo? = if (target.isNullOrBlank()) {
            findFirstEditable(root)
        } else {
            findNodes(root, target, false).firstOrNull { it.isEditable } ?: findNodes(root, target, false).firstOrNull()?.let { findEditableChild(it) }
        }
        if (node == null) {
            return AccessibilityActionResult(false, "No editable field found${if (target != null) " for \"$target\"" else ""}.")
        }
        val ok = runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        return if (ok) {
            AccessibilityActionResult(true, "Entered text into a field in $pkg.", "ACTION_SET_TEXT accepted")
        } else {
            AccessibilityActionResult(false, "The field did not accept text input.")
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
        val root = activeRoot() ?: return AccessibilityActionResult(false, "No active window is available.")
        val pkg = root.packageName?.toString()
        AccessibilitySafety.gate(pkg, allowlist(), checkServiceEnabled())?.let {
            return AccessibilityActionResult(false, it)
        }
        val scrollable = findScrollable(root) ?: root
        val action = if (backward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val ok = runCatching { scrollable.performAction(action) }.getOrDefault(false)
        return if (ok) {
            AccessibilityActionResult(true, "Scrolled ${if (backward) "up" else "down"} in $pkg.", "Scroll action accepted")
        } else {
            AccessibilityActionResult(false, "This screen could not be scrolled.")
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

    /** Perform a tap on a node. Caller must have already obtained approval. */
    fun tapNode(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)

    fun typeTextNode(node: AccessibilityNodeInfo, text: String): Boolean =
        runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)

    fun scrollNode(node: AccessibilityNodeInfo, backward: Boolean): Boolean =
        runCatching {
            node.performAction(if (backward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        }.getOrDefault(false)

    fun readNode(node: AccessibilityNodeInfo): String = runCatching {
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
}
