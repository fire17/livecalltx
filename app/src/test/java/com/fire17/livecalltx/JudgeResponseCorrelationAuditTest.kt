package com.fire17.livecalltx

import com.fire17.livecalltx.shield.JudgeProtocol
import com.fire17.livecalltx.shield.RealtimeJudge
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** Read-only b11 incident investigation: test additions only, no product changes.
 * Server responses A/B are distinct from client event_ids resp_N. The two correlation tests deliberately assert the
 * required behavior, not the current implementation: a stale done(A) must not release pending B or flush its ops.
 * All transport and timing are fake; no sockets, host/key access, builds or live requests.
 */
class JudgeResponseCorrelationAuditTest {
    private class Proxy : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        private val inbox = LinkedBlockingQueue<String>()
        @Volatile var closed = false
        @Volatile var throwOnResponseCreate = false
        @Volatile var failedWrites = 0
        override fun sendText(s: String) {
            check(!closed)
            if (throwOnResponseCreate && JSONObject(s).optString("type") == "response.create") {
                failedWrites++
                throw java.io.IOException("synthetic failed write")
            }
            sent += s
        }
        override fun sendBinary(b: ByteArray) { error("text only") }
        override fun read(): String? {
            while (!closed) inbox.poll(5, TimeUnit.MILLISECONDS)?.let { return it }
            return null
        }
        override fun shutdown() { closed = true }
        fun push(j: JSONObject) { inbox.put(j.toString()) }
        fun event(type: String) = push(JSONObject().put("type", type))
        fun created(id: String) = push(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", id)))
        fun done(id: String) = push(JSONObject().put("type", "response.done").put("response", JSONObject().put("id", id).put("status", "completed")))
        fun requests() = sent.map { JSONObject(it) }.filter { it.optString("type") == "response.create" }
        fun mutations() = sent.map { JSONObject(it) }.count { it.optString("type").startsWith("conversation.item.") }
        fun lastClientId(): String = requests().last().getString("event_id")
    }
    private val config = JudgeProtocol.Config.parse(JSONObject()
        .put("instructions", "test observer")
        .put("speaker_labels", JSONObject().put("caller", "CALLER").put("user", "USER"))
        .put("report_tool", JSONObject().put("type", "function").put("name", "report").put("parameters", JSONObject()))
        .put("summary_tool", JSONObject().put("type", "function").put("name", "summarize").put("parameters", JSONObject()))
        .put("report_instructions", "report").put("summary_instructions", "summary")
        .put("window_turns", 8).put("summary_first_s", 20).put("summary_every_s", 30).toString())
    private val clock = AtomicLong(1_000_000)
    private val timers = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
    private val timer = LiveCall.Timer { ms, f -> val x = ms to f; timers += x; { timers.remove(x); Unit } }
    private val proxies = CopyOnWriteArrayList<Proxy>()
    private val states = CopyOnWriteArrayList<String>()
    private lateinit var judge: RealtimeJudge
    private val listener = object : RealtimeJudge.Listener {
        override fun onVerdict(v: JudgeProtocol.Verdict) {}
        override fun onSummary(s: JudgeProtocol.Summary) {}
        override fun onState(label: String) { states += label }
    }
    private fun await(label: String, f: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!f()) { if (System.nanoTime() > end) fail("timeout: $label"); Thread.sleep(2) }
    }
    private fun fire(ms: Long) { timers.filter { it.first == ms }.forEach { timers.remove(it); it.second() } }
    private fun start(): Proxy {
        judge = RealtimeJudge("wss://fake.invalid", "FAKE", config, listener,
            RealtimeTranscriber.Dialer { _, _ -> RealtimeTranscriber.Dial.Ok(Proxy().also { proxies += it }) }, timer, { clock.get() })
        judge.start()
        await("initial dial") { proxies.isNotEmpty() && proxies[0].sent.isNotEmpty() }
        val p = proxies[0]; p.event("session.updated")
        await("ready") { "JUDGE_READY" in states }
        return p
    }
    @After fun close() { if (::judge.isInitialized) judge.close() }
    private fun turn(s: String) = judge.onTurn(JudgeProtocol.Speaker.CALLER, s)
    /** A marker read after the preceding event guarantees its dispatch has completed on the single reader thread. */
    private fun barrier(p: Proxy) {
        // A repeated identical marker could already be visible from the previous barrier. Always choose a label
        // different from the currently visible one; neither preceding response.created/done uses these labels.
        val marker = if (judge.lastServerEvent == "rate_limits_updated") "conversation.item.done" else "rate_limits.updated"
        p.event(marker)
        await("reader barrier") { judge.lastServerEvent == JudgeProtocol.label(marker) }
    }
    private fun privateField(name: String): Any? = RealtimeJudge::class.java.getDeclaredField(name).let { it.isAccessible = true; it.get(judge) }
    private fun pendingClientId(): String? = if (privateField("inFlight") == null) null else privateField("inFlightEventId") as String?

    /** Shared assertions after a stale completion and then B's actual completion; collect ALL failures before failing. */
    private fun assertBIsProtected(p: Proxy, clientB: String, wireBefore: Int) {
        val failures = ArrayList<String>()
        val pending = pendingClientId()
        val count = proxies.sumOf { it.requests().size }
        val mutationCount = p.mutations()
        println("AFTER_STALE_DONE pending=$pending expected=$clientB requests=$count expected=2 mutations=$mutationCount expected=$wireBefore")
        if (pending != clientB) failures += "pending B lost/replaced: expected $clientB but was $pending"
        if (count != 2) failures += "response.create count changed before done(B): expected 2 but was $count"
        if (mutationCount != wireBefore) failures += "queued mutations escaped before done(B): expected $wireBefore but was $mutationCount"
        p.done("B"); barrier(p)
        println("AFTER_REAL_DONE_B requests=${proxies.sumOf { it.requests().size }} mutations=${p.mutations()}")
        if (proxies.sumOf { it.requests().size } != 3) failures += "after done(B), exactly one next request expected (3 total), got ${proxies.sumOf { it.requests().size }}"
        if (p.mutations() <= wireBefore) failures += "queued commit was not flushed after done(B)"
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun staleDoneAAfterBStartsMustNotReleaseB() {
        val p = start()
        turn("turn A"); await("request A") { p.requests().size == 1 }
        p.created("A"); p.done("A"); barrier(p)
        turn("turn B"); await("request B") { p.requests().size == 2 }
        p.created("B"); barrier(p)
        val clientB = p.lastClientId()
        turn("queued for B")
        val before = p.mutations()
        p.done("A")  // delayed duplicate response.done from the older server response
        barrier(p)
        assertBIsProtected(p, clientB, before)
    }

    @Test fun oldRemoteDoneAfterActiveResponseRetryMustNotReleaseB() {
        val old = start()
        turn("first request"); await("request 1") { old.requests().size == 1 }
        val rejected = old.lastClientId()
        old.created("A")
        old.push(JSONObject().put("type", "error").put("error", JSONObject()
            .put("code", "conversation_already_has_active_response").put("event_id", rejected)))
        // APPROVED policy change: the rejected session is abandoned, not retried at 500ms in the same session.
        // Safety assertions below are UNCHANGED; request count is aggregated across both fake connections.
        await("old closed + one bounded retry scheduled") {
            old.closed && judge.openSessions == 0 && timers.any { it.first == RealtimeJudge.RECOVERY_BACKOFF_MS }
        }
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        await("new session") { proxies.size == 2 && proxies[1].sent.isNotEmpty() }
        val p = proxies[1]; p.event("session.updated")
        await("replay request B") { p.requests().size == 1 }
        p.created("B"); barrier(p)
        val clientB = p.lastClientId()
        turn("queued during B")
        val before = p.mutations()
        p.done("A") // stale older server response cannot release current B, even if delivered on the new stream
        barrier(p)
        assertBIsProtected(p, clientB, before)
    }

    @Test fun aThrownResponseCreateWriteMustBeSurfacedAndCounted() {
        val p = start()
        p.throwOnResponseCreate = true
        turn("request whose socket write fails")
        await("fake write attempted") { p.failedWrites == 1 }
        // turn() sends synchronously, so its return guarantees the production send wrapper already handled the throw.
        println("FAILED_WRITE failures=${p.failedWrites} errors=${judge.errors} last=${judge.lastError} pending=${pendingClientId()}")
        val failures = ArrayList<String>()
        if (judge.errors < 1) failures += "write failure was not counted (errors=${judge.errors})"
        if (judge.lastError == "none") failures += "write failure was not surfaced (last_error=none)"
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun noCreatedEventMatchesPreRequestDeletionAndLongerSilenceThanInflight() {
        val p = start()
        p.event("conversation.item.deleted")
        await("deletion ack") { judge.lastServerEvent == "conversation_item_deleted" }
        clock.addAndGet(2_000)
        turn("request with no observed acknowledgement")
        await("sent") { p.requests().size == 1 }
        // No response.created, no delta and no response.done are ever delivered.
        clock.addAndGet(8_100); fire(RealtimeJudge.WATCHDOG_TICK_MS)
        await("watchdog") { judge.watchdogResets == 1 }
        println("NO_CREATED last=${judge.stallLastEvent} silence=${judge.stallSilenceMs} inflight=${judge.inflightMsMax} mutations=${judge.stallMutations}")
        assertEquals("conversation_item_deleted", judge.stallLastEvent)
        assertEquals("requested", judge.stallRequestPhase); assertFalse(judge.stallAckSeen)
        assertEquals(10_100L, judge.stallSilenceMs)
        assertEquals(8_100L, judge.inflightMsMax)
        assertEquals(0, judge.stallMutations)
    }

    @Test fun responseCreatedThenDeltaThenSilenceHasResponseStreamLastEvent() {
        val p = start()
        turn("request with observed response B")
        await("sent") { p.requests().size == 1 }
        clock.addAndGet(200); p.created("B")
        p.push(JSONObject().put("type", "response.function_call_arguments.delta").put("response_id", "B").put("delta", "{}"))
        await("delta") { judge.lastServerEvent == "response_function_call_arguments_delta" }
        clock.addAndGet(8_100); fire(RealtimeJudge.WATCHDOG_TICK_MS)
        await("watchdog") { judge.watchdogResets == 1 }
        println("CREATED_THEN_SILENT last=${judge.stallLastEvent} silence=${judge.stallSilenceMs} inflight=${judge.inflightMsMax} mutations=${judge.stallMutations}")
        assertEquals("response_function_call_arguments_delta", judge.stallLastEvent)
        assertEquals(8_100L, judge.stallSilenceMs)
        assertEquals("active", judge.stallRequestPhase); assertTrue(judge.stallAckSeen)
        assertEquals(8_300L, judge.inflightMsMax)
        assertEquals(0, judge.stallMutations)
    }

    /** Same timer/cap as shipped b11: trips 1/2/3 reconnect; trip 4 gives up and replaces trip 3's diagnostic fields. */
    @Test fun fourthTripGivesUpAndOverwritesLastResetDiagnostics() {
        var p = start()
        turn("hung request"); await("initial request") { p.requests().size == 1 }
        for (trip in 1..4) {
            val event = if (trip == 4) "conversation.item.deleted" else "response.created"
            p.event(event)
            await("last event for trip $trip") { judge.lastServerEvent == JudgeProtocol.label(event) }
            clock.addAndGet(8_001L + trip)
            fire(RealtimeJudge.WATCHDOG_TICK_MS)
            await("socket closed on trip $trip") { p.closed }
            println("TRIP $trip resets=${judge.watchdogResets} reconnects=${judge.reconnects} last=${judge.stallLastEvent} silence=${judge.stallSilenceMs} error=${judge.lastError}")
            if (trip <= 3) {
                assertEquals(trip, judge.watchdogResets)
                assertFalse(judge.gaveUp)
                await("reconnect scheduled") { timers.any { it.first == RealtimeJudge.WATCHDOG_RECONNECT_MS } }
                fire(RealtimeJudge.WATCHDOG_RECONNECT_MS)
                await("next session") { proxies.size == trip + 1 && proxies.last().sent.isNotEmpty() }
                p = proxies.last(); p.event("session.updated")
                await("replay requested") { p.requests().size == 1 }
            }
        }
        await("gave up") { judge.gaveUp }
        assertEquals(3, judge.watchdogResets)
        assertEquals(3, judge.reconnects)
        assertEquals("gave_up", judge.lastError)
        assertEquals("conversation_item_deleted", judge.stallLastEvent)
        assertEquals(8_005L, judge.stallSilenceMs)
        assertEquals(0, judge.stallMutations)
        assertEquals(4, proxies.size)
    }
}
