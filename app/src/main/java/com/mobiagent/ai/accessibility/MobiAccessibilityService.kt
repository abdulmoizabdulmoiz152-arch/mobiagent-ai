package com.mobiagent.ai.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.mobiagent.ai.AccessibilityServiceHolder

/**
 * System accessibility service. The user must enable this in Android Settings.
 * It forwards events to the AccessibilityController held by AccessibilityServiceHolder.
 */
class MobiAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.let { AccessibilityServiceHolder.controller?.onEvent(it) }
    }

    override fun onInterrupt() {
        // No persistent controller reference needed; holder is used.
    }
}