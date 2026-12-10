package com.fire17.livecalltx.call

import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.EngineStatus
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.TranscriptEvent

/**
 * v0.3.0: one auto-started call, without Android types (unit-tested). Ties the call to the screen state and to
 * the per-side transcription, and closes the transcription on EVERY way a call session can end:
 *   [callEnded] -> CALL_ENDED, [captureEnded] with a failure -> CAPTURE_CRASHED, [stopped] -> STOPPED
 *   (Stop tap, service stop, onDestroy). A side's socket error closes both sides (LiveTranscription ERROR) and the
 *   JVM shutdown hook closes them on process death. Every end also wipes the screen's transcript from memory.
 */
class CallSessionCore(
    /** The person's choice, read at every (re)open. v0.3.5: memory only (ModelChoice), never persisted; every call
     * starts Realtime and its end resets to Realtime. First, so `CallSessionCore { ... }` still means the factory. */
    private val wantLive: () -> Boolean = { false },
    private val newTranscription: () -> LiveTranscription,
) {
    @Volatile var transcription: LiveTranscription? = null; private set
    /** v0.3.4: Live failed in THIS call (error / no ready): stay on Realtime until the call ends. */
    @Volatile private var liveFailedThisCall = false
    @Volatile private var kind: CallScreenState.Kind? = null
    /** v0.3.5: the plain line after Live ended by itself; kept for the rest of the call (Realtime's ready keeps it). */
    @Volatile private var fallbackLine: String? = null
    /** v0.3.5: the Live sides that confirmed session.updated / are fully ready (connected + updated). */
    private val liveUpdated = HashSet<Int>()
    private val liveReady = HashSet<Int>()

    fun callStarted(kind: CallScreenState.Kind?) {
        this.kind = kind; liveFailedThisCall = false; fallbackLine = null
        ModelChoice.callStarted() // Live OFF by default, every call (unless tapped right before it)
        // Every auto-started call has its own diag run from the first moment, so engine_active / call_kind / per_source
        // are always on the Genie Link (before v0.3.4 fix: a call before any visualizer run had no run at all).
        DiagStore.vizBegin()
        CallScreenState.begin(kind)
        openTranscription()
    }

    private fun openTranscription() {
        val live = wantLive() && !liveFailedThisCall
        val lt = newTranscription()
        lt.wantLive = live
        transcription = lt
        synchronized(liveReady) { liveUpdated.clear(); liveReady.clear() }
        if (live) {
            // v0.3.5 Live 1.1 over WebRTC: the chip says Live only once BOTH sides are connected and session.updated.
            DiagStore.vizLiveBegin()
            DiagStore.vizEngine(EngineStatus.Engine.REALTIME.name) // not LIVE until both sides are confirmed
            CallScreenState.engine(EngineStatus.Engine.REALTIME.label, EngineStatus.LIVE_CONNECTING)
        } else {
            // Until the server's ready says otherwise, Realtime is what is running.
            showEngine(EngineStatus.Engine.REALTIME, null)
        }
        val opened = lt.open(callActive = true) { side, e -> synchronized(this) { lastSide = side; onEvent(lt, live, e) {} } }
        TranscriberWiring.sink = if (opened) ({ side: Int, samples: ShortArray -> lt.append(side, samples) }) else null
        // No key/host: Realtime could not open either, so there is nothing to fall back to; say so plainly.
        if (!opened && live) CallScreenState.engine(EngineStatus.Engine.REALTIME.label, null)
        if (!opened && lt.gateOn) CallScreenState.status("התמלול לא פעיל: אין מפתח APIPlan במכשיר")
    }

    private fun onEvent(lt: LiveTranscription, live: Boolean, e: TranscriptEvent, echo: () -> Unit) {
        if (transcription !== lt) return // late words after a reopen/end are dropped (the screen moved on)
        // (a closed transcription with nothing opened still belongs to this call; only a newer one replaces it)
        when (e) {
            is TranscriptEvent.Turn -> CallScreenState.turn(lastSide, e)
            is TranscriptEvent.ReadyEngine -> { echo(); val (eng, line) = EngineStatus.resolve(live, e.engine); showEngine(eng, line) }
            // A ready WITHOUT an engine echo: Realtime is what runs (and, if Live was asked for, say so plainly).
            TranscriptEvent.Ready -> { val (eng, line) = EngineStatus.resolve(live, null); showEngine(eng, line) }
            else -> Unit
        }
    }
    /** The side of the event being handled (set just before [onEvent], on the reader thread). */
    @Volatile private var lastSide = 0

    private fun showEngine(engine: EngineStatus.Engine, line: String?) {
        CallScreenState.engine(engine.label, line ?: fallbackLine)
        DiagStore.vizEngine(engine.name)
    }

    /**
     * v0.3.5: one Live 1.1 session's fixed state (LiveCall.onState, on the main thread in the service).
     * Both sides ready => the chip says Live. Any side ending by itself (a guard trip or a failure) ends BOTH (the
     * transcription closes every side) and this call falls back to Realtime, once, never retrying Live.
     */
    @Synchronized fun liveState(lt: LiveTranscription, side: Int, state: String) {
        if (transcription !== lt || !lt.wantLive || liveFailedThisCall) return
        when {
            state.startsWith("live:http:") -> state.removePrefix("live:http:").toIntOrNull()?.let { DiagStore.vizLiveHttp(it) }
            state == LiveCall.UPDATED -> if (synchronized(liveReady) { liveUpdated.add(side); liveUpdated.size == 2 }) DiagStore.vizLiveUpdated(true)
            state == LiveCall.READY -> if (synchronized(liveReady) { liveReady.add(side); liveReady.size == 2 }) {
                CallScreenState.engine(EngineStatus.LIVE_CHIP, null)
                DiagStore.vizEngine(EngineStatus.Engine.LIVE.name)
            }
            state.startsWith("socket_error:") -> liveEnded(state.removePrefix("socket_error:"))
        }
    }

    /** Live ended by itself: hang up both sides, Realtime for the rest of THIS call, one plain line. Never a retry. */
    private fun liveEnded(reason: String) {
        if (liveFailedThisCall) return
        liveFailedThisCall = true
        DiagStore.vizLiveEnd(reason)
        ModelChoice.fellBack()
        fallbackLine = EngineStatus.liveEndLine(reason)
        transcription?.close(LiveTranscription.Close.ERROR)
        openTranscription()
        CallScreenState.engine(EngineStatus.Engine.REALTIME.label, fallbackLine)
    }

    /** Tests: feed one event of [side] through the same path the sockets use. */
    internal fun deliverForTest(side: Int, e: TranscriptEvent) {
        val lt = transcription ?: return
        synchronized(this) { lastSide = side; onEvent(lt, lt.wantLive, e) {} }
    }

    /** Live asked for, but it could not run: fall back to Realtime for THIS call, once. */
    fun liveFailed() { if (transcription?.wantLive == true) liveEnded("UNAVAILABLE") }

    /** The person switched Realtime/Live mid-call: reconnect both sides cleanly (the screen keeps its words).
     * v0.3.5: after Live ended by itself in this call, a Live tap does not retry it: the toggle goes back to Realtime. */
    fun engineChanged() {
        val lt = transcription ?: return
        if (liveFailedThisCall && wantLive()) { ModelChoice.fellBack(); CallScreenState.engine(EngineStatus.Engine.REALTIME.label, fallbackLine); return }
        if (lt.wantLive == (wantLive() && !liveFailedThisCall)) return
        if (lt.wantLive) DiagStore.vizLiveEnd("HUNG_UP")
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
        ModelChoice.callEnded() // a Live pick never outlives its call
        if (transcription?.wantLive == true && !liveFailedThisCall) DiagStore.vizLiveEnd("HUNG_UP")
        DiagStore.vizEnd()
        TranscriberWiring.sink = null
        transcription?.close(reason)
        transcription = null
        CallScreenState.clear()
    }
}
