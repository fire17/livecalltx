package com.fire17.livecalltx.call

import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.EngineStatus
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.TranscriptEvent

/**
 * v0.3.0: one auto-started call, without Android types (unit-tested). Ties the call to the screen state and to
 * the per-side transcription, and closes the transcription on EVERY way a call session can end:
 *   [callEnded] -> CALL_ENDED, [captureEnded] with a failure -> CAPTURE_CRASHED, [stopped] -> STOPPED
 *   (Stop tap, service stop, onDestroy). A Realtime side's socket error closes both sides (LiveTranscription ERROR); a
 *   Live side's error ends only that side (v0.3.6). The
 *   JVM shutdown hook closes them on process death. Every end also wipes the screen's transcript from memory.
 */
class CallSessionCore(
    /** The person's choice, read at every (re)open. v0.3.6 (owner's order): the REMEMBERED pick (ModelChoice); a Live
     * pick starts every call in Live. First, so `CallSessionCore { ... }` still means the transcription factory. */
    private val wantLive: () -> Boolean = { false },
    /** v0.3.7/v0.3.9: the Live route label of ONE side (side -> "Mac (Codex)" / "APIPlan (ישיר)"); chip + banner + diag. */
    private val liveRoute: (Int) -> String = { "" },
    /** v0.3.11: "הצג תשובות של Live" (default OFF); read on every reply, so the call-screen switch acts at once. */
    private val showReplies: () -> Boolean = { false },
    /** v0.3.11: the active instructions (only their chip, length and preset label leave this class; never on the link). */
    private val instructions: () -> String = { "" },
    /** v0.3.12: the chosen engine's label for the chip ("Live 1.1" / "Realtime 2.1"), when a Live-style engine runs. */
    private val engineLabel: () -> String = { EngineStatus.LIVE_CHIP },
    /** v0.3.12: "realtime21" when the pick is Realtime 2.1 (else Live 1.1). */
    private val engineKind: () -> String = { "live11" },
    /** v0.4.0-b2: whether an APIPlan key is stored (the call screen says so plainly when it is not). */
    private val hasKey: () -> Boolean = { true },
    private val newTranscription: () -> LiveTranscription,
) {
    @Volatile var transcription: LiveTranscription? = null; private set
    /** v0.3.6: the person tapped "נתק Live" in THIS call: Live stays off until the toggle changes or the call ends. */
    @Volatile private var liveCutByUser = false
    @Volatile private var kind: CallScreenState.Kind? = null
    /** v0.3.6: each side's Live status, shown in the banner and on the Genie Link (fixed labels/numbers only). */
    private val liveMe = LiveBanner.Side()
    private val liveFar = LiveBanner.Side()
    private fun sideOf(side: Int) = if (side == PcmFrames.SIDE_ME) liveMe else liveFar
    private fun sideName(side: Int) = if (side == PcmFrames.SIDE_ME) "ME" else "FAR"

    fun callStarted(kind: CallScreenState.Kind?) {
        this.kind = kind; liveCutByUser = false
        // Every auto-started call has its own diag run from the first moment, so engine_active / call_kind / per_source
        // are always on the Genie Link (before v0.3.4 fix: a call before any visualizer run had no run at all).
        DiagStore.vizBegin(call = true)
        CallScreenState.begin(kind)
        openTranscription()
    }

    private fun openTranscription() {
        val live = wantLive() && !liveCutByUser
        val lt = newTranscription()
        lt.wantLive = live
        lt.engine = engineKind()
        transcription = lt
        liveMe.reset(); liveFar.reset()
        if (live) {
            // v0.3.6: Live 1.1 over WebRTC. The chip says "Live 1.1" while it is the pick; the banner says how each side is.
            DiagStore.vizLiveBegin()
            DiagStore.vizEngine(EngineStatus.Engine.LIVE.name)
            val rMe = liveRoute(PcmFrames.SIDE_ME); val rFar = liveRoute(PcmFrames.SIDE_FAR)
            val chip = when {
                engineKind() == "realtime21" || engineKind() == "4o_stream" -> engineLabel()
                rMe.isBlank() && rFar.isBlank() -> engineLabel()
                rMe == rFar -> "${engineLabel()} · $rMe"
                else -> "${engineLabel()} · אני: ${rMe.substringBefore(" (")} · הצד השני: ${rFar.substringBefore(" (")}"
            }
            CallScreenState.engine(chip, null)
            val ins = instructions()
            if (ins.isNotBlank()) {
                CallScreenState.instructionsChip(LiveInstructions.chip(ins))
                DiagStore.vizLiveInstructions(ins.length, LiveInstructions.preset(ins))
            }
            if (engineKind() == "live11") {
                routeLabel(rMe)?.let { DiagStore.vizLiveSide("ME", route = it) }
                routeLabel(rFar)?.let { DiagStore.vizLiveSide("FAR", route = it) }
            }
            showBanner()
        } else {
            CallScreenState.banner(null)
            // Until the server's ready says otherwise, Realtime is what is running.
            showEngine(EngineStatus.Engine.REALTIME, null)
        }
        val opened = lt.open(callActive = true) { side, e -> synchronized(this) { lastSide = side; onEvent(lt, live, e) {} } }
        TranscriberWiring.sink = if (opened) ({ side: Int, samples: ShortArray -> lt.append(side, samples) }) else null
        // v0.4.0-b2 (owner ACED184E): never silent. No key = no words = no judging; say exactly that, in big text.
        if (lt.gateOn && (!opened || !hasKey())) CallScreenState.status(CallScreenState.NO_KEY)
        else if (opened) CallScreenState.status(CallScreenState.CONNECTING)
    }

    private fun onEvent(lt: LiveTranscription, live: Boolean, e: TranscriptEvent, echo: () -> Unit) {
        if (transcription !== lt) return // late words after a reopen/end are dropped (the screen moved on)
        // (a closed transcription with nothing opened still belongs to this call; only a newer one replaces it)
        if (e is TranscriptEvent.Turn || e is TranscriptEvent.ReadyEngine || e == TranscriptEvent.Ready) CallScreenState.connected()
        when (e) {
            is TranscriptEvent.Turn -> CallScreenState.turn(lastSide, e)
            // v0.3.11: Live's replies: never on אני / הצד השני; the separate "Live" speaker only when turned on.
            is TranscriptEvent.Reply -> if (showReplies()) CallScreenState.turn(PcmFrames.SIDE_LIVE, TranscriptEvent.Turn(e.itemId, e.text, e.final, 0L))
            is TranscriptEvent.ReadyEngine -> { echo(); val (eng, line) = EngineStatus.resolve(live, e.engine); showEngine(eng, line) }
            // A ready WITHOUT an engine echo: Realtime is what runs (and, if Live was asked for, say so plainly).
            TranscriptEvent.Ready -> { val (eng, line) = EngineStatus.resolve(live, null); showEngine(eng, line) }
            else -> Unit
        }
    }
    /** The side of the event being handled (set just before [onEvent], on the reader thread). */
    @Volatile private var lastSide = 0

    private fun showEngine(engine: EngineStatus.Engine, line: String?) {
        CallScreenState.engine(engine.label, line)
        DiagStore.vizEngine(engine.name)
    }

    /**
     * v0.3.6: one Live 1.1 session's fixed state (LiveCall.onState). Recorded per side (banner + Genie Link). A side
     * that ends ends ONLY itself: the other side stays in Live (half-success, shown plainly). Nothing ever switches to
     * Realtime by itself; the person decides with the toggle (owner ACD24339 / AC812DF3).
     */
    @Synchronized fun liveState(lt: LiveTranscription, side: Int, state: String) {
        if (transcription !== lt) return
        if (state.startsWith(com.fire17.livecalltx.stt.RolloverSide.ROLL)) return rollState(lt, side, state.removePrefix(com.fire17.livecalltx.stt.RolloverSide.ROLL))
        if (!lt.wantLive) {
            // v0.4.0-b2 (owner ACBF9DFE): on Realtime/4o a side's socket error closes both sides: say so, in red, with
            // the fixed label only (HTTP_401, RT_…; anything else is shown as a generic error, never server text).
            if (state.startsWith("socket_error:")) { CallScreenState.sideDead(side); CallScreenState.status(CallScreenState.dropped(side, state.removePrefix("socket_error:"))) }
            return
        }
        val s = sideOf(side); val n = sideName(side)
        when {
            state.startsWith(LiveCall.STEP) -> { val step = state.removePrefix(LiveCall.STEP); s.step = step; if (step == "OK") s.ok = true; DiagStore.vizLiveSide(n, step = step) }
            state.startsWith("live:http:") -> state.removePrefix("live:http:").toIntOrNull()?.let { s.http = it; DiagStore.vizLiveHttp(it); DiagStore.vizLiveSide(n, http = it) }
            state == LiveCall.UPDATED -> { s.updated = true; if (liveMe.updated && liveFar.updated) DiagStore.vizLiveUpdated(true) }
            state.startsWith(LiveCall.ENGINE) -> DiagStore.vizLiveSide(n, engine = state.removePrefix(LiveCall.ENGINE))
            state.startsWith(com.fire17.livecalltx.stt.MacLiveCall.HOME) -> DiagStore.vizLiveSide(n, home = state.removePrefix(com.fire17.livecalltx.stt.MacLiveCall.HOME))
            state.startsWith(com.fire17.livecalltx.stt.MacLiveCall.MOD) -> DiagStore.vizLiveSide(n, modality = state.removePrefix(com.fire17.livecalltx.stt.MacLiveCall.MOD))
            state.startsWith(LiveCall.WARN + "RT_") -> { DiagStore.vizLiveError(n, state.removePrefix(LiveCall.WARN)); synchronized(s.warns) { s.warns += state.removePrefix(LiveCall.WARN) } }
            state.startsWith(LiveCall.WARN) -> { val w = state.removePrefix(LiveCall.WARN); synchronized(s.warns) { s.warns += w }; DiagStore.vizLiveSide(n, warn = w) }
            state.startsWith(LiveCall.UNWARN) -> { val w = state.removePrefix(LiveCall.UNWARN); if (!synchronized(s.warns) { s.warns.remove(w) }) return }
            state.startsWith(com.fire17.livecalltx.stt.Stream4oCall.COUNT) -> {
                val p = state.removePrefix(com.fire17.livecalltx.stt.Stream4oCall.COUNT).split(":")
                DiagStore.vizLiveCount(n, p[0], p.getOrNull(1)?.toIntOrNull() ?: 1); return
            }
            state == com.fire17.livecalltx.stt.Realtime21Call.REPLY_DELTA -> { DiagStore.vizLiveCount(n, "reply_deltas"); return }
            state == com.fire17.livecalltx.stt.Realtime21Call.TOOL_CALL -> { DiagStore.vizLiveCount(n, "tool_calls"); return }
            state.startsWith(LiveCall.FRAME) -> {
                val parts = state.removePrefix(LiveCall.FRAME).split(":")
                DiagStore.vizLiveFrame(n, parts.getOrNull(0) ?: "other", parts.getOrNull(1) ?: "none", parts.getOrNull(2)?.toIntOrNull() ?: 0)
                return // counters only: the banner does not change
            }
            state.startsWith("socket_error:") -> {
                val reason = state.removePrefix("socket_error:")
                if (s.end == null) { s.end = reason; DiagStore.vizLiveSide(n, end = reason); DiagStore.vizLiveEnd(reason) }
                CallScreenState.sideDead(side)
            }
            else -> return
        }
        showBanner()
    }

    private fun routeLabel(r: String): String? = when {
        r.startsWith("Mac") -> "MAC"
        r.startsWith("APIPlan") -> "APIPLAN"
        else -> null
    }

    /** v0.3.14: a side's rollover / reconnect (any engine; counts + fixed labels only). */
    private fun rollState(lt: LiveTranscription, side: Int, what: String) {
        val s = sideOf(side); val n = sideName(side)
        when {
            what == "rollover" -> DiagStore.vizLiveCount(n, "rollovers")
            what == "session" -> DiagStore.vizLiveSessionStart(n)
            what == "reconnecting" -> s.reconnecting = true
            what == "reconnected" -> { s.reconnecting = false; DiagStore.vizLiveCount(n, "reconnects") }
            what.startsWith("reconnect:") -> DiagStore.vizLiveReconnectReason(n, what.removePrefix("reconnect:"))
            else -> return
        }
        if (lt.wantLive) showBanner()
        // 4o Transcribe has no Live banner: one plain status line while a side reconnects.
        else if (what == "reconnecting" || what == "reconnected")
            CallScreenState.status(if (liveMe.reconnecting || liveFar.reconnecting) LiveBanner.RECONNECTING else "")
    }

    private fun showBanner() {
        val rt21 = engineKind() != "live11"
        val v = LiveBanner.view(liveMe, liveFar, liveCutByUser,
            if (rt21) "" else liveRoute(PcmFrames.SIDE_ME).substringBefore(" ("), if (rt21) "" else liveRoute(PcmFrames.SIDE_FAR).substringBefore(" ("))
        CallScreenState.banner(CallScreenState.Banner(v.lines, v.canDisconnect, v.problem))
    }

    /** Tests: feed one event of [side] through the same path the sockets use. */
    internal fun deliverForTest(side: Int, e: TranscriptEvent) {
        val lt = transcription ?: return
        synchronized(this) { lastSide = side; onEvent(lt, lt.wantLive, e) {} }
    }

    /** v0.3.6: the banner's "נתק Live": hang up both Live sides for THIS call, show it, and do nothing else (no
     * Realtime by itself; the person picks it with the toggle). */
    @Synchronized fun disconnectLive() {
        val lt = transcription ?: return
        if (!lt.wantLive || liveCutByUser) return
        liveCutByUser = true
        DiagStore.vizLiveEnd("HUNG_UP")
        listOf("ME" to liveMe, "FAR" to liveFar).forEach { (n, s) -> if (s.end == null) { s.end = "HUNG_UP"; DiagStore.vizLiveSide(n, end = "HUNG_UP") } }
        TranscriberWiring.sink = null
        lt.close(LiveTranscription.Close.STOPPED)
        showBanner()
    }

    /** The person switched Realtime/Live mid-call: reconnect both sides cleanly (the screen keeps its words).
     * v0.3.6: a fresh Live pick also clears an earlier "נתק Live" (the toggle is the person's decision). */
    @Synchronized fun engineChanged() {
        val lt = transcription ?: return
        val want = wantLive()
        if (want && liveCutByUser) liveCutByUser = false
        else if (lt.wantLive == want) return
        if (lt.wantLive && !liveCutByUser) DiagStore.vizLiveEnd("HUNG_UP")
        lt.close(LiveTranscription.Close.STOPPED)
        openTranscription()
    }

    /** The shell capture ended. A VoIP call ending is a normal end; anything else but our own Stop is a crash. */
    fun captureEnded(reason: String) = when (reason) {
        "STOPPED" -> Unit
        "VOIP_CALL_ENDED" -> end(LiveTranscription.Close.CALL_ENDED)
        else -> end(LiveTranscription.Close.CAPTURE_CRASHED)
    }

    fun callEnded() = end(LiveTranscription.Close.CALL_ENDED)
    fun stopped() = end(LiveTranscription.Close.STOPPED)

    private fun end(reason: LiveTranscription.Close) {
        val lt = transcription
        if (lt?.wantLive == true) {
            DiagStore.vizLiveEnd("HUNG_UP")
            listOf("ME" to liveMe, "FAR" to liveFar).forEach { (n, s) -> if (s.end == null) DiagStore.vizLiveSide(n, end = "HUNG_UP") }
        }
        DiagStore.vizEnd()
        TranscriberWiring.sink = null
        lt?.close(reason)
        transcription = null
        CallScreenState.clear()
    }
}
