package com.fire17.livecalltx.stt

import com.fire17.livecalltx.ReleaseGate
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v0.3.7: ONE Live 1.1 session for ONE call side over the "Mac (Codex)" route (owner ACC4D8B5: the default Live route
 * until APIPlan's own Live route is confirmed). The same WebRTC peer as the APIPlan route ([LiveCall.Rtc], WebRtcPeer
 * on the phone: input = this side's Shizuku PCM, remote audio muted), but the SDP offer goes to OUR Mac host over the
 * Genie Link ([MacRelay]); the host starts the session with its own Codex login (`thread/realtime/start`, the same
 * params as New Live, outputModality "text" tried first) and returns the answer SDP. Transcripts come back as Mac
 * events. Media goes phone <-> OpenAI directly.
 *
 * Fixed states to [onState] (same vocabulary as [LiveCall]): "live:step:<MAC|ICE|OK>", "live:mod:<text|audio>",
 * [LiveCall.READY], "live:warn:SPOKE", "socket_error:<MAC_OFFLINE|MAC_TIMEOUT|NOT_LOGGED_IN|…|ICE_FAILED|GUARD_CAP>".
 * The 5-minute cap is the only automatic hang-up; never a retry. Pure JVM (seams), unit-tested.
 */
class MacLiveCall(
    private val side: Int,
    private val onEvent: (TranscriptEvent) -> Unit,
    private val onState: (String) -> Unit,
    private val onEnd: () -> Unit,
    private val rtcFactory: LiveCall.Rtc.Factory,
    private val relay: Relay = Relay.DEFAULT,
    private val timer: LiveCall.Timer = LiveCall.Timer.DEFAULT,
    /** Tests only. Production never passes it (scanned by LiveTranscriptionTest). */
    private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED },
    private val waitTurn: LiveTurn? = null,
    private val releaseTurn: LiveTurn? = null,
    /** v0.3.11: the person's instructions, given to the Mac for thread/realtime/start. */
    private val instructions: String? = null,
) : LiveTranscription.SideSession {

    /** The Mac link (MacRelay in production, a fake in tests). */
    interface Relay {
        val hostAlive: Boolean
        fun offer(id: String, side: Int, sdp: String, timeoutMs: Long, listener: MacRelay.SideListener, instructions: String? = null): MacRelay.Answer
        fun hangup(id: String)
        companion object {
            val DEFAULT = object : Relay {
                override val hostAlive get() = MacRelay.hostAlive
                override fun offer(id: String, side: Int, sdp: String, timeoutMs: Long, listener: MacRelay.SideListener, instructions: String?) =
                    MacRelay.offer(id, side, sdp, timeoutMs, listener, instructions)
                override fun hangup(id: String) = MacRelay.hangup(id)
            }
        }
    }

    private val id = "lctx_" + java.util.UUID.randomUUID().toString().replace("-", "")
    private val ended = AtomicBoolean(false)
    @Volatile private var rtc: LiveCall.Rtc? = null
    @Volatile private var answered = false
    @Volatile private var connected = false
    @Volatile private var readySent = false
    private val timers = ArrayList<() -> Unit>()
    private val folds = HashMap<String, Fold>()
    private val assistantItems = HashSet<String>()
    private var spokeWarned = false

    private class Fold(val method: String, var text: String, var final: Boolean)

    override fun start() {
        if (!gate()) { terminate("socket:blocked_offline_release"); return }
        later(LiveCall.CAP_MS) { fail("GUARD_CAP") }
        Thread({ run() }, "lctx-live-mac").start()
    }

    /** Audio flows once the Mac's answer is applied (the session was started text-only by the Mac). */
    override fun append(samples16k: ShortArray) { if (answered && !ended.get()) rtc?.push(samples16k) }
    override fun finish() = terminate("socket:stopped")
    override fun cancel() = terminate("socket:stopped")

    private val listener = object : LiveCall.Rtc.Listener {
        override fun onConnected() { connected = true; maybeReady() }
        override fun onFailed() = fail("ICE_FAILED")
        override fun onChannelText(text: String) = Unit // the Mac route's transcripts come from the Mac
        override fun onRemoteSpeech() = warnSpoke()
    }

    private val macEvents = object : MacRelay.SideListener {
        override fun onEvent(json: JSONObject) = macEvent(json)
    }

    private fun run() {
        try {
            val peer = rtcFactory.create(side, listener) ?: return fail("RTC_FAILED")
            rtc = peer
            if (ended.get()) return cleanup()
            val offer = peer.offer()
            if (offer == null || !offer.startsWith("v=0") || offer.length > MacRelay.MAX_SDP) return fail("RTC_FAILED")
            waitTurn?.await(LiveCall.STAGGER_MS)
            if (ended.get()) return cleanup()
            if (!relay.hostAlive) return fail("MAC_OFFLINE")
            onState(LiveCall.STEP + "MAC")
            when (val a = relay.offer(id, side, offer, ANSWER_MS, macEvents, instructions)) {
                is MacRelay.Answer.Failed -> { if (a.status > 0) onState("live:http:${a.status}"); return fail(a.reason) }
                is MacRelay.Answer.Ok -> {
                    releaseTurn?.release()
                    if (ended.get()) return cleanup()
                    a.modality?.let { onState(MOD + it) }
                    a.home?.let { onState(HOME + it) }
                    later(LiveCall.ICE_MS) { if (!connected) fail("ICE_FAILED") }
                    if (!peer.answer(a.sdp)) return fail("ICE_FAILED")
                    answered = true
                    onState(LiveCall.STEP + "ICE")
                    maybeReady()
                }
            }
        } catch (_: Exception) {
            fail("IO_ERROR")
        }
    }

    /** One event from the Mac host for this side: transcripts (deduped by item id) or the session ending. */
    private fun macEvent(j: JSONObject) {
        if (ended.get()) return
        when (j.optString("type")) {
            "transcript" -> transcript(j)
            "ended" -> fail(MacRelay.label(j.optString("reason")) ?: "REMOTE_CLOSED")
            "error" -> fail("REALTIME_ERROR")
        }
    }

    private fun transcript(j: JSONObject) {
        val item = j.optString("itemId").take(80).ifBlank { return }
        val method = j.optString("method").take(64)
        val text = j.optString("text").take(16_000)
        val final = j.optBoolean("final")
        val e: TranscriptEvent.Turn = synchronized(folds) {
            // The model's own speech is never shown as the caller's words; it is a visible warning instead.
            if (j.optString("role") == "assistant") assistantItems += item
            if (item in assistantItems) {
                warnSpoke()
                // v0.3.11: Live's own reply, shown as the separate "Live" speaker only when the person turned it on.
                val rf = folds.getOrPut("r:$item") { Fold(method, "", false) }
                rf.text = if (final) text.ifEmpty { rf.text } else (rf.text + text).take(16_000)
                val r = TranscriptEvent.Reply("live-$side-$item", rf.text, final)
                if (final) folds.remove("r:$item")
                onEvent(r); return
            }
            val f = folds[item]
            if (f?.final == true) return
            val fold = f ?: Fold(method, "", false).also { folds[item] = it; while (folds.size > 400) folds.remove(folds.keys.first()) }
            when {
                final -> { if (text.isNotEmpty()) fold.text = text; fold.final = true }
                method != fold.method -> return // the same item's other stream: a duplicate
                else -> fold.text = (fold.text + text).take(16_000)
            }
            TranscriptEvent.Turn(item, fold.text, fold.final, 0L)
        }
        onEvent(e)
    }

    private fun warnSpoke() {
        if (ended.get()) return
        val first = synchronized(folds) { if (spokeWarned) false else { spokeWarned = true; true } }
        if (first) onState(LiveCall.WARN + "SPOKE")
    }

    private fun maybeReady() {
        if (connected && answered && !readySent && !ended.get()) { readySent = true; onState(LiveCall.STEP + "OK"); onState(LiveCall.READY) }
    }

    private fun later(ms: Long, task: () -> Unit) {
        val cancel = timer.after(ms) { if (!ended.get()) task() }
        synchronized(timers) { timers += cancel }
        if (ended.get()) cancel()
    }

    private fun fail(reason: String) {
        if (!ended.compareAndSet(false, true)) return
        onState("socket_error:$reason")
        stop()
    }

    private fun terminate(state: String) {
        if (!ended.compareAndSet(false, true)) return
        onState(state)
        stop()
    }

    private fun stop() {
        releaseTurn?.release()
        synchronized(timers) { timers.forEach { c -> runCatching { c() } }; timers.clear() }
        cleanup()
        onEnd()
    }

    @Volatile private var cleaned = false
    private fun cleanup() {
        if (cleaned) return
        cleaned = true
        runCatching { relay.hangup(id) }
        rtc?.let { r -> Thread({ runCatching { r.close() } }, "lctx-live-mac-close").start() }
    }

    override fun toString() = "MacLiveCall([redacted])"

    companion object {
        const val MOD = "live:mod:"
        /** v0.3.9: which Codex home on the Mac served this side ("1" = codex-home, "2" = codex-home-2). */
        const val HOME = "live:home:"
        /** The Mac may need a fresh Codex thread + session start (~2-5 s); allow up to 45 s. */
        const val ANSWER_MS = 45_000L
    }
}
