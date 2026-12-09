package com.fire17.livecalltx.dialertest

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tiny framework-only view helpers (no libraries). */
object Ui {
    fun column(a: Activity): Pair<ScrollView, LinearLayout> {
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            val p = (16 * a.resources.displayMetrics.density).toInt(); setPadding(p, p, p, p)
        }
        val scroll = ScrollView(a).apply { addView(col) }
        return scroll to col
    }

    fun text(a: Activity, parent: LinearLayout, s: String, size: Float = 16f, bold: Boolean = false): TextView =
        TextView(a).apply {
            text = s; textSize = size; textDirection = View.TEXT_DIRECTION_RTL
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 8, 0, 8); parent.addView(this)
        }

    fun button(a: Activity, parent: LinearLayout, s: String, onClick: () -> Unit): Button =
        Button(a).apply { text = s; isAllCaps = false; setOnClickListener { onClick() }; parent.addView(this) }

    fun row(a: Activity, parent: LinearLayout): LinearLayout =
        LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; parent.addView(this) }

    fun rowButton(a: Activity, row: LinearLayout, s: String, onClick: () -> Unit): Button =
        Button(a).apply {
            text = s; isAllCaps = false; setOnClickListener { onClick() }
            row.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
}

/** Live status flags (main thread). */
object Status {
    fun roleHeld(c: Context): Boolean =
        c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true

    fun recordAudio(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun a11yBound(): Boolean = ProbeAccessibilityService.bound

    fun yes(b: Boolean) = if (b) "כן ✅" else "לא ❌"

    fun lines(c: Context): String =
        "החייגן המוגדר כברירת מחדל: ${yes(roleHeld(c))}\n" +
        "שירות נגישות מחובר: ${yes(a11yBound())}\n" +
        "הרשאת מיקרופון: ${yes(recordAudio(c))}"
}
