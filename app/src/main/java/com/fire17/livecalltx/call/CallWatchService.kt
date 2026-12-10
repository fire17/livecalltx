package com.fire17.livecalltx.call

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.secure.DeviceStore
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.tap.CallAudioTap
import com.fire17.livecalltx.shizu.tap.LevelMeter
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.Endpoint
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.RealtimeTranscriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/**
 * v0.3.0 auto-start. A visible foreground service (notification with Stop) that watches for calls WITHOUT any
 * default-phone-app role or in-call UI service:
 *  - cellular: TelephonyCallback.CallStateListener (READ_PHONE_STATE, runtime-granted; no number is read);
 *  - every call kind: AudioManager mode (addOnModeChangedListener on API 31+, polled otherwise; no permission).
 * The existing CallStateMachine debounces it. When a call starts, the Shizuku capture (cellular or VoIP plan,
 * upstream's selection) starts by itself, the call screen fills, and per-side transcription opens ONLY if the gate
 * is on. When the call ends, everything stops and the transcript is wiped from memory.
 *
 * The microphone FGS type is claimed only for the call's duration; between calls the service is specialUse.
 */
class CallWatchService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val machine = CallStateMachine()
    private var session: CallAudioTap.Session? = null
    private var telephonyCallback: TelephonyCallback? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private val core = CallSessionCore { newTranscription() }
    private var inCall = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground(inCall = false)
        machine.autoRecord = true
        listen()
        tick.run()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP_CALL -> { endCall(byStop = true); return START_STICKY }
            STOP_WATCH -> { AutoStart.setEnabled(this, false); stopSelf(); return START_NOT_STICKY }
        }
        if (!AutoStart.enabled(this)) { stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }

    // ---------------- call detection ----------------

    private fun listen() {
        val am = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= 31) {
            val l = AudioManager.OnModeChangedListener { mode -> main.post { onMode(mode) } }
            modeListener = l
            am.addOnModeChangedListener(Executor { it.run() }, l)
            if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) { main.post { onCell(state) } }
                }
                telephonyCallback = cb
                runCatching { getSystemService(TelephonyManager::class.java).registerTelephonyCallback(Executor { it.run() }, cb) }
            }
        }
        onMode(am.mode)
    }

    private fun onCell(state: Int) = act(machine.onEvent(CallEvent.Cellular(when (state) {
        TelephonyManager.CALL_STATE_OFFHOOK -> CellState.OFFHOOK
        TelephonyManager.CALL_STATE_RINGING -> CellState.RINGING
        else -> CellState.IDLE
    }), SystemClock.elapsedRealtime()))

    private var lastMode = Int.MIN_VALUE
    private fun onMode(mode: Int) {
        if (mode == lastMode) return
        lastMode = mode
        val now = SystemClock.elapsedRealtime()
        act(machine.onEvent(CallEvent.AudioMode(ModeMap.isVoip(mode)), now))
        // Without READ_PHONE_STATE the audio mode also reports cellular calls (MODE_IN_CALL).
        if (telephonyCallback == null) act(machine.onEvent(CallEvent.Cellular(ModeMap.cellOf(mode)), now))
    }

    /** Debounce timers + the pre-API-31 mode poll. */
    private val tick = object : Runnable {
        override fun run() {
            if (Build.VERSION.SDK_INT < 31) onMode(getSystemService(AudioManager::class.java).mode)
            act(machine.onEvent(CallEvent.Tick, SystemClock.elapsedRealtime()))
            main.postDelayed(this, if (machine.needsTick || Build.VERSION.SDK_INT < 31) 500 else 5_000)
        }
    }

    private fun act(actions: List<CallAction>) = actions.forEach { a ->
        when (a) {
            is CallAction.Start -> startCall(a.kind)
            is CallAction.Stop -> endCall(byStop = false)
            is CallAction.Relabel -> CallScreenState.kind(CallScreenState.Kind.VOIP)
        }
    }

    // ---------------- one call ----------------

    private fun startCall(kind: SourceKind) {
        if (inCall) return
        inCall = true
        core.callStarted(if (kind == SourceKind.VOIP) CallScreenState.Kind.VOIP else CallScreenState.Kind.CELLULAR)
        goForeground(inCall = true)
        DiagStore.vizBegin()
        DiagStore.vizPath("AUTO_START")
        scope.launch {
            val state = CallAudioTap.shizukuStateWaiting(this@CallWatchService)
            DiagStore.vizShizuku(state.name)
            if (state != CallAudioTap.ShizukuState.CONNECTED) {
                CallScreenState.status("Shizuku: לא מחובר. פתח את הוויזואלייזר פעם אחת כדי לאשר.")
                return@launch
            }
            try {
                val choice = CallAudioTap.choosePlan(this@CallWatchService)
                if (!inCall) return@launch
                CallScreenState.kind(if (choice.shape == ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK) CallScreenState.Kind.VOIP else CallScreenState.Kind.CELLULAR)
                DiagStore.vizCall(choice.shape.callKind, choice.shape.name)
                session = CallAudioTap.start(this@CallWatchService, Listener(choice.shape), choice)
                if (!inCall) session?.stop()
            } catch (e: Exception) {
                DiagStore.vizShizukuEnd("START_FAILED")
                CallScreenState.status("פתיחת שמע השיחה נכשלה.")
                machine.recorderFailed()
                core.captureEnded("START_FAILED")
            }
        }
    }

    private inner class Listener(shape: ShellPolicy.Shape) : CallAudioTap.Listener {
        private val meSrc = if (shape == ShellPolicy.Shape.UPLINK_DOWNLINK) MediaRecorder.AudioSource.VOICE_UPLINK else MediaRecorder.AudioSource.VOICE_COMMUNICATION
        private val farSrc = if (shape == ShellPolicy.Shape.UPLINK_DOWNLINK) MediaRecorder.AudioSource.VOICE_DOWNLINK else DiagStore.SOURCE_PLAYBACK
        private val meters = HashMap<Int, LevelMeter>()
        override fun onFrame(frame: PcmFrames.Frame) {
            meters.getOrPut(frame.side) { LevelMeter() }.feed(frame.samples, frame.clientSilenced) { rms, silenced ->
                val db = DiagStore.db(rms)
                DiagStore.vizSourceLevel(if (frame.side == PcmFrames.SIDE_FAR) farSrc else meSrc, db, silenced)
                main.post { CallScreenState.level(frame.side, db) }
            }
        }
        override fun onEnded(reason: String) {
            DiagStore.vizShizukuEnd(reason); DiagStore.vizEnd()
            main.post { session = null; if (inCall) { core.captureEnded(reason); endCall(byStop = false, alreadyEnded = true) } }
        }
    }

    private fun endCall(byStop: Boolean, alreadyEnded: Boolean = false) {
        if (!inCall) return
        inCall = false
        session?.stop(); session = null
        if (!alreadyEnded) { if (byStop) core.stopped() else core.callEnded() }
        if (byStop) machine.recorderFailed() // no restart until this call is over
        goForeground(inCall = false)
    }

    /** Per-side transcription factory: the gate is checked inside LiveTranscription before this is ever used. */
    private fun newTranscription() = LiveTranscription { side, onEvent, onEnd ->
        val store = DeviceStore(this); val cfg = store.config()
        val url = runCatching { Endpoint.live(cfg.optString("host"), cfg.optString("model", "gpt-4o-transcribe"), cfg.optString("rt", "")) }.getOrNull()
        val key = store.key()
        if (url == null || key == null || !ApiPlanRoute.allows(url)) null
        else key.useValue { k -> RealtimeTranscriber(url, k, onEvent, {}, onEnd, ApiPlanRoute) }
    }

    // ---------------- notification ----------------

    private fun goForeground(inCall: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "זיהוי שיחות", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, CallScreenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CH).setSmallIcon(android.R.drawable.ic_btn_speak_now).setOngoing(true).setContentIntent(open)
        if (inCall) {
            val stop = PendingIntent.getService(this, 1, Intent(this, CallWatchService::class.java).setAction(STOP_CALL), PendingIntent.FLAG_IMMUTABLE)
            b.setContentTitle("LiveCallTX — שיחה פעילה").setContentText(CallScreenState.notice())
                .addAction(Notification.Action.Builder(null, "עצור", stop).build())
                .addAction(Notification.Action.Builder(null, "לא בשיחה הזו", stop).build())
        } else {
            val off = PendingIntent.getService(this, 2, Intent(this, CallWatchService::class.java).setAction(STOP_WATCH), PendingIntent.FLAG_IMMUTABLE)
            b.setContentTitle("LiveCallTX — מוכן לשיחה הבאה").setContentText("יופעל לבד בשיחה. ${CallScreenState.notice()}.")
                .addAction(Notification.Action.Builder(null, "כבה הפעלה אוטומטית", off).build())
        }
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, b.build(),
                if (inCall && micOk) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, b.build())
        } catch (_: Exception) {
            // Android refused the type from the background (e.g. microphone while-in-use rules): keep specialUse.
            runCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(ID, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
        }
    }

    override fun onDestroy() {
        endCall(byStop = true)
        core.stopped() // safety: closes any transcription and wipes the screen even if no call was marked active
        main.removeCallbacksAndMessages(null)
        modeListener?.let { runCatching { getSystemService(AudioManager::class.java).removeOnModeChangedListener(it) } }
        telephonyCallback?.let { runCatching { getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(it) } }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CH = "lctx-calls"
        private const val ID = 21
        const val STOP_CALL = "com.fire17.livecalltx.call.STOP_CALL"
        const val STOP_WATCH = "com.fire17.livecalltx.call.STOP_WATCH"

        /** Starts the watcher if auto-start is on (app open, boot, update). Never throws. */
        fun start(ctx: Context) {
            if (!AutoStart.enabled(ctx) || !ReleaseGate.LOCAL_CALIBRATION_ENABLED) return
            runCatching { ctx.startForegroundService(Intent(ctx, CallWatchService::class.java)) }
        }
    }
}
