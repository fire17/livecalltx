package com.fire17.livecalltx.dialertest

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager

/** Result screen: numbers and labels only, Share (text), delete, hand the dialer role back. */
class ResultActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val (scroll, col) = Ui.column(this)
        Ui.text(this, col, "תוצאות המדידה", 22f, bold = true)
        val text = Measurement.shareText
        if (text == null) {
            Ui.text(this, col, "אין תוצאות.")
        } else {
            val best = ShareText.best(Measurement.runs)
            Ui.text(this, col, if (best == null) "דלתא (ב׳ פחות א׳): לא נמדדה"
                else "הדלתא הגבוהה: ${Scoring.num(best.second)} dB · ${Sources.name(best.first)} · ${Scoring.captureClass(best.second).name}", 18f, bold = true)
            Ui.text(this, col, "≥10 dB = לכידה · 3–10 dB = חלש · <3 dB = אין לכידה", 14f)
            Ui.text(this, col, text, 13f)
            Ui.button(this, col, "שתף (טקסט בלבד)") {
                startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, text), "שתף"))
            }
        }
        Ui.button(this, col, "מחק תוצאות") { Measurement.clear(); finish() }
        Ui.button(this, col, "החזר לחייגן של סמסונג") {
            try { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
            catch (_: Throwable) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
        setContentView(scroll)
    }
}
