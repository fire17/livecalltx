package com.fire17.livecalltx.dialertest

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * H2 bind-state probe only. Declared with canRetrieveWindowContent=false and no event types:
 * it never reads the screen, never performs actions, never stores anything.
 */
class ProbeAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { bound = true; CallState.changed() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* intentionally ignored */ }
    override fun onInterrupt() {}
    override fun onDestroy() { bound = false; CallState.changed(); super.onDestroy() }

    companion object { @Volatile var bound: Boolean = false }
}
