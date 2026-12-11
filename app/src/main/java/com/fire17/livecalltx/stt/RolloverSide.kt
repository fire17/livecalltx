package com.fire17.livecalltx.stt

import java.util.concurrent.atomic.AtomicBoolean

/**
 * v0.3.14 (owner ACE4ACD6: "I don't want any limits ... It needs to go indefinitely"): ONE call side's transcription
 * for the WHOLE call, whatever the engine. There is no time cap any more; the only end is the call ending (or the
 * person's Stop). Upstream sessions have their own limits, so this wraps the engine's session and keeps it alive:
 *
 *  - ROLLOVER before the documented limit ([periodMs], 80% of it; 25 min when no limit is documented):
 *    make-before-break ([overlap], the proxy sockets): the new session opens in parallel, audio keeps going to the old
 *    one until the new one reports ready, then switches; the old one is finished (its tail committed, ≤3 s) and closed.
 *    break-before-make (Live 1.1, whose account holds one call: srv2 ledger 502s): the old one is finished first, audio
 *    is buffered until the new one is ready, then flushed into it. No audio is dropped either way.
 *  - RECONNECT on an unexpected drop: the SAME engine on the same side, backoff 1, 2, 4, 8, 15, 15 … s, for as long as
 *    the call lasts; audio is buffered meanwhile (≤30 s, oldest dropped beyond, counted). Never another engine.
 *    A refusal ([TERMINAL]: 401 / 403 / no key / route refused) stops this side and is shown; no retry loop.
 *  - KEEPALIVE: a side that appended nothing for [KEEPALIVE_MS] gets 20 ms of silence, so the proxy's 600 s idle
 *    timeout (APIPlan api.ts:3749, `idleTimeout: 600`) is never reached.
 * Item ids of later sessions are prefixed "g<n>:" so their bubbles never collide with earlier ones.
 * Fixed state labels only ([ROLL] + rollover / reconnecting / reconnected / reconnect:<REASON> / session / refused:<R>).
 * Pure JVM (Timer seam), unit-tested with fake time.
 */
