package com.fire17.livecalltx.ui

import android.content.Context
import com.fire17.livecalltx.call.CallAccessibilityService
import com.fire17.livecalltx.call.CaptureHub
import com.fire17.livecalltx.shizu.tap.CallAudioTap

/** v0.3.4: the raw technical status, ONLY in Settings → כלים למפתחים (never on the main screen). Labels + booleans. */
object DevStatus {
    fun text(ctx: Context): String = listOf(
        "Shizuku: ${CallAudioTap.shizukuState(ctx).name}",
        "capture: ${CaptureHub.owner?.name ?: "idle"} ${CaptureHub.liveShape?.name ?: ""}".trim(),
        "A11Y: ${if (CallAccessibilityService.bound) "bound" else "off"}",
        "auto-start: ${com.fire17.livecalltx.call.AutoStart.enabled(ctx)}",
        "model: ${com.fire17.livecalltx.call.ModelChoice.get(ctx).name}",
    ).joinToString("\n")
}
