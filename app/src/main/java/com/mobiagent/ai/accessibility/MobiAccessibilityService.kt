package com.mobiagent.ai.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.mobiagent.ai.AccessibilityServiceHolder

/**
 * System accessibility service. The user must explicitly enable it in Android Settings.
 * It exposes the active window root only while a task needs it; no continuous scraping.
 */
class MobiAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AccessibilityServiceHolder.controller?.checkServiceEnabled()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.let { AccessibilityServiceHolder.controller?.onEvent(it) }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        AccessibilityServiceHolder.controller?.checkServiceEnabled()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        AccessibilityServiceHolder.controller?.checkServiceEnabled()
        super.onDestroy()
    }

    fun activeRoot(): AccessibilityNodeInfo? {
        val direct = runCatching { rootInActiveWindow }.getOrNull()
        if (direct != null) return direct
        // Fallback to the focused/active window when rootInActiveWindow is temporarily null
        // during an app transition (common right after a launch intent).
        return runCatching {
            val all = windows
            val preferred = all.firstOrNull { it.isActive || it.isFocused } ?: all.firstOrNull()
            preferred?.root
        }.getOrNull()
    }

    fun performBack(): Boolean = runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)

    companion object {
        @Volatile
        var instance: MobiAccessibilityService? = null
            private set
    }
}