class RolloverSide(
    private val side: Int,
    private val factory: LiveTranscription.SideFactory,
    private val onEvent: (TranscriptEvent) -> Unit,
    private val onState: (String) -> Unit,
    private val onEnd: () -> Unit,
    private val timer: LiveCall.Timer,
    private val periodMs: Long,
    private val overlap: Boolean,
) : LiveTranscription.SideSession {

    private inner class Gen(val n: Int) {
        var session: LiveTranscription.SideSession? = null
        @Volatile var ready = false
        @Volatile var dead = false
    }

    private val done = AtomicBoolean(false)
    private val lock = Any()
    @Volatile private var current: Gen? = null
    @Volatile private var pending: Gen? = null          // make-before-break: the new session, not ready yet
    private var genSeq = 0
    private val buffer = ArrayDeque<ShortArray>()
    private var buffered = 0
    @Volatile var droppedSamples = 0L; private set
    private var backoffIdx = 0
    private var appendedSinceTick = false
    private val cancels = ArrayList<() -> Unit>()
    @Volatile private var reconnecting = false

    /** Builds the first session. False when the engine cannot open at all (no key/config): nothing starts. */
    fun create(): Boolean {
        val g = newGen() ?: return false
        current = g
        return true
    }

    override fun start() {
        val g = current ?: return
        g.session?.start()
        schedule(periodMs) { rollover() }
        keepalive()
    }

    override fun append(samples16k: ShortArray) {
        if (done.get()) return
        val target = synchronized(lock) {
            appendedSinceTick = true
            val g = current
            if (g != null && g.ready && !g.dead) g else { bufferLocked(samples16k); null }
        }
        target?.session?.append(samples16k)
    }

    override fun finish() = end { it.finish() }
    override fun cancel() = end { it.cancel() }

    private fun end(how: (LiveTranscription.SideSession) -> Unit) {
        if (!done.compareAndSet(false, true)) return
        synchronized(lock) { cancels.forEach { c -> runCatching { c() } }; cancels.clear() }
        listOfNotNull(current, pending).forEach { g -> g.session?.let { s -> runCatching { how(s) } } }
    }

    // ---------------- sessions ----------------

    private fun newGen(): Gen? {
        val g = Gen(genSeq++)
        val s = factory.create(side, g.n,
            { e -> onEvent(if (g.n == 0) e else prefix(e, g.n)) },
            { /* the session ended: handled through its state */ },
            { st -> state(g, st) }) ?: return null
        g.session = s
        return g
    }

    private fun prefix(e: TranscriptEvent, n: Int): TranscriptEvent = when (e) {
        is TranscriptEvent.Turn -> e.copy(itemId = "g$n:${e.itemId}")
        is TranscriptEvent.Reply -> e.copy(itemId = "g$n:${e.itemId}")
        else -> e
    }

    private fun state(g: Gen, st: String) {
        if (done.get()) return
        val isCurrent = g === current; val isPending = g === pending
        if (!isCurrent && !isPending) return                              // an old session settling: its text still flows
        when {
            st == LiveCall.READY || st == "socket:live" -> { onState(st); ready(g) }
            st.startsWith("socket_error:") || st == "socket:done" || st == "socket:stopped" -> {
                if (g.dead) return
                g.dead = true
                val reason = if (st.startsWith("socket_error:")) st.removePrefix("socket_error:").uppercase().replace(Regex("[^A-Z0-9_]"), "_").take(32)
                    else if (st == "socket:done") "SERVER_DONE" else "STOPPED"
                if (reason in TERMINAL || reason.startsWith("HTTP_401") || reason.startsWith("HTTP_403")) return refused(st, reason)
                if (isPending) { pending = null; schedule(backoff()) { rollover() }; return }   // keep the old one; try again later
                dropped(reason)
            }
            else -> onState(st)
        }
    }

    private fun ready(g: Gen) {
        val flush: List<ShortArray>
        val old: Gen?
        synchronized(lock) {
            g.ready = true
            backoffIdx = 0
            old = if (g === pending) current else null
            if (g === pending) { current = g; pending = null }
            flush = buffer.toList(); buffer.clear(); buffered = 0
        }
        flush.forEach { g.session?.append(it) }
        if (reconnecting) { reconnecting = false; onState(ROLL + "reconnected") }
        onState(ROLL + "session")
        old?.let { retire(it) }
    }

    /** Finish the old session (its tail is committed and transcribed) and close it after at most [SETTLE_MS]. */
    private fun retire(g: Gen) {
        g.dead = true
        val s = g.session ?: return
        runCatching { s.finish() }
        schedule(SETTLE_MS) { runCatching { s.cancel() } }
    }

    private fun rollover() {
        if (done.get() || reconnecting) return
        onState(ROLL + "rollover")
        if (overlap) {
            if (pending != null) return
            val g = newGen() ?: return
            pending = g
            g.session?.start()
        } else {
            val old = current
            val g = newGen() ?: return
            synchronized(lock) { current = g }
            old?.let { retire(it) }
            g.session?.start()
        }
        schedule(periodMs) { rollover() }
    }

    /** The current session died unexpectedly: reconnect the same engine with backoff, buffering audio meanwhile. */
    private fun dropped(reason: String) {
        onState(ROLL + "reconnect:" + reason)
        if (!reconnecting) { reconnecting = true; onState(ROLL + "reconnecting") }
        schedule(backoff()) {
            if (done.get()) return@schedule
            val g = newGen()
            if (g == null) { refused("socket_error:NO_APIPLAN_KEY", "NO_APIPLAN_KEY"); return@schedule }
            synchronized(lock) { current = g }
            g.session?.start()
        }
    }

    private fun refused(st: String, reason: String) {
        if (!done.compareAndSet(false, true)) return
        synchronized(lock) { cancels.forEach { c -> runCatching { c() } }; cancels.clear() }
        onState(ROLL + "refused:" + reason)
        onState(st)
        listOfNotNull(current, pending).forEach { g -> g.session?.let { runCatching { it.cancel() } } }
        onEnd()
    }

    private fun backoff(): Long = BACKOFF[minOf(backoffIdx++, BACKOFF.size - 1)]

    private fun keepalive() {
        schedule(KEEPALIVE_MS) {
            val g = synchronized(lock) { val idle = !appendedSinceTick; appendedSinceTick = false; current?.takeIf { idle && it.ready && !it.dead } }
            g?.session?.append(ShortArray(SILENCE))
            keepalive()
        }
    }

    private fun bufferLocked(s: ShortArray) {
        buffer.addLast(s.copyOf()); buffered += s.size
        while (buffered > MAX_BUFFER) { val x = buffer.removeFirst(); buffered -= x.size; droppedSamples += x.size }
    }

    private fun schedule(ms: Long, task: () -> Unit) {
        if (done.get()) return
        val c = timer.after(ms) { if (!done.get()) task() }
        synchronized(lock) { cancels += c; while (cancels.size > 64) cancels.removeAt(0) }
    }

    override fun toString() = "RolloverSide([redacted])"

    companion object {
        const val ROLL = "live:roll:"
        val BACKOFF = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000)
        const val SETTLE_MS = 3_000L
        const val KEEPALIVE_MS = 20_000L
        const val SILENCE = 320                         // 20 ms of 16 kHz
        const val MAX_BUFFER = 30 * 16_000              // 30 s of 16 kHz audio
        // b2 (lead, APIPlan source): 502 "the realtime upstream did not open" caps only that member for 2 min, so it
        // retries on the ladder (lands on another member); 429 is a quota answer: terminal, never hammered.
        val TERMINAL = setOf("HTTP_401", "HTTP_403", "HTTP_429", "NO_APIPLAN_KEY", "ROUTE_REFUSED", "BAD_OFFER")

        /** Documented limits (80% of them): APIPlan transcribe-live.ts:28-29 "60-minute calls … the vendor's own session
         * limit is 60 min" (MAX_SECONDS = 61 * 60; docs/TRANSCRIBE-LIVE.md:69). Live 1.1: no call maximum is documented
         * (PHONE-LIVE-1.1-PROTOCOL.md, codex-live-server.ts), so 25 min. */
        const val PERIOD_VENDOR_MS = 48 * 60_000L       // 80% of the 60-min vendor realtime session limit
        const val PERIOD_UNKNOWN_MS = 25 * 60_000L

        fun periodFor(engine: String, live: Boolean): Long = if (live && engine == "live11") PERIOD_UNKNOWN_MS else PERIOD_VENDOR_MS
        /** Live 1.1 holds one call per account (srv2 ledger: two concurrent POSTs got 502): break-before-make there. */
        fun overlapFor(engine: String, live: Boolean): Boolean = !(live && engine == "live11")
    }
}
