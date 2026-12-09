package com.fire17.livecalltx.calibration

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.telephony.TelephonyManager
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.call.CallAccessibilityService
import com.fire17.livecalltx.diag.DiagStore

/** Owner test: three scripted 20 s steps on two mic paths, then the call-audio source probe, then a numbers-only
 * result. No audio is kept or sent; the result leaves the phone only through the share button the owner taps. */
class CalibrationActivity : Activity() {
    private lateinit var store: CalibrationStore
    private lateinit var heading: TextView
    private lateinit var body: TextView
    private lateinit var info: TextView
    private lateinit var startButton: Button
    private lateinit var cancelButton: Button
    private lateinit var shareButton: Button
    private lateinit var deleteButton: Button
    private lateinit var persist: CheckBox
    private var capture: CalibrationCapture? = null
    private var probe: SourceProbe? = null
    private var speakerSeen = false
    private var disposed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        store = CalibrationStore(this)
        if (!ReleaseGate.LOCAL_CALIBRATION_ENABLED || !store.toolsEnabled()) { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        heading = TextView(this).apply { textSize = 20f }; root.addView(heading)
        body = TextView(this).apply { textSize = 16f }; root.addView(body)
        info = TextView(this).apply { textSize = 14f }; root.addView(info)
        persist = CheckBox(this).apply { text = "שמור את המספרים במכשיר (מוצפן)"; isChecked = false }; root.addView(persist)
        startButton = Button(this).apply { text = "התחל בדיקה"; setOnClickListener { begin() } }; root.addView(startButton)
        cancelButton = Button(this).apply { text = "בטל בדיקה"; setOnClickListener { abort() } }; root.addView(cancelButton)
        shareButton = Button(this).apply { text = "שתף תוצאות"; setOnClickListener { share() } }; root.addView(shareButton)
        deleteButton = Button(this).apply { text = "מחק תוצאות"; setOnClickListener { deleteResults() } }; root.addView(deleteButton)
        root.addView(Button(this).apply { text = "חזרה"; setOnClickListener { finish() } })
        setContentView(ScrollView(this).apply { addView(root) })
        store.latest()?.let { showResult(it) } ?: showScript()
    }

