package com.fire17.livecalltx.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.calibration.CalibrationActivity
import com.fire17.livecalltx.calibration.CalibrationStore
import com.fire17.livecalltx.link.GenieLinkActivity
import com.fire17.livecalltx.link.LinkService
import com.fire17.livecalltx.secure.DeviceStore
import com.fire17.livecalltx.secure.ManualKey
import com.fire17.livecalltx.stt.ConnectionCheck
import org.json.JSONObject

/** Native user-entered key only; never retrieve clipboard data or redisplay the saved credential. */
class SettingsActivity : Activity() {
    private lateinit var store: DeviceStore
    private lateinit var state: TextView
    private lateinit var keyInput: EditText
    private var connectionCheck: ConnectionCheck? = null
    private var disposed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fire17.livecalltx.keyoffer.KeyOfferHost.attach(this)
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
        label("מפתח ידני ובדיקת חיבור ללא שמע בלבד. הרשמה ושמע אמיתי עדיין חסומים.")
        val host = field("שרת APIPlan (host בלבד, ללא מפתח)", cfg.optString("host"))
        keyInput = field("מפתח APIPlan — הקלד או הדבק ביוזמתך", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            isSaveEnabled = false // never include a draft credential in Activity saved state
        }
        label("מפתח חדש יחליף את השמור רק בשמירה. שדה ריק שומר על המפתח הקיים אם השרת לא השתנה. שינוי שרת מסיר את המפתח הישן.")
        val model = field("מודל תמלול מבוקש", cfg.optString("model", "gpt-4o-transcribe"))
        val rt = field("Realtime מבוקש (ריק = ללא rt)", cfg.optString("rt", "gpt-realtime-2.1"))
        label("תעבורה מבוקשת: APIPlan WebSocket מאובטח. מודל מאושר בשרת: לא ידוע.")
        label("rt עשוי להיתעלם בשרת. אין עדיין הוכחה ל-2.1. לא יוחלף מודל בשקט.")
        label("זיהוי דוברים אינו אמין בשמע מעורב. ברירת מחדל: דובר לא ידוע.")
        val calibrated = CheckBox(this).apply { text = "ניסויי: סיווג משוער לאחר כיול (עלול לטעות)"; isChecked = cfg.optBoolean("calibrated", false) }
        root.addView(calibrated)
        val rms = field("סף RMS למיקרופון קרוב (0–1)", cfg.optDouble("nearRms", 0.06).toString())
        val tilt = field("סף בהירות ספקטרלית (0–4)", cfg.optDouble("tilt", 0.2).toString())
        val info = TextView(this); root.addView(info)
        fun save() {
            if (model.text.toString().trim().isEmpty()) { info.text = "לא נשמר: שדה ״מודל תמלול מבוקש״ ריק."; return }
            val r = rms.text.toString().trim().toDoubleOrNull(); val t = tilt.text.toString().trim().toDoubleOrNull()
            if (r == null || !r.isFinite() || r !in 0.0..1.0) { info.text = "לא נשמר: סף RMS חייב להיות מספר בין 0 ל-1."; return }
            if (t == null || !t.isFinite() || t !in 0.0..4.0) { info.text = "לא נשמר: סף הבהירות חייב להיות מספר בין 0 ל-4."; return }
            val plan = try {
                ManualKey.prepare(store.config().optString("host"), host.text.toString(), keyInput.text.toString())
            } catch (e: ManualKey.Invalid) {
                info.text = when (e.problem) {
                    ManualKey.Problem.HOST_MISSING -> "לא נשמר: מלא את שדה ״שרת APIPlan״ לפני שמירת מפתח."
                    ManualKey.Problem.HOST_INVALID -> "לא נשמר: כתובת השרת לא תקינה. אפשר שם שרת בלבד או כתובת https מלאה."
                    ManualKey.Problem.KEY_INVALID -> "לא נשמר: המפתח מכיל שורה חדשה או תו לא תקין. הדבק אותו שוב בשורה אחת."
                }; return
            }
            try {
                val next = JSONObject().put("host", plan.host).put("model", model.text.toString().trim()).put("rt", rt.text.toString().trim())
                    .put("nearRms", r).put("tilt", t).put("calibrated", calibrated.isChecked)
                plan.save(store) { store.saveConfig(next) }
                keyInput.text.clear(); host.setText(plan.host)
                info.text = "נשמר במכשיר; לא בוצע חיבור"; refresh()
            } catch (_: Exception) { info.text = "לא נשמר: האחסון המוצפן במכשיר נכשל. בדוק את מצב המפתח ונסה שוב."; refresh() }
        }
        val saveButton = Button(this).apply { text = "שמור הגדרות ומפתח חדש (אם הוזן)"; setOnClickListener { save() } }
        root.addView(saveButton)
        state = TextView(this); root.addView(state)
        root.addView(Button(this).apply {
            text = "הרשמה אוטומטית עוד לא פתוחה"
            isEnabled = ReleaseGate.ENROLLMENT_ENABLED // remains false; no enrollment request in this screen
        })
        val clearButton = Button(this).apply {
            text = "הסר מפתח מהמכשיר"
            setOnClickListener {
                try {
                    store.clearKey(); keyInput.text.clear(); refresh()
                    info.text = "המפתח הוסר מהמכשיר; מזהה ההתקנה נשמר."
                } catch (_: Exception) { info.text = "הסרת המפתח נכשלה; נסה שוב." }
            }
        }
        root.addView(clearButton)
        label("בדיקת החיבור משתמשת רק בהגדרות ובמפתח שכבר נשמרו. שמור קודם. נפתח סשן רשת שעשוי להיספר בשימוש, ללא שמע מהמכשיר.")
        label("הצלחה מוכיחה קבלת חיבור וסשן בלבד — לא תמלול ולא בחירת Realtime 2.1 בשרת.")
        val checkButton = Button(this).apply { text = "בדוק חיבור בלי שמע" }
        val cancelButton = Button(this).apply { text = "בטל בדיקת חיבור"; isEnabled = false }
        fun busy(value: Boolean) {
            saveButton.isEnabled = !value; clearButton.isEnabled = !value; checkButton.isEnabled = !value
            cancelButton.isEnabled = value
        }
        checkButton.setOnClickListener {
            if (connectionCheck != null) return@setOnClickListener
            try {
                val saved = store.config()
                val key = store.key()
                if (key == null || saved.optString("host").isBlank()) {
                    info.text = "שמור שרת ומפתח APIPlan לפני בדיקת החיבור."; return@setOnClickListener
                }
                val probe = ConnectionCheck()
                connectionCheck = probe; busy(true); info.text = "בודק חיבור ללא שמע…"
                probe.start(saved.optString("host"), saved.optString("model", "gpt-4o-transcribe"), saved.optString("rt"), key) { result ->
                    runOnUiThread {
                        if (disposed || isFinishing || connectionCheck !== probe) return@runOnUiThread
                        connectionCheck = null; busy(false); info.text = result.message()
                    }
                }
            } catch (_: Exception) {
                connectionCheck?.cancel(); connectionCheck = null; busy(false)
                info.text = "לא ניתן להתחיל בדיקת חיבור; בדוק את ההגדרות השמורות."
            }
        }
        cancelButton.setOnClickListener { connectionCheck?.cancel() }
        root.addView(checkButton); root.addView(cancelButton)
        if (ReleaseGate.LOCAL_CALIBRATION_ENABLED) {
            val tools = CalibrationStore(this)
            val openTool = Button(this).apply {
                text = "בדיקת הפרדת קולות"; isEnabled = tools.toolsEnabled()
                setOnClickListener { if (tools.toolsEnabled()) startActivity(Intent(this@SettingsActivity, CalibrationActivity::class.java)) }
            }
            root.addView(CheckBox(this).apply {
                text = "כלי בדיקה"; isChecked = tools.toolsEnabled()
                setOnCheckedChangeListener { _, on -> openTool.isEnabled = tools.setToolsEnabled(on) && on }
            })
            root.addView(openTool)
        }
        // Read-only Genie Link: OFF until this tap. Turns the link on and opens the pair screen.
        root.addView(Button(this).apply { text = "חבר ג'יני"; setOnClickListener { connectGenie() } })
        root.addView(Button(this).apply { text = "חזרה"; setOnClickListener { finish() } })
        refresh(); setContentView(ScrollView(this).apply { addView(root) })
    }
    private fun connectGenie() {
        // The link's Stop notification must be visible: ask for POST_NOTIFICATIONS on 33+ if missing (no auto-retry).
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 17)
        }
        LinkService.enable(this)
        startActivity(Intent(this, GenieLinkActivity::class.java))
    }
    private fun refresh() {
        if (::state.isInitialized) state.text = if (store.key() != null) "מפתח שמור במכשיר" else "אין מפתח שמור במכשיר"
    }
    override fun onDestroy() {
        disposed = true
        connectionCheck?.cancel(); connectionCheck = null
        if (::keyInput.isInitialized) keyInput.text.clear()
        super.onDestroy()
    }
}
