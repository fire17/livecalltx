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
    private var onCallerResult: () -> Unit = {}
    private fun callerGranted() = checkSelfPermission(android.Manifest.permission.READ_CALL_LOG) == android.content.pm.PackageManager.PERMISSION_GRANTED
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) onCallerResult()
    }
    companion object {
        const val CALLER_RATIONALE = "כדי להראות מי מתקשר ולהזהיר במיוחד ממספרים לא מוכרים, המגן צריך לראות את מספר המתקשר " +
            "ולבדוק אם הוא שמור באנשי הקשר. המידע נשאר בטלפון ולא נשמר ולא נשלח לשום מקום."
    }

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
        // v0.3.4: sections (חשבון / שיחות / אודות / כלים למפתחים). Raw host/key live under a collapsed "מתקדם": the key
        // now arrives by itself (sealed or one-tap via the Genie Link).
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 48); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val bg = if (dark) 0xFF101923.toInt() else 0xFFEDF2FA.toInt(); val ink = if (dark) 0xFFEDF2FA.toInt() else 0xFF17253A.toInt()
        val sub = if (dark) 0xFFA5B4C8.toInt() else 0xFF53647B.toInt(); val card = if (dark) 0xFF1A2633.toInt() else 0xFFFFFFFF.toInt()
        page.setBackgroundColor(bg); window.statusBarColor = bg; window.navigationBarColor = bg
        fun section(title: String, collapsed: Boolean = false): LinearLayout {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(28, 20, 28, 20)
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 36f; setColor(card) }
                visibility = if (collapsed) View.GONE else View.VISIBLE
            }
            page.addView(TextView(this).apply {
                text = if (collapsed) "$title  ▾" else title; textSize = 13f; setTextColor(sub); paint.isFakeBoldText = true
                setPadding(12, 36, 12, 12)
                if (collapsed) setOnClickListener {
                    val open = body.visibility != View.VISIBLE
                    body.visibility = if (open) View.VISIBLE else View.GONE
                    text = if (open) "$title  ▴" else "$title  ▾"
                }
            })
            page.addView(body)
            return body
        }
        page.addView(TextView(this).apply { text = "הגדרות"; textSize = 24f; setTextColor(ink); paint.isFakeBoldText = true; setPadding(12, 8, 12, 8) })
        // v0.4.0 (מגן שיחות): the demo, first and big: an invented scam call through the real screen + shield.
        val demoSec = section("הדגמה")
        demoSec.addView(TextView(this).apply { textSize = 14f; setTextColor(sub); text = "שיחת הונאה מומצאת, כדי לראות איך המגן מזהה ומזהיר בזמן אמת. בלי מיקרופון ובלי רשת." })
        demoSec.addView(Button(this).apply { text = "הפעל הדגמה"; isAllCaps = false; setOnClickListener {
            com.fire17.livecalltx.call.DemoCall.start(this@SettingsActivity); finish() } })
        // v0.4.0 CallContext: who is calling. Optional; denied = the screen shows the number or "מספר לא מזוהה".
        val protect = section("זיהוי המתקשר")
        protect.addView(TextView(this).apply { textSize = 14f; setTextColor(sub); text = CALLER_RATIONALE })
        val callerState = TextView(this).apply { textSize = 14f; setTextColor(ink) }
        fun paintCaller() { callerState.text = if (callerGranted()) "✓ זיהוי המתקשר פעיל" else "זיהוי המתקשר כבוי" }
        paintCaller(); protect.addView(callerState)
        protect.addView(Button(this).apply { text = "אפשר זיהוי מתקשר"; isAllCaps = false; setOnClickListener {
            requestPermissions(arrayOf(android.Manifest.permission.READ_CALL_LOG, android.Manifest.permission.READ_CONTACTS), 7) } })
        onCallerResult = { paintCaller() }
        val account = section("חשבון")
        account.addView(TextView(this).apply { textSize = 15f; setTextColor(ink); text = if (store.key() != null) "מפתח שמור במכשיר" else "אין מפתח שמור במכשיר" })
        account.addView(TextView(this).apply { textSize = 13f; setTextColor(sub); text = "המפתח מגיע לבד דרך הג'יני ונשמר מוצפן במכשיר." })
        // Read-only Genie Link (and key delivery): OFF until this tap. Turns the link on and opens the pair screen.
        account.addView(Button(this).apply { text = "חבר ג'יני"; setOnClickListener { connectGenie() } })
        val calls = section("שיחות")
        calls.addView(Switch(this).apply {
            text = "הפעלה אוטומטית בכל שיחה"; textSize = 15f; setTextColor(ink)
            isChecked = com.fire17.livecalltx.call.AutoStart.enabled(this@SettingsActivity)
            setOnCheckedChangeListener { _, on ->
                com.fire17.livecalltx.call.AutoStart.setEnabled(this@SettingsActivity, on)
                if (on) com.fire17.livecalltx.call.CallWatchService.start(this@SettingsActivity)
                else stopService(Intent(this@SettingsActivity, com.fire17.livecalltx.call.CallWatchService::class.java))
            }
        })
        // v0.4.0: the transcription engine + "show Live's replies" moved here from the call screen.
        val tx = section("תמלול")
        tx.addView(com.fire17.livecalltx.call.EnginePicker.view(this, dark, ink, sub))
        tx.addView(Switch(this).apply {
            text = "הצג תשובות של Live"; textSize = 15f; setTextColor(ink); isChecked = com.fire17.livecalltx.call.LiveInstructions.showReplies(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> com.fire17.livecalltx.call.LiveInstructions.setShowReplies(this@SettingsActivity, on); com.fire17.livecalltx.call.CallScreenState.showReplies = on }
        })
        // v0.4.0 β: the L1 model judge (off by default; L0 on-device rules always run).
        tx.addView(Switch(this).apply {
            text = com.fire17.livecalltx.call.ShieldJudgeSetting.LABEL; textSize = 15f; setTextColor(ink)
            isChecked = com.fire17.livecalltx.call.ShieldJudgeSetting.get(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> com.fire17.livecalltx.call.ShieldJudgeSetting.set(this@SettingsActivity, on) }
        })
        tx.addView(TextView(this).apply { text = com.fire17.livecalltx.call.ShieldJudgeSetting.EXPLAIN; textSize = 13f; setTextColor(sub) })
        // b2: self-test (my words judged as the other side's; the transcript still says "אני").
        tx.addView(Switch(this).apply {
            text = com.fire17.livecalltx.call.SelfTestSetting.LABEL; textSize = 15f; setTextColor(ink)
            isChecked = com.fire17.livecalltx.call.SelfTestSetting.get(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> com.fire17.livecalltx.call.SelfTestSetting.set(this@SettingsActivity, on) }
        })
        val about = section("אודות")
        about.addView(TextView(this).apply {
            textSize = 13f; setTextColor(sub)
            text = "מגן שיחות ${runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""}\n\n" +
                com.fire17.livecalltx.shizu.Attribution.UI_TEXT + "\n\n" + com.fire17.livecalltx.stt.LiveCall.WEBRTC_CREDIT
        })
        val dev = section("כלים למפתחים", collapsed = true)
        dev.addView(Button(this).apply { text = "ויזואלייזר — הצד השני"; setOnClickListener { startActivity(Intent(this@SettingsActivity, com.fire17.livecalltx.viz.FarSideVisualizerActivity::class.java)) } })
        dev.addView(Button(this).apply { text = "הדגמת תמלול ישנה"; setOnClickListener { startActivity(Intent(this@SettingsActivity, DemoActivity::class.java)) } })
        dev.addView(TextView(this).apply { textSize = 12f; setTextColor(sub); text = DevStatus.text(this@SettingsActivity) })
        val root = section("מתקדם", collapsed = true)
        fun label(text: String) { root.addView(TextView(this).apply { this.text = text; textSize = 14f; setTextColor(ink) }) }
        fun field(title: String, value: String): EditText {
            label(title)
            return EditText(this).apply {
                setText(value); setSingleLine(true); textDirection = View.TEXT_DIRECTION_LTR
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                root.addView(this)
            }
        }
        // v0.3.7 (owner ACC4D8B5): the Live 1.1 route. Mac (Codex) is the default until APIPlan confirms its own route.
        // v0.3.9 (owner AC56E29E): a route PER SIDE, so two accounts run the two sides in parallel.
        label("מסלול Live 1.1 לכל צד — בחר כאן לפני שיחה (ברירת מחדל: מעורב)")
        val pickers = ArrayList<Pair<Int, android.widget.RadioGroup>>()
        fun refreshPickers() = pickers.forEach { (side, g) ->
            for (i in 0 until g.childCount) (g.getChildAt(i) as android.widget.RadioButton).let {
                it.isChecked = it.tag == com.fire17.livecalltx.call.LiveRoute.get(this@SettingsActivity, side).name }
        }
        val presets = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        com.fire17.livecalltx.call.LiveRoute.Preset.values().forEach { p ->
            presets.addView(Button(this).apply {
                text = p.label; isAllCaps = false
                setOnClickListener { com.fire17.livecalltx.call.LiveRoute.apply(this@SettingsActivity, p); refreshPickers() }
            })
        }
        root.addView(presets)
        for ((side, name) in listOf(0 to "אני", 1 to "הצד השני")) {
            label(name)
            val g = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.HORIZONTAL }
            com.fire17.livecalltx.call.LiveRoute.values().forEach { r ->
                g.addView(android.widget.RadioButton(this).apply {
                    text = r.label; tag = r.name; id = View.generateViewId()
                    setOnClickListener { com.fire17.livecalltx.call.LiveRoute.set(this@SettingsActivity, side, r) }
                })
            }
            root.addView(g); pickers += side to g
        }
        refreshPickers()
        label("Mac (Codex): ה-Mac מריץ live-host ומחובר דרך הג'יני. APIPlan (ישיר): ישירות לשרת APIPlan. המסלול שנבחר מוצג למעלה במסך השיחה.")
        // v0.3.11 (owner AC7F4C41): the person's own instructions for Live, given before the call (stored on the device).
        label("הוראות ל-Live לפני השיחה")
        val instr = EditText(this).apply {
            setText(com.fire17.livecalltx.call.LiveInstructions.get(this@SettingsActivity)); minLines = 3; maxLines = 8
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            filters = arrayOf(android.text.InputFilter.LengthFilter(com.fire17.livecalltx.call.LiveInstructions.MAX))
            root.addView(this)
        }
        label("דוגמאות")
        com.fire17.livecalltx.call.LiveInstructions.Preset.values().forEach { p ->
            root.addView(Button(this).apply { text = p.label; isAllCaps = false; setOnClickListener { instr.setText(p.text) } })
        }
        root.addView(Button(this).apply {
            text = "שמור הוראות"; setOnClickListener {
                com.fire17.livecalltx.call.LiveInstructions.set(this@SettingsActivity, instr.text.toString())
                instr.setText(com.fire17.livecalltx.call.LiveInstructions.get(this@SettingsActivity))
            }
        })
        root.addView(android.widget.Switch(this).apply {
            text = "הצג תשובות של Live"; isChecked = com.fire17.livecalltx.call.LiveInstructions.showReplies(this@SettingsActivity)
            setOnCheckedChangeListener { _, on -> com.fire17.livecalltx.call.LiveInstructions.setShowReplies(this@SettingsActivity, on) }
        })
        label("מפתח ידני ובדיקת חיבור ללא שמע. בדרך כלל אין צורך: המפתח מגיע לבד.")
        val host = field("שרת APIPlan (host בלבד, ללא מפתח)", cfg.optString("host"))
        keyInput = field("מפתח APIPlan — הקלד או הדבק ביוזמתך", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            isSaveEnabled = false // never include a draft credential in Activity saved state
        }
        label("מפתח חדש יחליף את השמור רק בשמירה. שדה ריק שומר על המפתח הקיים אם השרת לא השתנה. שינוי שרת מסיר את המפתח הישן.")
        val model = field("מודל תמלול מבוקש", cfg.optString("model", "gpt-4o-transcribe"))
        label("תעבורה: APIPlan WebSocket מאובטח, לשרת אחד בלבד.")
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
                val next = JSONObject().put("host", plan.host).put("model", model.text.toString().trim())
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
                probe.start(saved.optString("host"), saved.optString("model", "gpt-4o-transcribe"), "", key) { result ->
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
            val root = dev // calibration lives under כלים למפתחים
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
        refresh(); setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(page) })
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
