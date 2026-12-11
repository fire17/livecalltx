package com.fire17.livecalltx.stt

import com.fire17.livecalltx.ReleaseGate
import com.fire17.livecalltx.shizu.tap.PcmFrames
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v0.3.0: one live transcription session PER CALL SIDE (PcmFrames.SIDE_ME / SIDE_FAR), each its own
 * [RealtimeTranscriber] on the pinned APIPlan route ([ApiPlanRoute]). Transcript events go to [onEvent] only
 * (the in-memory call screen). Nothing here stores, logs or forwards text.
 *
 * Lifecycle (every path closes every socket):
 *  - [open] refuses unless the gate is on AND a call is active;
 *  - [close] CALL_ENDED (graceful stop, then close), ERROR (any side failed: both close), CAPTURE_CRASHED,
 *    STOPPED (Stop tap / service stop / onDestroy), PROCESS_DEATH (JVM shutdown hook).
 */
class LiveTranscription(
    private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED },
    /** Builds one side's session (null = no key/config: nothing opens). Never called while the gate is off.
     * v0.3.5: a [RealtimeTranscriber] (Realtime) or a [LiveCall] (Live 1.1 over WebRTC). */
    private val factory: (side: Int, onEvent: (TranscriptEvent) -> Unit, onEnd: () -> Unit) -> SideSession?,
) {
    /** One side's session. When ANY side ends by itself, every side is closed (Close.ERROR). */
    interface SideSession { fun start(); fun append(samples16k: ShortArray); fun finish(); fun cancel() }
    /** v0.3.14: builds ONE upstream session of a side for [RolloverSide] ([gen] = 0, 1, 2 … per side). Always the same
     * engine: a rollover or a reconnect never switches engines (owner ACD24339). */
    fun interface SideFactory {
        fun create(side: Int, gen: Int, onEvent: (TranscriptEvent) -> Unit, onEnd: () -> Unit, onState: (String) -> Unit): SideSession?
    }

    /** v0.3.5: true = the factory opens Live 1.1 over WebRTC ([LiveCall]); false = Realtime. Set before [open].
     * v0.3.6: in Live, one side ending does NOT close the other (half-success stays visible, owner's order). */
    @Volatile var wantLive: Boolean = false
    /** v0.3.12: the per-side engine when [wantLive]: "live11" (Live 1.1) or "realtime21" (gpt-realtime-2.1 proxy). */
    @Volatile var engine: String = "live11"
    /** v0.3.6: the Live stagger between the two sides of THIS call. */
    val liveTurn = LiveTurn()
    enum class Close { CALL_ENDED, ERROR, CAPTURE_CRASHED, STOPPED, PROCESS_DEATH }

    private val sides = ConcurrentHashMap<Int, SideSession>()
    private val closed = AtomicBoolean(false)
    @Volatile var closeReason: Close? = null; private set
    private val hook = Thread({ close(Close.PROCESS_DEATH) }, "lctx-live-shutdown")

    /** Opens one session per side. False (and nothing opened) when the gate is off or no call is active. */
    fun open(callActive: Boolean, onEvent: (side: Int, TranscriptEvent) -> Unit): Boolean {
        if (!gate() || !callActive || closed.get()) return false
        for (side in listOf(PcmFrames.SIDE_ME, PcmFrames.SIDE_FAR)) {
            val tx = factory(side, { e -> onEvent(side, e) }, { if (!closed.get() && !wantLive) close(Close.ERROR) }) ?: run { close(Close.ERROR); return false }
            sides[side] = tx
        }
        runCatching { Runtime.getRuntime().addShutdownHook(hook) }
        sides.values.forEach { it.start() }
        return !closed.get()
    }

    /** One 16 kHz mono PCM16 block of one side. Ignored when closed or for an unknown side. */
    fun append(side: Int, samples16k: ShortArray) { if (!closed.get()) sides[side]?.append(samples16k) }

    /** Closes every side. CALL_ENDED lets the server finish the last words (stop, then close within 12 s). */
    fun close(reason: Close) {
        if (!closed.compareAndSet(false, true)) return
        closeReason = reason
        sides.values.forEach { if (reason == Close.CALL_ENDED) it.finish() else it.cancel() }
        sides.clear()
        if (reason != Close.PROCESS_DEATH) runCatching { Runtime.getRuntime().removeShutdownHook(hook) }
    }

    val isOpen: Boolean get() = !closed.get() && sides.isNotEmpty()
    val gateOn: Boolean get() = gate()
}
