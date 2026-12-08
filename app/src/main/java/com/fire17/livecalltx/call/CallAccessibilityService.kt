package com.fire17.livecalltx.call

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/** From CallREC/CaptureAccess: binding only, no UI scraping and NEVER starts capture. OEM policy
 * can still silence mic capture; a bound service is not a promise of far-end access. */
class CallAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { bound = true }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onUnbind(intent: Intent?): Boolean { bound = false; return super.onUnbind(intent) }
    override fun onDestroy() { bound = false; super.onDestroy() }
    companion object { @Volatile var bound = false; private set }
}
