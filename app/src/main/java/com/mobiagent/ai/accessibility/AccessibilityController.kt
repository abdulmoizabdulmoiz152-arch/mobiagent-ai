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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Controls accessibility actions: tap, type, scroll, read visible text.
 * All actions are gated by the app allowlist and require explicit user approval.
 * The actual AccessibilityService is enabled by the user in Android Settings.
 */
class AccessibilityController(
    private val context: Context,
    private val prefsStore: PreferencesStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _isEnabled = MutableStateFlow(false)
    val isEnabled: StateFlow<Boolean> = _isEnabled

    private var lastEvent: AccessibilityEvent? = null
    private val eventHandlers = java.util.concurrent.ConcurrentHashMap<String, (AccessibilityEvent) -> Unit>()

    init {
        checkServiceEnabled()
    }

    fun checkServiceEnabled(): Boolean {
        val enabled = isAccessibilityServiceEnabled()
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
        context.startActivity(intent)
    }

    /** Returns the comma-separated allowlist from prefs. */
    fun allowlist(): Set<String> {
        return runCatching {
            kotlinx.coroutines.runBlocking { prefsStore.prefs.first().appAllowlist }
        }.getOrDefault("").split(",").filter { it.isNotBlank() }.toSet()
    }

    /** True if the given package is in the user allowlist. */
    fun isAllowed(packageName: String): Boolean = allowlist().contains(packageName)

    /**
     * Perform a tap on a node. Caller must have already obtained approval.
     */
    fun tapNode(node: AccessibilityNodeInfo): Boolean {
        return runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            true
        }.getOrDefault(false)
    }

    /** Type text into a node (API 28+). */
    fun typeText(node: AccessibilityNodeInfo, text: String): Boolean {
        return runCatching {
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val args = Bundle()
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
            true
        }.getOrDefault(false)
    }

    /** Scroll a node. */
    fun scrollNode(node: AccessibilityNodeInfo, backward: Boolean): Boolean {
        return runCatching {
            node.performAction(if (backward) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            true
        }.getOrDefault(false)
    }

    /** Read the visible text from a node tree. */
    fun readNode(node: AccessibilityNodeInfo): String {
        return runCatching {
            val sb = StringBuilder()
            collectText(node, sb)
            sb.toString().trim()
        }.getOrDefault("")
    }

    private fun collectText(node: AccessibilityNodeInfo, sb: StringBuilder) {
        val text = node.text
        if (text != null) sb.append(text).append(' ')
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