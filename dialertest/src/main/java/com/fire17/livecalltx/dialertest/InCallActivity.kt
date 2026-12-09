package com.fire17.livecalltx.dialertest

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView

/**
 * Minimal full in-call UI. The caller is always shown as "שיחה": the call's address and any contact
 * name are never read here. Answer/Reject/Hang up/Mute/Speaker + the measurement button.
 */
class InCallActivity : Activity() {
    private lateinit var title: TextView
    private lateinit var state: TextView
    private lateinit var route: TextView
    private lateinit var phase: TextView
    private lateinit var answer: Button
    private lateinit var reject: Button
    private lateinit var hangUp: Button
    private lateinit var mute: Button
    private lateinit var speaker: Button
    private lateinit var measure: Button
    private val refresh: () -> Unit = { if (!isFinishing) draw() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Show over the lock screen and wake it for incoming calls.
        setShowWhenLocked(true); setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SECURE)
        val (scroll, col) = Ui.column(this)
        title = Ui.text(this, col, "שיחה", 28f, bold = true)
        state = Ui.text(this, col, "", 18f)
        route = Ui.text(this, col, "", 14f)
        val r1 = Ui.row(this, col)
        answer = Ui.rowButton(this, r1, "ענה") { CallState.answer() }
        reject = Ui.rowButton(this, r1, "דחה") { CallState.reject() }
        hangUp = Ui.button(this, col, "נתק") { CallState.hangUp() }
        val r2 = Ui.row(this, col)
        mute = Ui.rowButton(this, r2, "השתק") { CallState.applyMute(!CallState.muted) }
        speaker = Ui.rowButton(this, r2, "רמקול") { CallState.setSpeaker(!CallState.speakerOn) { refresh() } }
        measure = Ui.button(this, col, "התחל מדידה") { startMeasure() }
        phase = Ui.text(this, col, "", 22f, bold = true)
        setContentView(scroll)
    }

    override fun onResume() { super.onResume(); CallState.listen(refresh); draw() }
    override fun onPause() { CallState.unlisten(refresh); super.onPause() }

    private fun stateLabel(s: Int): String = when (s) {
        Call.STATE_RINGING -> "שיחה נכנסת"
        Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_PULLING_CALL -> "מחייג…"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "בחר כרטיס SIM במסך המערכת"
        Call.STATE_ACTIVE -> "שיחה פעילה"
        Call.STATE_HOLDING -> "בהמתנה"
        Call.STATE_DISCONNECTING -> "מתנתק…"
        else -> "השיחה הסתיימה"
    }

    private fun draw() {
        Measurement.onCallState()
        val s = CallState.primaryState()
        val live = CallState.calls.isNotEmpty()
        state.text = stateLabel(s) + if (CallState.calls.size > 1) " (${CallState.calls.size} שיחות)" else ""
        route.text = "רמקול: " + (if (!CallState.speakerKnown) "לא ידוע" else Status.yes(CallState.speakerOn)) +
            "   מיוט: " + Status.yes(CallState.muted) + "\n" + Status.lines(this)
        answer.isEnabled = s == Call.STATE_RINGING
        reject.isEnabled = s == Call.STATE_RINGING
        hangUp.isEnabled = live && s != Call.STATE_RINGING
        mute.isEnabled = live && !Measurement.running
        speaker.isEnabled = live && !Measurement.running
        mute.text = if (CallState.muted) "בטל השתקה" else "השתק"
        speaker.text = if (CallState.speakerOn) "כבה רמקול" else "רמקול"
        measure.isEnabled = s == Call.STATE_ACTIVE && !Measurement.running && Status.recordAudio(this)
        measure.text = if (Status.recordAudio(this)) "התחל מדידה" else "התחל מדידה (חסרה הרשאת מיקרופון)"
        phase.text = if (Measurement.running) "${Measurement.phaseText}\n${Measurement.secondsLeft} שניות" else Measurement.phaseText
        if (!live && !Measurement.running) finish()
    }

    private fun startMeasure() {
        if (CallState.primaryState() != Call.STATE_ACTIVE || Measurement.running) return
        val app = applicationContext
        Measurement.start(Status.roleHeld(this), Status.a11yBound(), Status.recordAudio(this),
            onUpdate = refresh,
            onDone = { app.startActivity(Intent(app, ResultActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) })
        draw()
    }
}
