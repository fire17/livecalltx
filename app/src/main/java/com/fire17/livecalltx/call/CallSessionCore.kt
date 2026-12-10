package com.fire17.livecalltx.call

import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.EngineStatus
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

    fun callStarted(kind: CallScreenState.Kind?) {
        this.kind = kind; liveFailedThisCall = false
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
        // Until the server's ready says otherwise, Realtime is what is running.
        showEngine(EngineStatus.Engine.REALTIME, null)
        val opened = lt.open(callActive = true) { side, e -> synchronized(this) { lastSide = side; onEvent(lt, live, e) {} } }
        TranscriberWiring.sink = if (opened) ({ side: Int, samples: ShortArray -> lt.append(side, samples) }) else null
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
        CallScreenState.engine(engine.label, line)
        DiagStore.vizEngine(engine.name)
    }

    /** Tests: feed one event of [side] through the same path the sockets use. */
    internal fun deliverForTest(side: Int, e: TranscriptEvent) {
        val lt = transcription ?: return
        synchronized(this) { lastSide = side; onEvent(lt, lt.wantLive, e) {} }
    }

    /** v0.3.4: Live asked for, but the server errored / never got ready: fall back to Realtime for THIS call, once. */
    fun liveFailed() {
        if (liveFailedThisCall || transcription?.wantLive != true) return
        liveFailedThisCall = true
        transcription?.close(LiveTranscription.Close.ERROR)
        openTranscription()
        CallScreenState.engine(EngineStatus.Engine.REALTIME.label, EngineStatus.NOT_AVAILABLE)
    }

    /** v0.3.4: the person switched Realtime/Live mid-call: reconnect both sides cleanly (the screen keeps its words). */
    fun engineChanged() {
        val lt = transcription ?: return
        if (lt.wantLive == (wantLive() && !liveFailedThisCall)) return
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
        DiagStore.vizEnd()
        TranscriberWiring.sink = null
        transcription?.close(reason)
        transcription = null
        CallScreenState.clear()
    }
}
