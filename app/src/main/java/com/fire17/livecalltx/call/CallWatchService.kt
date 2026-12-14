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
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.Endpoint
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.MacLiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import com.fire17.livecalltx.stt.TranscriptEvent
import com.fire17.livecalltx.stt.WebRtcPeer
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
    private val signals = CallSignals(machine)
    private var telephonyCallback: TelephonyCallback? = null
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private val core = CallSessionCore({ ModelChoice.get(this).let { it == ModelChoice.LIVE || it == ModelChoice.REALTIME21 || it == ModelChoice.TRANSCRIBE_4O_STREAM } }, { side -> LiveRoute.get(this, side).label },
        { LiveInstructions.showReplies(this) || CallScreenState.showReplies }, { LiveInstructions.get(this) },
        { ModelChoice.get(this).label }, { when (ModelChoice.get(this)) { ModelChoice.REALTIME21 -> "realtime21"; ModelChoice.TRANSCRIBE_4O_STREAM -> "4o_stream"; else -> "live11" } },
        { runCatching { DeviceStore(this).key() != null }.getOrDefault(false) }) { newTranscription() }
    private var inCall = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.fire17.livecalltx.shield.Shield.ensure(applicationContext) // v0.4.0: the fraud shield's rules (local file)
        attachJudge()
        CallScreenState.selfTest = SelfTestSetting.get(this) // b2: remembered across calls
        goForeground(inCall = false)
        machine.autoRecord = true
        listen()
        tick.run()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP_CALL -> { endCall(byStop = true, reason = "STOP_TAP"); return START_STICKY }
            NOT_THIS_CALL -> { endCall(byStop = true, reason = "NOT_THIS_CALL"); return START_STICKY }
            // v0.3.1: READ_PHONE_STATE granted while running: register the callback in place. v0.3.0 restarted the
            // whole service here (stopService + start), and its onDestroy STOPPED a capture already running in a call.
            PHONE_GRANTED -> { registerTelephony(); return START_STICKY }
            ENGINE_CHANGED -> { if (inCall) core.engineChanged(); return START_STICKY }
            DISCONNECT_LIVE -> { if (inCall) core.disconnectLive(); return START_STICKY }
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
            registerTelephony()
        }
        onMode(am.mode)
    }

    private fun registerTelephony() {
        if (telephonyCallback != null || Build.VERSION.SDK_INT < 31) return
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) { main.post { onCell(state) } }
        }
        if (runCatching { getSystemService(TelephonyManager::class.java).registerTelephonyCallback(Executor { it.run() }, cb) }.isSuccess) {
            telephonyCallback = cb; signals.hasTelephony = true
        }
    }

    private fun onCell(state: Int) = act(signals.telephony(when (state) {
        TelephonyManager.CALL_STATE_OFFHOOK -> CellState.OFFHOOK
        TelephonyManager.CALL_STATE_RINGING -> CellState.RINGING
        else -> CellState.IDLE
    }, SystemClock.elapsedRealtime()))

    private var lastMode = Int.MIN_VALUE
    private fun onMode(mode: Int) {
        if (mode == lastMode) return
        lastMode = mode
        act(signals.mode(mode, SystemClock.elapsedRealtime()))
    }

    /** Debounce timers + the pre-API-31 mode poll. */
    private val tick = object : Runnable {
        override fun run() {
            if (Build.VERSION.SDK_INT < 31) onMode(getSystemService(AudioManager::class.java).mode)
            act(signals.tick(SystemClock.elapsedRealtime()))
            main.postDelayed(this, if (signals.needsTick || Build.VERSION.SDK_INT < 31) 500 else 5_000)
        }
    }

    private fun act(out: CallSignals.Out) = out.actions.forEach { a ->
        when (a) {
            is CallAction.Start -> startCall(a.kind)
            is CallAction.Stop -> endCall(byStop = false, reason = out.stopReason ?: "CALL_ENDED")
            is CallAction.Relabel -> CallScreenState.kind(CallScreenState.Kind.VOIP)
        }
    }

    // ---------------- one call ----------------

    private fun startCall(kind: SourceKind) {
        if (inCall) return
        inCall = true
        core.callStarted(if (kind == SourceKind.VOIP) CallScreenState.Kind.VOIP else CallScreenState.Kind.CELLULAR)
        goForeground(inCall = true)
        scope.launch {
            val state = CallAudioTap.shizukuStateWaiting(this@CallWatchService)
            if (state != CallAudioTap.ShizukuState.CONNECTED) {
                DiagStore.vizEnsure(); DiagStore.vizOwner(CaptureHub.Owner.WATCHER.name); DiagStore.vizShizuku(state.name)
                CallScreenState.status("צריך לאשר את Shizuku – פתח את האפליקציה")
                return@launch
            }
            if (!inCall) return@launch
            try {
                // v0.3.1: the ONE capture owner. Starts the session, or adopts the one the visualizer already runs.
                CaptureHub.startOrAttach(CaptureHub.Owner.WATCHER, state.name, viewer, CaptureHub.AndroidStarter(this@CallWatchService))
                CaptureHub.liveShape?.let { CallScreenState.kind(if (it == ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK) CallScreenState.Kind.VOIP else CallScreenState.Kind.CELLULAR) }
                if (!inCall) CaptureHub.stop(CaptureHub.Owner.WATCHER)
            } catch (e: Exception) {
                CallScreenState.status("פתיחת שמע השיחה נכשלה.")
                machine.recorderFailed()
                core.captureEnded("START_FAILED")
            }
        }
    }

    /** The watcher's own view of the one session: levels to the call screen, end -> end of this call. */
    private val viewer = object : CaptureHub.Viewer {
        override fun onLevel(side: Int, db: Double, silenced: Boolean) { main.post { CallScreenState.level(side, db) } }
        override fun onEnded(reason: String) {
            // The shell side ended the session by itself (binder died, VoIP call ended, capture failure, silence...).
            main.post { if (inCall) { core.captureEnded(reason); endCall(byStop = false, reason = reason, alreadyEnded = true) } }
        }
    }

    /** Every session end records ONE fixed reason label (DiagStore end_reason), so a readback says why. */
    private fun endCall(byStop: Boolean, reason: String, alreadyEnded: Boolean = false) {
        if (!inCall) return
        inCall = false
        DiagStore.vizEndReason(reason)
        CaptureHub.detach(viewer); CaptureHub.stop(null)
        if (!alreadyEnded) { if (byStop) core.stopped() else core.callEnded() }
        if (byStop) machine.recorderFailed() // no restart until this call is over
        goForeground(inCall = false)
    }

    /** Per-side transcription factory: the gate is checked inside LiveTranscription before this is ever used.
     * Realtime: the pinned APIPlan socket. v0.3.5 Live: Live 1.1 over WebRTC (LiveCall + WebRtcPeer) on the same pinned
     * host's three Live paths; a Live side ending by itself makes the call fall back to Realtime once (CallSessionCore). */
    private fun newTranscription(): LiveTranscription {
        lateinit var lt: LiveTranscription
        lt = LiveTranscription { side, onEvent, onEnd ->
            // v0.3.14 (owner ACE4ACD6): no time cap; each side lives for the whole call. RolloverSide renews the upstream
            // session before its documented limit and reconnects the SAME engine after a drop (never another engine).
            val engine = if (lt.wantLive) lt.engine else "4o"
            val roll = com.fire17.livecalltx.stt.RolloverSide(side,
                LiveTranscription.SideFactory { side, _, onEvent, onEnd, onState -> engineSession(lt, side, onEvent, onEnd, onState) },
                onEvent, { st -> main.post { core.liveState(lt, side, st) } }, onEnd, LiveCall.Timer.DEFAULT,
                com.fire17.livecalltx.stt.RolloverSide.periodFor(engine, lt.wantLive), com.fire17.livecalltx.stt.RolloverSide.overlapFor(engine, lt.wantLive))
            if (roll.create()) roll else null
        }
        return lt
    }

    /**
     * v0.4.0 β: the L1 judge (Realtime 2.1, silent, text-only) for each call, ONLY when Settings → "בדיקה חכמה" is on
     * and the APIPlan host+key are present (the same pinned proxy URL as the realtime21 engine). Otherwise the shield
     * runs L0 alone. The key is read from the device key store at call start; it is never logged or shown.
     */
    private fun attachJudge() {
        val app = applicationContext
        com.fire17.livecalltx.shield.Shield.attachJudge(initialState = {
            val store = DeviceStore(app)
            val host = runCatching { Endpoint.normalizeHost(store.config().optString("host")) }.getOrNull()
            val url = host?.let { ApiPlanRoute.realtime21Url(it) }
            com.fire17.livecalltx.shield.JudgeAvailability.configured(ShieldJudgeSetting.get(app), store.key() != null,
                url != null && ApiPlanRoute.allowsRealtime21(url))
        }) { listener ->
            if (!ShieldJudgeSetting.get(app)) {
                listener.onState(com.fire17.livecalltx.shield.JudgeAvailability.DISABLED, 0)
                return@attachJudge null
            }
            val store = DeviceStore(app)
            val host = runCatching { Endpoint.normalizeHost(store.config().optString("host")) }.getOrNull()
            val url = host?.let { ApiPlanRoute.realtime21Url(it) }
            val key = store.key()
            if (url == null || key == null || !ApiPlanRoute.allowsRealtime21(url)) {
                // Default-on with no key: the big "אין מפתח תמלול" line already says it; a note only if the person chose it.
                if (ShieldJudgeSetting.explicit(app)) com.fire17.livecalltx.shield.Shield.judgeNote(ShieldJudgeSetting.NO_KEY)
                return@attachJudge null
            }
            val cfg = app.assets.open(ShieldJudgeSetting.CONFIG_ASSET).bufferedReader(Charsets.UTF_8).use {
                com.fire17.livecalltx.shield.JudgeProtocol.Config.parse(it.readText())
            }
            key.useValue { k ->
                // Report AND summary carry call/session/health provenance through this listener.
                com.fire17.livecalltx.shield.RealtimeJudgeAdapter(url, k, cfg, listener)
            }
        }
    }

    /** ONE upstream session of [side] for the chosen engine (v0.3.14: built again by RolloverSide on rollover / reconnect). */
    private fun engineSession(lt: LiveTranscription, side: Int, onEvent: (TranscriptEvent) -> Unit, onEnd: () -> Unit,
                      onState: (String) -> Unit): LiveTranscription.SideSession? {
        val store = DeviceStore(this); val cfg = store.config()
        val key = store.key()
        val me = side == com.fire17.livecalltx.shizu.tap.PcmFrames.SIDE_ME
        // v0.3.9 (owner AC56E29E): each side has its own route (default: me -> APIPlan, far -> Mac), so two accounts
        // serve the two sides in parallel. An unavailable route fails ONLY its side (shown in the banner).
        return if (lt.wantLive && lt.engine == "4o_stream") {
            // v0.3.13: streaming 4o over the same pinned proxy URL as Realtime 2.1, client-controlled session.
            val host = runCatching { Endpoint.normalizeHost(cfg.optString("host")) }.getOrNull()
            val url = host?.let { ApiPlanRoute.realtime21Url(it) }
            if (url == null || key == null || !ApiPlanRoute.allowsRealtime21(url))
                com.fire17.livecalltx.stt.FailedSide("NO_APIPLAN_KEY", onState)
            else key.useValue { k ->
                com.fire17.livecalltx.stt.Stream4oCall(side, url, k, onEvent, onState, onEnd,
                    waitTurn = if (me) lt.liveTurn else null, releaseTurn = if (me) null else lt.liveTurn)
            }
        } else if (lt.wantLive && lt.engine == "realtime21") {
            // v0.3.12: gpt-realtime-2.1 through APIPlan's generic proxy, one socket per side, staggered.
            val host = runCatching { Endpoint.normalizeHost(cfg.optString("host")) }.getOrNull()
            val url = host?.let { ApiPlanRoute.realtime21Url(it) }
            if (url == null || key == null || !ApiPlanRoute.allowsRealtime21(url))
                com.fire17.livecalltx.stt.FailedSide("NO_APIPLAN_KEY", onState)
            else key.useValue { k ->
                com.fire17.livecalltx.stt.Realtime21Call(side, url, k, onEvent, onState, onEnd,
                    ApiPlanRoute.realtime21, LiveInstructions.get(this), { LiveInstructions.showReplies(this) || CallScreenState.showReplies },
                    waitTurn = if (me) lt.liveTurn else null, releaseTurn = if (me) null else lt.liveTurn)
            }
        } else if (lt.wantLive && LiveRoute.get(this, side) == LiveRoute.MAC) {
            // v0.3.7 default Live route: the SDP offer goes to OUR Mac host over the Genie Link (MacRelay).
            MacLiveCall(side, onEvent, onState, onEnd, WebRtcPeer.factory(this),
                waitTurn = if (me) lt.liveTurn else null, releaseTurn = if (me) null else lt.liveTurn,
                instructions = LiveInstructions.get(this))
        } else if (lt.wantLive) {
            val host = runCatching { Endpoint.normalizeHost(cfg.optString("host")) }.getOrNull()
            if (host.isNullOrBlank() || key == null || !ApiPlanRoute.allowsLive(LiveCall.callsUrl(host), ApiPlanRoute.LivePath.CALLS))
                com.fire17.livecalltx.stt.FailedSide("NO_APIPLAN_KEY", onState)
            else key.useValue { k ->
                // v0.3.6: sides are staggered: "me" opens first; the far side POSTs after me's sideband is attached
                // (v0.4.0-b2, owner ACBF9DFE: the FAR side opens first; me follows) at most 3 s later. Never two POSTs at once on the same account.
                LiveCall(side, host, k, onEvent, onState, onEnd, WebRtcPeer.factory(this),
                    waitTurn = if (me) lt.liveTurn else null, releaseTurn = if (me) null else lt.liveTurn,
                    instructions = LiveInstructions.get(this))
            }
        } else {
            val url = runCatching { Endpoint.live(cfg.optString("host"), cfg.optString("model", "gpt-4o-transcribe")) }.getOrNull()
            if (url == null || key == null || !ApiPlanRoute.allows(url)) null
            else key.useValue { k ->
                // Realtime: a failed side already closes both (LiveTranscription); the state labels are not shown.
                RealtimeTranscriber(url, k, onEvent, onState, onEnd, ApiPlanRoute)
            }
        }
    }

    // ---------------- notification ----------------

    private fun goForeground(inCall: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "זיהוי שיחות", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, CallScreenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CH).setSmallIcon(com.fire17.livecalltx.R.drawable.ic_stat_bubbles).setOngoing(true).setContentIntent(open)
        if (inCall) {
            val stop = PendingIntent.getService(this, 1, Intent(this, CallWatchService::class.java).setAction(STOP_CALL), PendingIntent.FLAG_IMMUTABLE)
            b.setContentTitle("שיחה פעילה").setContentText(CallScreenState.notice())
                .addAction(Notification.Action.Builder(null, "עצור", stop).build())
                .addAction(Notification.Action.Builder(null, "לא בשיחה הזו",
                    PendingIntent.getService(this, 3, Intent(this, CallWatchService::class.java).setAction(NOT_THIS_CALL), PendingIntent.FLAG_IMMUTABLE)).build())
        } else {
            val off = PendingIntent.getService(this, 2, Intent(this, CallWatchService::class.java).setAction(STOP_WATCH), PendingIntent.FLAG_IMMUTABLE)
            b.setContentTitle("מוכן").setContentText("יתחיל לבד בשיחה הבאה")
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
        endCall(byStop = true, reason = "SERVICE_DESTROYED")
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
        const val NOT_THIS_CALL = "com.fire17.livecalltx.call.NOT_THIS_CALL"
        const val PHONE_GRANTED = "com.fire17.livecalltx.call.PHONE_GRANTED"
        const val ENGINE_CHANGED = "com.fire17.livecalltx.call.ENGINE_CHANGED"
        const val DISCONNECT_LIVE = "com.fire17.livecalltx.call.DISCONNECT_LIVE"

        /** Starts the watcher if auto-start is on (app open, boot, update). Never throws. */
        fun start(ctx: Context) {
            if (!AutoStart.enabled(ctx) || !ReleaseGate.LOCAL_CALIBRATION_ENABLED) return
            runCatching { ctx.startForegroundService(Intent(ctx, CallWatchService::class.java)) }
        }
    }
}
