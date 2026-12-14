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
 *  - b12: one unambiguous requested create may bind a server response.created ID. Only arguments/done matching that
 *    ACTIVE server ID may change state or release/flush; unknown/retired events never do. An already-active rejection
 *    abandons the ambiguous session (supersedes b10's 500/1000/2000ms same-session retries). Rejection, watchdog,
 *    socket/dial failures and later write-failure recovery share ONE scheduler and at most 3 recoveries per call.
 *  - b11: all item mutations are deferred while a request is outstanding. Reconnect discards queued item IDs and
 *    replays bounded conversation state. Queue overflow is another bounded recovery cause.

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
        /** Availability evidence only; does not change request dispatch or completion handling. */
        fun onRuntimeState(label: String, epoch: Int) { onState(label) }
        fun onObservedVerdict(v: JudgeProtocol.Verdict, epoch: Int, eligible: Boolean) { onVerdict(v) }
        fun onAvailabilityState(label: String, stamp: JudgeStamp) { onRuntimeState(label, stamp.session) }
        fun onVerdictEvidence(v: JudgeProtocol.Verdict, stamp: JudgeStamp, eligible: Boolean) {
            onObservedVerdict(v, stamp.session, eligible)
        }
        fun onSummaryEvidence(s: JudgeProtocol.Summary, stamp: JudgeStamp, eligible: Boolean) { onSummary(s) }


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
    @Volatile private var inFlight: String? = null             // tool name of the active response, or null
    private var reportDirty = false
    private var summaryDirty = false
    private var turnsSinceSummary = 0
    private var firstTurnAt = 0L
    private var lastSummaryAt = 0L
    private var lastSentAt = 0L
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
    private var session = 0                 // ++ per ready session; stale timers of an old session do nothing
    private var cancelTick: (() -> Unit)? = null
    /** b10 (lead review): client event_id of our outstanding response.create; only an error that belongs to it
     *  releases the request (a failed conversation.item.delete — e.g. item not found — must not). */
    private var inFlightEventId: String? = null
    private var respSeq = 0
    @Volatile private var activeResponseId: String? = null // null while REQUESTED; server ID is never guessed from client event_id
    private var argumentsDelivered = false
    private val retiredResponseIds = HashSet<String>()
    @Volatile var maxTrackedResponseIds = 0; private set
    /** Known ignored IDs are tombstones too: they may never later become a fresh acknowledgement. */
    private fun responseIdFits(id: String): Boolean {
        if (id.length <= MAX_RESPONSE_ID_CHARS) return true
        lastError = "invalid_response_id"
        beginRecovery("invalid_response_id") // do not truncate/hash an opaque ID into a manufactured match
        return false
    }
    private fun rememberRetired(id: String): Boolean {
        if (!responseIdFits(id)) return false
        if (id in retiredResponseIds) return true
        if (retiredResponseIds.size >= MAX_TRACKED_RESPONSE_IDS) {
            lastError = "correlation_history_full"
            beginRecovery("correlation_history_full") // bounded quarantine, never evict an ID and later trust it
            return false
        }
        retiredResponseIds += id
        maxTrackedResponseIds = maxOf(maxTrackedResponseIds, retiredResponseIds.size)
        return true
    }
    @Volatile var ignoredResponseEvents = 0; private set
    /** Transport writes that returned successfully, NOT server acceptance or successful AI assessments. */
    @Volatile var responseCreatesWritten = 0; private set
    @Volatile var recoveryAttempts = 0; private set
    private var recoveryPending = false
    private var cancelRecovery: (() -> Unit)? = null
    private val workerRunning = AtomicBoolean(false)
    val requestPhase: String get() = if (inFlight == null) "idle" else if (activeResponseId == null) "requested" else "active"
    @Volatile var stallRequestPhase = "none"; private set
    @Volatile var stallAckSeen = false; private set
    @Volatile private var healthGeneration = 0L
    private val observer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "shield-observer").also { it.isDaemon = true }
    }
    private fun observe(f: () -> Unit) { runCatching { observer.execute(f) } }
    private fun stamp(): JudgeStamp {
        val e = session; val h = healthGeneration
        return JudgeStamp(e, h) { healthGeneration == h && session == e && ready && !closed.get() && !gaveUp }
    }
    /** Generation invalidation precedes reconnect/error notification. External callbacks never run under lock. */
    private fun state(label: String) = synchronized(lock) {
        healthGeneration++
        val token = stamp()
        observe { listener.onAvailabilityState(label, token) }
    }


    // ---- b11: deferred conversation mutations + stall diag (numbers and fixed ASCII labels only) ----
    /** conversation.item.create / .delete events held while a response is outstanding, in order. */
    private val ops = ArrayDeque<JSONObject>()
    private var overflow = false
    /** item.create/.delete actually SENT while the current response was outstanding (0 by design since b11). */
    private var mutationsSinceSend = 0
    @Volatile private var lastEventLabel = "none"
    @Volatile private var lastEventAt = 0L
    /** Queued ops sent later / dropped because a later delete cancelled their create (counts, tests + diag). */
    @Volatile var deferredOps = 0; private set
    @Volatile var coalescedOps = 0; private set
    /** At the last watchdog trip: the last server event's label, ms since any server event, mutations sent meanwhile. */
    @Volatile var stallLastEvent = "none"; private set
    @Volatile var stallSilenceMs = -1L; private set
    @Volatile var stallMutations = -1; private set
    /** The label of the last server event of this session (tests). */
    val lastServerEvent: String get() = lastEventLabel

    fun start() { state("JUDGE_CONNECTING"); spawn() }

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
        contextItemId?.let { mutate(JudgeProtocol.deleteItem(it)) }
        val id = "sh_c${++seq}"
        mutate(JudgeProtocol.contextItem(config, id, d, k, n).also { it.put("previous_item_id", "root") })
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
            if (!ready || inFlight != null) { liveQueued[speaker] = t; return }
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
            live.remove(speaker)?.let { mutate(JudgeProtocol.deleteItem(it.id)) }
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
        synchronized(lock) { cancelSummary?.invoke(); cancelKeepalive?.invoke(); cancelTick?.invoke(); cancelRecovery?.invoke(); ready = false; ops.clear() }
        conn?.let { runCatching { it.shutdown() } }
        conn = null
        state("JUDGE_ENDED")
        observer.shutdown()
    }

    // ---- connection ----

    private fun spawn() {
        if (closed.get() || gaveUp || !workerRunning.compareAndSet(false, true)) return
        Thread({ runSession() }, "shield-judge").apply { isDaemon = true }.start()
    }

    private fun runSession() {
        val n = liveSessions.incrementAndGet()
        synchronized(lock) { maxLiveSessions = maxOf(maxLiveSessions, n) }
        var socket: RealtimeTranscriber.Conn? = null
        try {
            if (closed.get() || gaveUp) return
            when (val d = runCatching { dialer.dial(url, key) }.getOrElse { RealtimeTranscriber.Dial.Failed }) {
                is RealtimeTranscriber.Dial.Refused -> synchronized(lock) {
                    if (d.status == 401 || d.status == 403) { state("JUDGE_REFUSED"); close() }
                    else beginRecovery("dial_refused")
                }
                RealtimeTranscriber.Dial.Failed -> synchronized(lock) { beginRecovery("dial_failed") }
                is RealtimeTranscriber.Dial.Ok -> {
                    socket = d.conn
                    val epoch = synchronized(lock) {
                        conn = d.conn; openSessions++; session++; session
                    }
                    if (closed.get() || gaveUp) return
                    if (!send(JudgeProtocol.sessionUpdate(config))) return
                    while (!closed.get() && !gaveUp) {
                        val raw = runCatching { d.conn.read() }.getOrNull() ?: break
                        runCatching { onMessageForSession(raw, epoch) }
                    }
                }
            }
        } finally {
            // ALWAYS close the old transport before permitting the one scheduler to dial another.
            socket?.let { runCatching { it.shutdown() } }
            synchronized(lock) {
                noteInflight()
                ready = false; inFlight = null; inFlightEventId = null; activeResponseId = null
                argumentsDelivered = false; retiredResponseIds.clear()
                ops.clear(); overflow = false
                cancelTick?.invoke(); cancelTick = null
                cancelKeepalive?.invoke(); cancelKeepalive = null
                requeueWindow()
                if (socket != null) openSessions--
                conn = null
                liveSessions.decrementAndGet(); workerRunning.set(false)
                if (!closed.get() && !gaveUp) {
                    if (!recoveryPending) beginRecovery("socket_closed")
                    scheduleRecovery()
                }
            }
        }
    }

    /** Call with lock held. One per-call recovery budget for EVERY cause; never a second retry path. */
    private fun beginRecovery(reason: String, watchdog: Boolean = false) {
        if (closed.get() || gaveUp || recoveryPending) return
        noteInflight()
        ready = false; inFlight = null; inFlightEventId = null; activeResponseId = null
        if (recoveryAttempts >= MAX_RECOVERIES) {
            gaveUp = true; lastError = GAVE_UP
            state("JUDGE_GAVE_UP")
            cancelSummary?.invoke(); cancelKeepalive?.invoke(); cancelTick?.invoke(); cancelRecovery?.invoke()
            conn?.let { runCatching { it.shutdown() } }
            return
        }
        recoveryAttempts++; reconnects++
        if (watchdog) watchdogResets++
        recoveryPending = true
        state("JUDGE_RECONNECTING")
        conn?.let { runCatching { it.shutdown() } }
        // Reader/dial worker's finally owns scheduling after closing; no recursive sends/reentrant dials here.
    }

    private fun scheduleRecovery() {
        if (closed.get() || gaveUp || !recoveryPending || cancelRecovery != null) return
        cancelRecovery = timer.after(RECOVERY_BACKOFF_MS) {
            synchronized(lock) {
                cancelRecovery = null
                if (!closed.get() && !gaveUp && recoveryPending && !workerRunning.get()) {
                    recoveryPending = false; spawn()
                }
            }
        }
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

    /** Retained for bounded raw-frame tests; real reads always supply their captured connection epoch. */
    private fun onMessage(raw: String) = onMessageForSession(raw, session)

    private fun onMessageForSession(raw: String, epoch: Int) {
        val j = JSONObject(raw)
        synchronized(lock) {
            if (epoch != session || closed.get() || gaveUp || recoveryPending) { ignoredResponseEvents++; return }
            lastEventLabel = JudgeProtocol.label(j.optString("type")); lastEventAt = clock()
            when (j.optString("type")) {
                "session.updated" -> {
                    if (ready) return
                    ready = true
                    state("JUDGE_READY"); tick(epoch)
                    summary?.let { placeSummary(it) }; placeContext()
                    if (pending.isNotEmpty()) reportDirty = true
                    while (ready && pending.isNotEmpty()) pushTurn(pending.removeFirst())
                    if (ready && flushLive()) reportDirty = true
                    keepalive(); pump()
                }
                "response.created" -> {
                    val id = j.optJSONObject("response")?.optString("id").orEmpty()
                    if (id.isBlank()) { ignoredResponseEvents++; return }
                    if (!responseIdFits(id)) { ignoredResponseEvents++; return }
                    if (!ready || inFlight == null || id in retiredResponseIds) {
                        rememberRetired(id); ignoredResponseEvents++; return
                    }
                    if (activeResponseId == id) return // duplicate acknowledgement does not rebind/reset anything
                    if (activeResponseId != null) { rememberRetired(id); ignoredResponseEvents++; return }
                    activeResponseId = id // exactly one non-abandoned REQUESTED create on this connection
                }
                "response.function_call_arguments.done" -> {
                    val id = j.optString("response_id")
                    val name = j.optString("name")
                    if (!ready || inFlight == null || activeResponseId == null || id != activeResponseId ||
                        id in retiredResponseIds || name != inFlight || argumentsDelivered) { ignoredResponseEvents++; return }
                    val token = stamp()
                    if (name == config.reportName) {
                        val v = JudgeProtocol.parseVerdict(j.optString("arguments"), config.bands)
                        if (v == null) { errors++; lastError = "invalid_report"; state("JUDGE_ERROR"); return }
                        argumentsDelivered = true; reports++
                        observe { listener.onVerdictEvidence(v, token, true) }
                    } else if (name == config.summaryName) {
                        val s = JudgeProtocol.parseSummary(j.optString("arguments"))
                        if (s == null) { errors++; lastError = "invalid_summary"; state("JUDGE_ERROR"); return }
                        argumentsDelivered = true; summaries++
                        summary = s.summary; lastSummaryAt = clock()
                        if (summaryItemId != null) placeSummary(s.summary)
                        observe { listener.onSummaryEvidence(s, token, true) }
                    }
                }
                "response.done" -> {
                    val response = j.optJSONObject("response")
                    val id = response?.optString("id").orEmpty()
                    if (id.isBlank() || inFlight == null || activeResponseId == null || id != activeResponseId || id in retiredResponseIds) {
                        // A terminal ID observed before its created event is retired, NOT guessed to be ours.
                        if (id.isNotBlank() && id != activeResponseId) rememberRetired(id)
                        ignoredResponseEvents++; return
                    }
                    val success = response?.optString("status") == "completed" && argumentsDelivered
                    if (!rememberRetired(id)) return
                    noteInflight()
                    inFlight = null; inFlightEventId = null; activeResponseId = null; argumentsDelivered = false
                    if (!success) {
                        val status = response?.optString("status")
                        lastError = when (status) {
                            "failed" -> "response_failed"; "cancelled" -> "response_cancelled"
                            "incomplete" -> "response_incomplete"; else -> "response_no_valid_report"
                        }
                        state("JUDGE_ERROR") // terminal completion is not a fabricated successful AI verdict
                    }
                    flushOps()
                    val out = response?.optJSONArray("output")
                    if (out != null) for (i in 0 until out.length()) {
                        out.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() }?.let { mutate(JudgeProtocol.deleteItem(it)) }
                    }
                    if (flushLive()) reportDirty = true
                    pump()
                }
                "error" -> {
                    val err = j.optJSONObject("error")
                    val code = err?.optString("code").orEmpty()
                    val eventId = err?.optString("event_id").orEmpty()
                    val param = err?.optString("param").orEmpty()
                    lastError = label(code); errors++
                    val ours = inFlight != null && (if (eventId.isNotEmpty()) eventId == inFlightEventId
                        else code == "conversation_already_has_active_response" || param.startsWith("response"))
                    if (ours) {
                        // Explicit policy decision: b10's same-session 500/1000/2000ms retries are superseded.
                        // After rejection, a late unknown created cannot safely be associated with a retry.
                        beginRecovery("response_rejected")
                    } else state("JUDGE_ERROR") // count/display degradation, but never release/flush another request
                }
            }
        }
    }

    // ---- conversation management (call with lock held) ----

    private fun pushTurn(t: Turn) {
        mutate(JudgeProtocol.turnItem(config, t.id, t.speaker, t.text))
        window.addLast(t)
        while (window.size > config.windowTurns) {
            mutate(JudgeProtocol.deleteItem(window.removeFirst().id))
            if (summaryItemId == null) summary?.let { placeSummary(it) }
        }
    }

    /** Replace [speaker]'s live item with [text]; false when it already says exactly that. */
    private fun placeLive(speaker: JudgeProtocol.Speaker, text: String): Boolean {
        val old = live[speaker]
        if (old?.text == text) return false
        val t = Turn("sh_p${++seq}", speaker, text)
        // Logical latest state is authoritative BEFORE any socket/queued-item operation can fail.
        live[speaker] = t
        if (old != null) {
            if (!mutate(JudgeProtocol.deleteItem(old.id))) return false
            replacements++
        }
        val written = mutate(JudgeProtocol.turnItem(config, t.id, speaker, text))
        if (written) partialsSent++
        return written
    }

    private fun flushLive(): Boolean {
        // A flushOps/spent-output-delete failure may already have started recovery. Never consume pending text then.
        if (!ready || recoveryPending || gaveUp || closed.get() || inFlight != null) return false
        var placed = false
        for ((sp, text) in liveQueued.toList()) {
            if (!ready || recoveryPending || gaveUp || closed.get()) break
            if (placeLive(sp, text)) placed = true
            // A failure retains both canonical latest state and the pending text for clean-session reconstruction.
            if (!ready || recoveryPending || gaveUp || closed.get()) break
            if (liveQueued[sp] == text) liveQueued.remove(sp) // do not clobber a newer replacement
        }
        return placed
    }

    private fun placeSummary(s: String) {
        summaryItemId?.let { mutate(JudgeProtocol.deleteItem(it)) }
        val id = "sh_s${++seq}"
        mutate(JudgeProtocol.summaryItem(id, s).also { it.put("previous_item_id", "root") })
        summaryItemId = id
    }

    /** One response at a time; report beats summary. */
    private fun pump() {
        if (!ready || inFlight != null || recoveryPending || closed.get() || gaveUp) return
        val tool = when {
            reportDirty -> { reportDirty = false; config.reportName }
            summaryDirty -> { summaryDirty = false; turnsSinceSummary = 0; config.summaryName }
            else -> return
        }
        inFlight = tool
        inFlightSince = clock(); turnsAtSend = committedTurns
        val ev = "resp_${++respSeq}"
        inFlightEventId = ev
        activeResponseId = null; argumentsDelivered = false
        mutationsSinceSend = 0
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
        if (!ready || closed.get() || gaveUp) return
        if (inFlight == null && !overflow) return
        val age = clock() - inFlightSince
        val stuck = overflow || (inFlight != null &&
            (age > WATCHDOG_INFLIGHT_MS || (committedTurns - turnsAtSend >= WATCHDOG_TURNS && age >= WATCHDOG_MIN_AGE_MS)))
        if (!stuck) return
        noteInflight()
        // b11 diag: a stuck response (events stopped mid-response) vs a silent socket (nothing at all for long)
        stallLastEvent = lastEventLabel
        stallSilenceMs = if (lastEventAt > 0) (clock() - lastEventAt).coerceAtLeast(0) else -1
        stallMutations = mutationsSinceSend
        stallRequestPhase = requestPhase; stallAckSeen = activeResponseId != null
        beginRecovery(if (overflow) QUEUE_OVERFLOW else "watchdog", watchdog = true)
    }

    /** Checks the watchdog every [WATCHDOG_TICK_MS] while this session is open, even when nobody speaks. */
    private fun tick(s: Int) {
        cancelTick?.invoke()
        cancelTick = timer.after(WATCHDOG_TICK_MS) {
            synchronized(lock) { if (s == session && ready && !closed.get()) { watchdog(); if (s == session && ready) tick(s) } }
        }
    }

    // ---- b11: conversation mutations (call with lock held) ----

    /** Sends an item create/delete now, or queues it while a response is outstanding (or a retry is pending). */
    private fun mutate(o: JSONObject): Boolean {
        if (!ready || recoveryPending || gaveUp) return false
        if (inFlight == null) return send(o)
        if (o.optString("type") == "conversation.item.delete") {
            val id = o.optString("item_id")
            val it = ops.iterator()
            while (it.hasNext()) {
                val q = it.next()
                if (q.optString("type") == "conversation.item.create" && q.optJSONObject("item")?.optString("id") == id) {
                    it.remove(); coalescedOps++; return true
                }
            }
        }
        if (ops.size >= MAX_QUEUED_OPS) {
            if (!overflow) { overflow = true; lastError = QUEUE_OVERFLOW }
            watchdog()
            return false
        }
        ops.addLast(o); deferredOps++
        return true
    }

    private fun flushOps() {
        while (ready && !recoveryPending && ops.isNotEmpty()) {
            if (!send(ops.removeFirst())) return // no more sends after a failed write starts recovery
        }
    }

    private fun label(code: String): String = when (code) {
        "conversation_already_has_active_response", "item_not_found", "server_error", "rate_limit_exceeded",
        "invalid_request_error", "response_failed", "response_cancelled", "response_incomplete" -> code
        else -> "server_error" // never export a sanitized-but-arbitrary provider string
    }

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

    /**
     * b12 B: failed writes are fixed-label failures, never phantom successful sends. This handles THROWN write
     * failures, NOT an indefinitely blocked synchronous write (LiveSocket still has no write deadline).
     */
    private fun send(o: JSONObject): Boolean {
        val c = conn ?: return false
        if (closed.get() || gaveUp || recoveryPending) return false
        return try {
            c.sendText(o.toString())
            lastSentAt = clock()
            val type = o.optString("type")
            if (inFlight != null && type.startsWith("conversation.item.")) mutationsSinceSend++
            if (type == "response.create") responseCreatesWritten++
            true
        } catch (_: Exception) {
            synchronized(lock) {
                if (conn === c && !closed.get() && !gaveUp && !recoveryPending) {
                    lastError = "send_failed"; errors++
                    beginRecovery("send_failed") // same budget/scheduler; shutdown is local, never an error send
                }
            }
            false
        }
    }

    private fun trim(q: ArrayDeque<Turn>) { while (q.size > config.windowTurns) q.removeFirst() }

    override fun toString() = "RealtimeJudge([redacted])"

    companion object {
        /** b12: ONE scheduler/budget for rejection/watchdog/drop/dial/write recovery; no in-session create retries. */
        const val RECOVERY_BACKOFF_MS = 2_000L
        const val MAX_RECOVERIES = 3
        /** Bound correlation history per connection; overflowing quarantines/reconnects, never forgets/reuses IDs. */
        const val MAX_TRACKED_RESPONSE_IDS = 4096
        const val MAX_RESPONSE_ID_CHARS = 256
        /** b11: 8 s (lab rt21: p99.9 6.3 s; calls with any response > 8 s: 0.17%). */
        const val WATCHDOG_INFLIGHT_MS = 8_000L
        const val WATCHDOG_TURNS = 2
        /** b10: the 2-turn rule only applies to a request at least this old (a normal answer takes 1-2 s). */
        const val WATCHDOG_MIN_AGE_MS = 3_000L
        const val WATCHDOG_TICK_MS = 1_000L
        const val WATCHDOG_RECONNECT_MS = RECOVERY_BACKOFF_MS
        const val WATCHDOG_MAX_RESETS = MAX_RECOVERIES
        const val GAVE_UP = "gave_up"
        /** b11: queued item ops while one response is outstanding (a normal turn queues 2-3). */
        const val MAX_QUEUED_OPS = 64
        const val QUEUE_OVERFLOW = "queue_overflow"
        const val KEEPALIVE_MS = 240_000L
    }
}
