package com.fire17.livecalltx.call

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * v0.4.0: the transcription engine picker, moved OFF the call screen into Settings → תמלול (owner: no tech text on the
 * call screen). Same behaviour as v0.3.13's segmented toggle: remembered across calls, applies to a running call.
 */
object EnginePicker {
    private fun dp(a: Activity, v: Int) = CallScreenView.dp(a, v)

    fun view(a: Activity, dark: Boolean, ink: Int, sub: Int): View {
        val accent = if (dark) 0xFF3D7DD8.toInt() else 0xFF16498C.toInt()
        val track = if (dark) 0xFF253140.toInt() else 0xFFDCE4F0.toInt()
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(a, 3), dp(a, 3), dp(a, 3), dp(a, 3))
            background = GradientDrawable().apply { cornerRadius = dp(a, 16).toFloat(); setColor(track) }
        }
        val segs = HashMap<ModelChoice, TextView>()
        fun paint() {
            val cur = ModelChoice.get(a)
            segs.forEach { (c, v) ->
                val on = c == cur
                v.setTextColor(if (on) Color.WHITE else if (c.available) ink else sub)
                v.alpha = if (c.available) 1f else 0.55f
                v.background = if (on) GradientDrawable().apply { cornerRadius = dp(a, 13).toFloat(); setColor(accent) } else null
            }
        }
        ModelChoice.values().forEach { c ->
            val v = TextView(a).apply {
                text = c.label
                textSize = 15f; setPadding(dp(a, 14), dp(a, 10), dp(a, 14), dp(a, 10))
                isEnabled = c.available; contentDescription = if (c.available) c.label else "${c.label}, בקרוב"
                setOnClickListener {
                    // v0.3.6: the one-line disclosure, once, on the first pick of Live (owner AC812DF3).
                    if (c == ModelChoice.LIVE && ModelChoice.needsDisclosure(a)) {
                        ModelChoice.disclosed(a)
                        runCatching { android.widget.Toast.makeText(a, ModelChoice.DISCLOSURE, android.widget.Toast.LENGTH_LONG).show() }
                    }
                    if (ModelChoice.set(a, c)) {
                        paint()
                        // Applies to the call now (both sides reconnect cleanly) or to a call starting right after.
                        runCatching { a.startService(android.content.Intent(a, CallWatchService::class.java).setAction(CallWatchService.ENGINE_CHANGED)) }
                    }
                }
            }
            segs[c] = v; box.addView(v)
        }
        paint()
        return box
    }
}