    private fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }

    private fun showScript() {
        heading.text = "בדיקת הפרדת קולות"
        body.text = listOf(SCRIPT_INTRO, SCRIPT_CALL, SCRIPT_START).joinToString("\n\n")
        info.text = ""
        show(persist, true); show(startButton, true); show(cancelButton, false); show(shareButton, false); show(deleteButton, false)
    }

    /** Phone state OFFHOOK (READ_PHONE_STATE is already requested by the main screen); audio mode as fallback. */
    private fun inCall(audio: AudioManager?): Boolean {
        val tm = getSystemService(TelephonyManager::class.java)
        @Suppress("DEPRECATION")
        val state = runCatching { tm?.callState }.getOrNull()
        if (state != null) return state == TelephonyManager.CALL_STATE_OFFHOOK
        return audio != null && (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION)
    }

    private fun speakerOn(audio: AudioManager?): Boolean = runCatching {
        if (audio == null) false
        else if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        else audio.isSpeakerphoneOn // deprecated on 31+, only read below 31
    }.getOrDefault(false)

    private fun begin() {
        if (capture != null || probe != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            info.text = "נדרשת הרשאת מיקרופון. אשר ולחץ שוב על 'התחל בדיקה'."
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); return // no auto-start after grant
        }
        if (!CallAccessibilityService.bound) { info.text = "הפעל את שירות הנגישות של LiveCallTX ולחץ שוב."; return }
        val audio = getSystemService(AudioManager::class.java)
        if (!inCall(audio)) { info.text = "לא זוהתה שיחה פעילה. התקשר, חכה לחיבור ולחץ שוב."; return }
        speakerSeen = speakerOn(audio)
        val cap = CalibrationCapture(object : CalibrationCapture.Listener {
            override fun onTick(step: Int, secondsLeft: Int) = ui {
                speakerSeen = speakerSeen || speakerOn(audio)
                heading.text = "שלב $step מתוך 3"
                body.text = STEP_TEXT.getOrElse(step - 1) { "" }
                info.text = "נותרו $secondsLeft שניות"
            }
            override fun onDone(blocks: List<Block>) = ui { if (capture != null) { capture = null; runProbe(blocks) } }
            override fun onError(reason: String) = ui {
                if (capture == null) return@ui
                capture = null; showScript(); info.text = "הבדיקה נעצרה ($reason). לא נשמר שמע. אפשר לנסות שוב."
            }
        })
        capture = cap
        show(persist, false); show(startButton, false); show(cancelButton, true)
        heading.text = "שלב 1 מתוך 3"; body.text = STEP_TEXT[0]; info.text = ""
        if (!cap.start()) { capture = null; showScript(); info.text = "הבדיקה לא זמינה בגרסה זו." }
    }

    private fun runProbe(blocks: List<Block>) {
        val summary = Scoring.score(blocks)
        val speaker = speakerSeen
        heading.text = "בודק מקורות שמע של שיחה"
        body.text = "בדיקה אוטומטית של 3 מקורות, 3 שניות כל אחד. אפשר להמשיך בשיחה."
        info.text = ""
        val p = SourceProbe { results ->
            ui {
                if (probe == null) return@ui
                probe = null
                DiagStore.calibrationDone(summary, results)
                val report = Report.shareText(summary, results, speaker)
                val saved = store.save(report, persist.isChecked)
                showResult(report)
                if (!saved) info.text = "התוצאות מוצגות אך לא נשמרו במכשיר."
            }
        }
        probe = p
        if (!p.start()) { probe = null; showScript() }
    }

    private fun showResult(report: String) {
        heading.text = "תוצאות"
        body.text = (listOf(RESULT_DONE) + Report.screenLines(Report.parse(report))).joinToString("\n")
        info.text = ""
        show(persist, false); show(startButton, false); show(cancelButton, false); show(shareButton, true); show(deleteButton, true)
    }

    private fun share() {
        val report = store.latest() ?: return
        val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, report) }
        runCatching { startActivity(Intent.createChooser(send, "שתף תוצאות")) }
            .onFailure { info.text = "לא נמצאה אפליקציה לשיתוף." }
    }

    private fun deleteResults() {
        val ok = store.delete()
        showScript()
        info.text = if (ok) "התוצאות נמחקו." else "המחיקה מהמכשיר נכשלה; נסה שוב."
    }

    private fun abort() {
        capture?.cancel(); capture = null
        probe?.cancel(); probe = null
        showScript(); info.text = "הבדיקה בוטלה. לא נשמר שמע."
    }

    private fun ui(block: () -> Unit) = runOnUiThread { if (!disposed && !isFinishing) block() }

    override fun onDestroy() {
        disposed = true
        capture?.cancel(); capture = null
        probe?.cancel(); probe = null
        super.onDestroy()
    }

    companion object {
        const val SCRIPT_INTRO = "בדיקה של 2 דקות: האפליקציה לומדת להבדיל בין הקול שלך לקול של הצד השני. שום שמע לא נשמר ולא נשלח."
        const val SCRIPT_CALL = "התקשר למישהו שיודע שזו בדיקה, והפעל רמקול."
        const val SCRIPT_START = "כשהשיחה מחוברת, לחץ 'התחל בדיקה'."
        const val STEP_1 = "רק אתה מדבר. הצד השני שותק."
        const val STEP_2 = "רק הצד השני מדבר. אתה שותק."
        const val STEP_3 = "שניכם מדברים יחד."
        val STEP_TEXT = listOf(STEP_1, STEP_2, STEP_3)
        const val RESULT_DONE = "הבדיקה הסתיימה. לא נשמר ולא נשלח שמע."
    }
}
