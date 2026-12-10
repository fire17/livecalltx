package com.fire17.livecalltx.service

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.audio.*
import com.fire17.livecalltx.call.CallAccessibilityService
import com.fire17.livecalltx.call.CallMonitor
import com.fire17.livecalltx.secure.DeviceStore
import com.fire17.livecalltx.stt.*
import com.fire17.livecalltx.ui.MainActivity
import com.fire17.livecalltx.ui.UiState

/** Pilot foreground pattern. Source gate is checked BEFORE settings, mic, routing or networking.
 * Future enabled release: only START from visible Activity, NEVER a phone receiver or A11Y event. */
class CallTxService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var capture: Capture? = null
    private var transcriber: RealtimeTranscriber? = null
    private var route: SpeakerRoute? = null
    private var finishing = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // v0.3.1: RETIRED. This single-microphone path (one mixed track, energy-guessed speakers) is never started:
        // live calls go through CallWatchService -> CaptureHub (Shizuku, separate sides) -> one pinned session per side.
        // Kept compiled but refusing, so no stale intent can open a second audio path now that the gate is on.
        if (RETIRED || !ReleaseGate.REAL_AUDIO_NETWORK_ENABLED) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action != START) { finish(); return START_NOT_STICKY }
        if (capture != null) return START_NOT_STICKY
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED || !CallAccessibilityService.bound) {
            UiState.status("נדרשות הרשאות מיקרופון ונגישות"); stopSelf(); return START_NOT_STICKY
        }
        try {
            val store = DeviceStore(this); val cfg = store.config(); val key = store.key()
            if (key == null) { UiState.status("לא מחובר"); stopSelf(); return START_NOT_STICKY }
            val url = Endpoint.live(cfg.optString("host"), cfg.optString("model", "gpt-4o-transcribe"), cfg.optString("rt", "gpt-realtime-2.1"))
            foreground(); UiState.begin(false)
            route = SpeakerRoute(this).also { if (!it.enable()) UiState.status("רמקול לא הופעל • קליטת הצד השני אינה מובטחת") }
            val speaker = EnergySpeaker(cfg.optDouble("nearRms", 0.06), cfg.optDouble("tilt", 0.2), cfg.optBoolean("calibrated", false))
            val tx = key.useValue { credential -> RealtimeTranscriber(url, credential, { event ->
                when (event) {
                    is TranscriptEvent.Turn -> UiState.turn(event, speaker.speaker(event.startMs, event.endMs))
                    is TranscriptEvent.Failed -> UiState.status("תמלול מקטע נכשל")
                    TranscriptEvent.HandoffBlocked -> UiState.status("נחסם אירוע סוכן • התמלול נעצר")
                    else -> Unit
                }
            }, { UiState.status(it) }, { main.post { stopSelf() } }) }
            transcriber = tx
            var rs16: Resampler? = null; var rs24: To24k? = null
            capture = Capture({ samples, rate, _ ->
                if (rs16 == null) { rs16 = Resampler(rate, 16_000); rs24 = To24k(rate) }
                speaker.audio(rs24!!.process(samples), 24_000)
                tx.append(rs16!!.process(samples))
            }, { event ->
                UiState.status(event)
                if (event.startsWith("capture_error:") || event.startsWith("discontinuity:")) main.post { finish() }
            }).also { it.start() }
            CallMonitor.onEnd = { main.post { finish() } }
            tx.start()
        } catch (_: Exception) { UiState.status("הפעלת התמלול נכשלה"); stopSelf() }
        return START_NOT_STICKY
    }
    private fun foreground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("tx", "תמלול שיחה", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, CallTxService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        startForeground(1, Notification.Builder(this, "tx").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("LiveCallTX — תמלול פעיל").setContentText("שמע נשלח לשרת • עצור בכל עת")
            .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null, "עצור", stop).build()).build())
    }
    private fun finish() {
        if (finishing) return
        finishing = true; capture?.stop(); route?.restore(); transcriber?.finish()
        if (transcriber == null) stopSelf()
        else main.postDelayed({ stopSelf() }, 14_000)
    }
    override fun onDestroy() {
        CallMonitor.onEnd = null; capture?.stop(); transcriber?.cancel(); route?.restore(); UiState.stopped()
        main.removeCallbacksAndMessages(null); super.onDestroy()
    }
    companion object {
        const val RETIRED = true
        const val START = "com.fire17.livecalltx.START"; const val STOP = "com.fire17.livecalltx.STOP"
    }
}
