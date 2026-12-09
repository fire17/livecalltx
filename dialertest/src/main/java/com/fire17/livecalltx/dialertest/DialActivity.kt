package com.fire17.livecalltx.dialertest

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.widget.TextView

/**
 * ACTION_DIAL handler (required for ROLE_DIALER). Every call — emergency numbers included — goes through
 * TelecomManager.placeCall so the platform routes it; nothing here ever blocks or filters a number.
 * The typed digits are shown only while typing (the owner's own input), never a caller's number.
 */
class DialActivity : Activity() {
    private val digits = StringBuilder()
    private lateinit var shown: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.takeIf { it.scheme == "tel" }?.schemeSpecificPart?.let { pre ->
            digits.append(pre.filter { it.isDigit() || it == '+' || it == '*' || it == '#' })
        }
        val (scroll, col) = Ui.column(this)
        Ui.text(this, col, "חייגן", 22f, bold = true)
        shown = Ui.text(this, col, "", 28f)
        for (r in listOf("123", "456", "789", "*0#")) {
            val row = Ui.row(this, col)
            for (ch in r) Ui.rowButton(this, row, ch.toString()) { digits.append(ch); draw() }
        }
        val row = Ui.row(this, col)
        Ui.rowButton(this, row, "מחק") { if (digits.isNotEmpty()) digits.setLength(digits.length - 1); draw() }
        Ui.rowButton(this, row, "+") { digits.append('+'); draw() }
        Ui.button(this, col, "חייג") { call() }
        setContentView(scroll); draw()
    }

    private fun draw() { shown.text = digits.toString() }

    private fun call() {
        if (digits.isEmpty()) return
        val tm = getSystemService(TelecomManager::class.java) ?: return
        try {
            tm.placeCall(Uri.fromParts("tel", digits.toString(), null), Bundle())
        } catch (_: SecurityException) {
            // CALL_PHONE not granted yet: ask once; he taps "חייג" again.
            requestPermissions(arrayOf(android.Manifest.permission.CALL_PHONE), 1)
        }
    }
}
