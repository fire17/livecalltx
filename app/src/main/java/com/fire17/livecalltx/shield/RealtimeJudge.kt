package com.fire17.livecalltx.shield

import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONObject
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * β Shield L1: ONE text-only gpt-realtime-2.1 session per call that watches BOTH sides as a silent judge.
 *
 *  - every final turn becomes a labelled user item; after it, a forced `report` response (score/level/signals)
 *    is requested — at most one response in flight, extra turns coalesce into the next one ("dirty");
 *  - a forced `summarize` response runs [Config.summaryFirstMs] after the first turn, then every
 *    [Config.summaryEveryMs] while new turns arrived (report always wins the slot);
 *  - sliding window: beyond [Config.windowTurns] the oldest turns are deleted and the latest summary is kept
 *    at the root of the conversation; function-call items are deleted as soon as they were parsed;
 *  - drop → reconnect (1/2/4/8/15 s) and replay summary + window; 401/403 → stop. Never another model.
 *  - b10 (owner's real call on b8: the judge went silent for the last ~9 turns): a rejected response.create
 *    ("conversation_already_has_active_response") is retried at most [ACTIVE_RETRY_MS].size times with backoff; a
 *    watchdog reconnects when a request is outstanding > [WATCHDOG_INFLIGHT_MS] or 2 committed turns (sent after it,
 *    and >= [WATCHDOG_MIN_AGE_MS] in) got no answer. The old socket is closed BEFORE the next dial (never two sessions
 *    on the key); at most [WATCHDOG_MAX_RESETS] watchdog reconnects per call, then the judge gives up (L0 meter only).
 *
 * Diag states are fixed labels only ([STATE] + JUDGE_*); call text never leaves this class except to the
 * pinned proxy and the listener.
 */
class RealtimeJudge(
    private val url: String,
    private val key: String,
    private val config: JudgeProtocol.Config,
    private val listener: Listener,
    private val dialer: RealtimeTranscriber.Dialer,
    private val timer: LiveCall.Timer = LiveCall.Timer.DEFAULT,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Listener {
        fun onVerdict(v: JudgeProtocol.Verdict)
        fun onSummary(s: JudgeProtocol.Summary)
        /** Fixed label: JUDGE_CONNECTING / JUDGE_READY / JUDGE_RECONNECTING / JUDGE_REFUSED / JUDGE_ERROR / JUDGE_ENDED. */
        fun onState(label: String) {}
    }

    private class Turn(val id: String, val speaker: JudgeProtocol.Speaker, val text: String)

    private val lock = Any()
    private val closed = AtomicBoolean(false)
    @Volatile private var conn: RealtimeTranscriber.Conn? = null
    private var ready = false
    private var seq = 0
    private val window = ArrayDeque<Turn>()          // turns currently in the remote conversation
    private val pending = ArrayDeque<Turn>()         // turns waiting for a (re)connected session
    private var summary: String? = null
    private var summaryItemId: String? = null
    private var inFlight: String? = null             // tool name of the active response, or null
    private var reportDirty = false
    private var summaryDirty = false
    private var turnsSinceSummary = 0
    private var firstTurnAt = 0L
    private var lastSummaryAt = 0L
    private var lastSentAt = 0L
    private var attempt = 0
    private var cancelSummary: (() -> Unit)? = null
    private var cancelKeepalive: (() -> Unit)? = null

    /** Requests/outcomes, counts only (diag). */
    @Volatile var reports = 0; private set
    @Volatile var summaries = 0; private set
    @Volatile var reconnects = 0; private set
    /** b6 (owner AC7B466E): still-spoken text sent / an older version of the same utterance replaced. Counts only. */
    @Volatile var partialsSent = 0; private set
    @Volatile var replacements = 0; private set

    /** b6: ONE live (still-spoken) item per speaker in the remote conversation, replaced as the utterance grows. */
    private val live = HashMap<JudgeProtocol.Speaker, Turn>()
    /** b6: the newest still-spoken text per speaker waiting for the in-flight response (or the session) to finish. */
    private val liveQueued = LinkedHashMap<JudgeProtocol.Speaker, String>()

    // ---- b10: stall recovery + diag (numbers and fixed ASCII labels only) ----
    @Volatile var errors = 0; private set
    /** The last error event's code, as a fixed ASCII label ("none" until one arrives; "gave_up" after the cap). */
    @Volatile var lastError = "none"; private set
    @Volatile var watchdogResets = 0; private set
    @Volatile var inflightMsMax = 0L; private set
    /** Sessions open right now (tests: never more than one). */
    @Volatile var openSessions = 0; private set
    /** b10: sessions dialing OR open right now, and the most ever seen at once (must stay 1: retry() and the watchdog
     *  both start the next session only after the previous one fully ended). */
    private val liveSessions = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var maxLiveSessions = 0; private set
    @Volatile var gaveUp = false; private set
    private var committedTurns = 0          // committed turns this call
    private var inFlightSince = 0L          // when the outstanding request was sent
    private var turnsAtSend = 0             // committedTurns when it was sent
    private var activeRejects = 0           // consecutive "already has an active response" rejections
    private var retryPending = false        // an active-response retry is scheduled: no other request meanwhile
    private var watchdogKill = false        // the session now ending was closed by the watchdog
    private var session = 0                 // ++ per ready session; stale timers of an old session do nothing
    private var cancelTick: (() -> Unit)? = null
    /** b10 (lead review): client event_id of our outstanding response.create; only an error that belongs to it
     *  releases the request (a failed conversation.item.delete — e.g. item not found — must not). */
    private var inFlightEventId: String? = null
    private var respSeq = 0

    fun start() { listener.onState("JUDGE_CONNECTING"); spawn() }

    /** Call metadata (never the number itself): sent first, kept at the root across window slides and reconnects. */
    fun setContext(direction: String, knownContact: Boolean?, numberKind: String) {
        synchronized(lock) {
            context = Triple(direction, knownContact, numberKind)
            if (ready) placeContext()
        }
    }

    private var context: Triple<String, Boolean?, String>? = null
    private var contextItemId: String? = null

    private fun placeContext() {
        val (d, k, n) = context ?: return
        contextItemId?.let { send(JudgeProtocol.deleteItem(it)) }
        val id = "sh_c${++seq}"
        send(JudgeProtocol.contextItem(config, id, d, k, n).also { it.put("previous_item_id", "root") })
        contextItemId = id
    }

    /**
     * b6 (owner AC7B466E: the smart check must judge while people talk, not after): an utterance STILL BEING SPOKEN.
     * It lives as ONE item per speaker that is replaced (delete + create) as it grows, and asks for a report. While a
     * response is in flight only the newest text per speaker is kept and goes in once that response is done, so a
     * speaker never has more than one partial in flight. The utterance's committed turn ([onTurn]) supersedes it.
     */
    fun onPartial(speaker: JudgeProtocol.Speaker, text: String) {
        val t = text.trim()
        if (t.isEmpty() || closed.get()) return
        synchronized(lock) {
            watchdog()
            if (!ready || inFlight != null || retryPending) { liveQueued[speaker] = t; return }
            if (placeLive(speaker, t)) { reportDirty = true; pump() }
        }
    }

    /** A FINAL (committed) turn of the call; it replaces the speaker's live item, if any. */
    fun onTurn(speaker: JudgeProtocol.Speaker, text: String) {
        val t = text.trim()
        if (t.isEmpty() || closed.get()) return
        synchronized(lock) {
            committedTurns++
            watchdog()
            liveQueued.remove(speaker)
            live.remove(speaker)?.let { send(JudgeProtocol.deleteItem(it.id)) }
            val turn = Turn("sh_t${++seq}", speaker, t)
            if (firstTurnAt == 0L) { firstTurnAt = clock(); scheduleSummary(config.summaryFirstMs) }
            turnsSinceSummary++
            if (!ready) { pending.addLast(turn); trim(pending); return }
            pushTurn(turn)
            reportDirty = true
            pump()
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(lock) { cancelSummary?.invoke(); cancelKeepalive?.invoke(); cancelTick?.invoke(); ready = false }
        conn?.let { runCatching { it.shutdown() } }
        conn = null
        listener.onState("JUDGE_ENDED")
    }

    // ---- connection ----

    private fun spawn() {
        Thread({ runSession() }, "shield-judge").apply { isDaemon = true }.start()
    }

    private fun runSession() {
        if (closed.get()) return
        val n = liveSessions.incrementAndGet()
        synchronized(lock) { maxLiveSessions = maxOf(maxLiveSessions, n) }
        try { runSessionOnce() } finally { liveSessions.decrementAndGet() }
    }

    private fun runSessionOnce() {
        when (val d = runCatching { dialer.dial(url, key) }.getOrElse { RealtimeTranscriber.Dial.Failed }) {
            is RealtimeTranscriber.Dial.Refused -> {
                if (d.status == 401 || d.status == 403) { listener.onState("JUDGE_REFUSED"); close(); return }
                retry(); return
            }
            RealtimeTranscriber.Dial.Failed -> { retry(); return }
            is RealtimeTranscriber.Dial.Ok -> {
                conn = d.conn
                openSessions++
                if (closed.get()) { runCatching { d.conn.shutdown() }; openSessions--; return }
                send(JudgeProtocol.sessionUpdate(config))
                while (!closed.get()) {
                    val msg = runCatching { d.conn.read() }.getOrNull() ?: break
                    runCatching { onMessage(msg) }
                }
                runCatching { d.conn.shutdown() }   // b10: fully closed before any next dial
                val byWatchdog = synchronized(lock) {
                    noteInflight()
                    ready = false; inFlight = null; retryPending = false; activeRejects = 0
                    cancelTick?.invoke(); cancelTick = null
                    requeueWindow()
                    watchdogKill.also { watchdogKill = false }
                }
                conn = null
                openSessions--
                if (closed.get() || gaveUp) return
                if (byWatchdog) { reconnects++; listener.onState("JUDGE_RECONNECTING"); timer.after(WATCHDOG_RECONNECT_MS) { spawn() } }
                else retry()
            }
        }
    }

    private fun retry() {
        if (closed.get()) return
        val ms = BACKOFF_MS[minOf(attempt, BACKOFF_MS.size - 1)]
        attempt++; reconnects++
        listener.onState("JUDGE_RECONNECTING")
        timer.after(ms) { spawn() }
    }

    /** After a drop the remote conversation is gone: replay what was in the window (oldest first). */
    private fun requeueWindow() {
        val replay = ArrayList(window); window.clear(); summaryItemId = null; contextItemId = null
        for ((sp, t) in live) liveQueued.putIfAbsent(sp, t.text)
        live.clear()
        for (t in replay.asReversed()) pending.addFirst(t)
        trim(pending)
        if (pending.isNotEmpty()) reportDirty = true
    }

    private fun onMessage(raw: String) {
        val j = JSONObject(raw)
        when (j.optString("type")) {
            "session.updated" -> synchronized(lock) {
                if (ready) return
                ready = true; attempt = 0; session++
                listener.onState("JUDGE_READY")
                tick(session)
                summary?.let { s -> placeSummary(s) }
                placeContext()                      // root order: context first, then summary
                if (pending.isNotEmpty()) reportDirty = true   // turns heard before ready still need a verdict
                while (pending.isNotEmpty()) pushTurn(pending.removeFirst())
                if (flushLive()) reportDirty = true
                keepalive()
                pump()
            }
            "response.function_call_arguments.done" -> {
                val name = j.optString("name"); val args = j.optString("arguments")
                if (name == config.reportName) JudgeProtocol.parseVerdict(args, config.bands)?.let { reports++; listener.onVerdict(it) }
                else if (name == config.summaryName) JudgeProtocol.parseSummary(args)?.let { s ->
                    summaries++
                    synchronized(lock) {
                        summary = s.summary; lastSummaryAt = clock()
                        // old turns were already dropped: the window's root summary is replaced by the newer one
                        if (summaryItemId != null) placeSummary(s.summary)
                    }
                    listener.onSummary(s)
                }
            }
            "response.done" -> synchronized(lock) {
                // the forced function_call items are spent: delete them so they never pile up in the context
                val out = j.optJSONObject("response")?.optJSONArray("output")
                if (out != null) for (i in 0 until out.length()) {
                    out.optJSONObject(i)?.optString("id")?.takeIf { it.isNotEmpty() }?.let { send(JudgeProtocol.deleteItem(it)) }
                }
                noteInflight()
                inFlight = null; activeRejects = 0
                if (flushLive()) reportDirty = true
                pump()
            }
            "error" -> {
                val err = j.optJSONObject("error")
                val code = err?.optString("code").orEmpty()
                val eventId = err?.optString("event_id").orEmpty()
                val param = err?.optString("param").orEmpty()
                synchronized(lock) {
                    errors++; lastError = label(code)
                    // b10: is this error about OUR outstanding response.create? Matched by our client event_id; without
                    // one, only a response-scoped error counts. Anything else (a failed item delete) is counted only.
                    val ours = inFlight != null && (
                        if (eventId.isNotEmpty()) eventId == inFlightEventId
                        else code == "conversation_already_has_active_response" || param.startsWith("response"))
                    if (code == "conversation_already_has_active_response") {
                        // b10: the server refused OUR request (its previous one had not closed yet), so no response.done
                        // will come for it. Retry it with backoff, one at a time; after the cap the watchdog takes over.
                        if (!ours) return
                        val tool = inFlight!!
                        activeRejects++
                        if (activeRejects > ACTIVE_RETRY_MS.size) return   // stays outstanding: the watchdog reconnects
                        noteInflight(); inFlight = null; retryPending = true
                        if (tool == config.reportName) reportDirty = true else summaryDirty = true
                        val s = session
                        timer.after(ACTIVE_RETRY_MS[activeRejects - 1]) {
                            synchronized(lock) { if (s == session && retryPending) { retryPending = false; if (flushLive()) reportDirty = true; pump() } }
                        }
                        return
                    }
                    if (ours) { noteInflight(); inFlight = null; if (flushLive()) reportDirty = true; pump() }
                }
                listener.onState("JUDGE_ERROR")
            }
        }
    }

    // ---- conversation management (call with lock held) ----

    private fun pushTurn(t: Turn) {
        send(JudgeProtocol.turnItem(config, t.id, t.speaker, t.text))
        window.addLast(t)
        while (window.size > config.windowTurns) {
            send(JudgeProtocol.deleteItem(window.removeFirst().id))
            if (summaryItemId == null) summary?.let { placeSummary(it) }
        }
    }

    /** Replace [speaker]'s live item with [text]; false when it already says exactly that. */
    private fun placeLive(speaker: JudgeProtocol.Speaker, text: String): Boolean {
        val old = live[speaker]
        if (old?.text == text) return false
        old?.let { send(JudgeProtocol.deleteItem(it.id)); replacements++ }
        val t = Turn("sh_p${++seq}", speaker, text)
        send(JudgeProtocol.turnItem(config, t.id, speaker, text))
        live[speaker] = t
        partialsSent++
        return true
    }

    private fun flushLive(): Boolean {
        var placed = false
        for ((sp, text) in liveQueued) if (placeLive(sp, text)) placed = true
        liveQueued.clear()
        return placed
    }

    private fun placeSummary(s: String) {
        summaryItemId?.let { send(JudgeProtocol.deleteItem(it)) }
        val id = "sh_s${++seq}"
        send(JudgeProtocol.summaryItem(id, s).also { it.put("previous_item_id", "root") })
        summaryItemId = id
    }

    /** One response at a time; report beats summary. */
    private fun pump() {
        if (!ready || inFlight != null || retryPending || closed.get()) return
        val tool = when {
            reportDirty -> { reportDirty = false; config.reportName }
            summaryDirty -> { summaryDirty = false; turnsSinceSummary = 0; config.summaryName }
            else -> return
        }
        inFlight = tool
        inFlightSince = clock(); turnsAtSend = committedTurns
        val ev = "resp_${++respSeq}"
        inFlightEventId = ev
        send(JudgeProtocol.responseCreate(config, tool).put("event_id", ev))
    }

    // ---- b10: watchdog (call with lock held) ----

    private fun noteInflight() { if (inFlight != null) inflightMsMax = maxOf(inflightMsMax, clock() - inFlightSince) }

    /**
     * A request outstanding for > [WATCHDOG_INFLIGHT_MS], or one that 2 committed turns (sent AFTER it, once it is at
     * least [WATCHDOG_MIN_AGE_MS] old) went past without an answer, means the session is stuck (a lost response.done or
     * a silent half-open socket). Close the socket; the reader then replays the window on a fresh session.
     */
    private fun watchdog() {
        if (!ready || inFlight == null || closed.get() || gaveUp) return
        val age = clock() - inFlightSince
        val stuck = age > WATCHDOG_INFLIGHT_MS || (committedTurns - turnsAtSend >= WATCHDOG_TURNS && age >= WATCHDOG_MIN_AGE_MS)
        if (!stuck) return
        noteInflight()
        if (watchdogResets >= WATCHDOG_MAX_RESETS) {
            gaveUp = true; lastError = GAVE_UP
            listener.onState("JUDGE_GAVE_UP")
            cancelSummary?.invoke(); cancelKeepalive?.invoke(); cancelTick?.invoke()
            ready = false
            conn?.let { runCatching { it.shutdown() } }
            return
        }
        watchdogResets++
        watchdogKill = true
        ready = false
        conn?.let { runCatching { it.shutdown() } }     // the old socket closes BEFORE the next dial
    }

    /** Checks the watchdog every [WATCHDOG_TICK_MS] while this session is open, even when nobody speaks. */
    private fun tick(s: Int) {
        cancelTick?.invoke()
        cancelTick = timer.after(WATCHDOG_TICK_MS) {
            synchronized(lock) { if (s == session && ready && !closed.get()) { watchdog(); if (s == session && ready) tick(s) } }
        }
    }

    private fun label(code: String): String =
        code.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }.take(48).ifEmpty { "unknown" }

    private fun scheduleSummary(ms: Long) {
        cancelSummary?.invoke()
        cancelSummary = timer.after(ms) {
            synchronized(lock) {
                if (closed.get()) return@synchronized
                if (turnsSinceSummary > 0) { summaryDirty = true; pump() }
                scheduleSummary(config.summaryEveryMs)
            }
        }
    }

    /** The proxy idles a socket out after 600 s without traffic; a re-sent session.update is a no-op. */
    private fun keepalive() {
        cancelKeepalive?.invoke()
        cancelKeepalive = timer.after(KEEPALIVE_MS) {
            synchronized(lock) {
                if (closed.get() || !ready) return@synchronized
                if (clock() - lastSentAt >= KEEPALIVE_MS) send(JudgeProtocol.sessionUpdate(config))
                keepalive()
            }
        }
    }

    private fun send(o: JSONObject) {
        val c = conn ?: return
        lastSentAt = clock()
        runCatching { c.sendText(o.toString()) }
    }

    private fun trim(q: ArrayDeque<Turn>) { while (q.size > config.windowTurns) q.removeFirst() }

    override fun toString() = "RealtimeJudge([redacted])"

    companion object {
        val BACKOFF_MS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000)
        /** b10: backoff of the active-response retries; their count is the cap. */
        val ACTIVE_RETRY_MS = longArrayOf(500, 1_000, 2_000)
        const val WATCHDOG_INFLIGHT_MS = 10_000L
        const val WATCHDOG_TURNS = 2
        /** b10: the 2-turn rule only applies to a request at least this old (a normal answer takes 1-2 s). */
        const val WATCHDOG_MIN_AGE_MS = 3_000L
        const val WATCHDOG_TICK_MS = 2_500L
        const val WATCHDOG_RECONNECT_MS = 2_000L
        const val WATCHDOG_MAX_RESETS = 3
        const val GAVE_UP = "gave_up"
        const val KEEPALIVE_MS = 240_000L
    }
}
