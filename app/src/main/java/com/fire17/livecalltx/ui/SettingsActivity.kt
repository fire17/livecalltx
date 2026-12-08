package com.fire17.livecalltx.ui

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.secure.DeviceStore
import com.fire17.livecalltx.secure.EnrollmentClient
import com.fire17.livecalltx.stt.Endpoint
import org.json.JSONObject

/** No key input/display/clipboard/QR. Enrollment goes directly from HTTPS to encrypted device storage. */
class SettingsActivity : Activity() {
    private lateinit var store: DeviceStore
    private lateinit var state: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store = DeviceStore(this)
        val cfg = store.config()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        fun label(text: String) { root.addView(TextView(this).apply { this.text = text; textSize = 14f }) }
        fun field(title: String, value: String): EditText {
            label(title)
            return EditText(this).apply {
                setText(value); setSingleLine(true); textDirection = View.TEXT_DIRECTION_LTR
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                root.addView(this)
            }
        }
        label("LiveCallTX • הגדרות")
        label("גרסה ראשונה: הדגמה בלבד. הרשמה ושמע אמיתי חסומים עד אישור ובדיקה.")
        val host = field("שרת APIPlan (host בלבד, ללא מפתח)", cfg.optString("host"))
        val model = field("מודל תמלול", cfg.optString("model", "gpt-4o-transcribe"))
        val rt = field("Realtime model (ריק = ללא rt)", cfg.optString("rt", "gpt-realtime-2.1"))
        label("rt עשוי להיתעלם בשרת. אין עדיין הוכחה ל-2.1. לא יוחלף מודל בשקט.")
        label("זיהוי דוברים אינו אמין בשמע מעורב. ברירת מחדל: דובר לא ידוע.")
        val calibrated = CheckBox(this).apply { text = "ניסויי: סיווג משוער לאחר כיול (עלול לטעות)"; isChecked = cfg.optBoolean("calibrated", false) }
        root.addView(calibrated)
        val rms = field("סף RMS למיקרופון קרוב (0–1)", cfg.optDouble("nearRms", 0.06).toString())
        val tilt = field("סף בהירות ספקטרלית (0–4)", cfg.optDouble("tilt", 0.2).toString())
        val info = TextView(this); root.addView(info)
        fun save(): Boolean {
            return try {
                val h = host.text.toString().trim(); if (h.isNotBlank()) Endpoint.enroll(h)
                require(model.text.toString().trim().isNotEmpty())
                val r = rms.text.toString().toDouble(); val t = tilt.text.toString().toDouble()
                require(r.isFinite() && r in 0.0..1.0 && t.isFinite() && t in 0.0..4.0)
                if (h != store.config().optString("host")) store.clearKey() // never send a saved key to a changed host
                store.saveConfig(JSONObject().put("host", h).put("model", model.text.toString().trim()).put("rt", rt.text.toString().trim())
                    .put("nearRms", r).put("tilt", t).put("calibrated", calibrated.isChecked))
                info.text = "נשמר במכשיר"; refresh(); true
            } catch (_: Exception) { info.text = "בדוק את השרת ואת ערכי הכיול"; false }
        }
        root.addView(Button(this).apply { text = "שמור הגדרות"; setOnClickListener { save() } })
        state = TextView(this); root.addView(state)
        root.addView(Button(this).apply {
            text = if (ReleaseGate.ENROLLMENT_ENABLED) "התחבר" else "התחבר • ההרשמה עוד לא פתוחה"
            isEnabled = ReleaseGate.ENROLLMENT_ENABLED
            setOnClickListener {
                if (!ReleaseGate.ENROLLMENT_ENABLED || !save()) return@setOnClickListener
                isEnabled = false
                val h = host.text.toString().trim()
                @Suppress("DEPRECATION") val version = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0"
                Thread({
                    val message = EnrollmentClient(store).connect(h, Build.MODEL, version)
                    runOnUiThread { info.text = message; isEnabled = true; refresh() }
                }, "lctx-enroll").start()
            }
        })
        root.addView(Button(this).apply { text = "התנתק"; setOnClickListener {
            store.clearKey(); refresh(); info.text = "המפתח הוסר מהמכשיר. מזהה ההתקנה נשמר; התחברות חוזרת עשויה לדרוש סיוע מהבעלים."
        } })
        root.addView(Button(this).apply { text = "חזרה"; setOnClickListener { finish() } })
        refresh(); setContentView(ScrollView(this).apply { addView(root) })
    }
    private fun refresh() { if (::state.isInitialized) state.text = if (store.key() != null) "מחובר ✓" else "לא מחובר" }
}
