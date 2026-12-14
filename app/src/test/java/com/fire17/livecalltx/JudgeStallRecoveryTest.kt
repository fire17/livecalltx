package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.JudgeProtocol
import com.fire17.livecalltx.shield.RealtimeJudge
import com.fire17.livecalltx.shield.RealtimeJudgeAdapter
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * v0.4.0-b10 (owner's real call on b8: the judge went silent for the last ~9 turns, verdicts frozen at 62): the two
 * stalls reproduced against a fake proxy, and their recovery. Invented text only; fake clock + manual timers.
 */
class JudgeStallRecoveryTest {

    private class FakeProxy : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        private var responseSeq = 0
        @Volatile private var responseId = ""
        override fun sendBinary(b: ByteArray) { throw AssertionError("the judge never sends audio") }
        override fun sendText(s: String) {
            if (!shut) {
                sent += s
                if (JSONObject(s).optString("type") == "response.create") {
                    responseId = "server_${++responseSeq}"
                    push(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", responseId)))
                }
            }
        }
        override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
        override fun shutdown() { shut = true }
        fun json() = sent.map { JSONObject(it) }
        fun responses() = json().count { it.getString("type") == "response.create" }
        fun push(o: JSONObject) { inbox.put(o.toString()) }
        fun ready() = push(JSONObject().put("type", "session.updated"))
        fun report(score: Int) {
            push(JSONObject().put("type", "response.function_call_arguments.done").put("name", "report").put("response_id", responseId).put("arguments",
                JSONObject().put("score", score).put("level", JudgeProtocol.levelFor(score)).put("category", "bank_impersonation")
                    .put("signals", JSONArray()).put("asked", JSONArray()).put("given", JSONArray()).put("now", "").toString()))
            push(JSONObject().put("type", "response.done").put("response", JSONObject().put("status", "completed")
                .put("output", JSONArray().put(JSONObject().put("id", "fc_${System.nanoTime()}").put("type", "function_call")))))
        }
        /** The client event_id of our latest response.create (the server echoes the event_id of the event that failed). */
        fun lastEventId() = json().lastOrNull { it.getString("type") == "response.create" }?.optString("event_id").orEmpty()
        fun error(code: String, eventId: String? = lastEventId(), param: String? = null) = push(JSONObject().put("type", "error")
            .put("error", JSONObject().put("type", "invalid_request_error").put("code", code).put("message", "SENTINEL_MSG")
                .also { e -> eventId?.let { e.put("event_id", it) }; param?.let { e.put("param", it) } }))
    }

    private val config = JudgeProtocol.Config.parse(JSONObject()
        .put("instructions", "אתה צופה שקט בשיחה בין אנשים אחרים.")
        .put("speaker_labels", JSONObject().put("caller", "[המתקשר]").put("user", "[המשתמש]"))
        .put("report_tool", JSONObject().put("type", "function").put("name", "report").put("parameters", JSONObject()))
        .put("summary_tool", JSONObject().put("type", "function").put("name", "summarize").put("parameters", JSONObject()))
        .put("report_instructions", "דרג עכשיו.").put("summary_instructions", "סכם עכשיו.")
        .put("window_turns", 8).put("summary_first_s", 20).put("summary_every_s", 30).toString())

    private val now = AtomicLong(1_000_000L)
    private val proxies = CopyOnWriteArrayList<FakeProxy>()
    private val made = CopyOnWriteArrayList<RealtimeJudge>()
    /** Sessions open at the moment of each dial: must always be 0 (never two sessions on the key). */
    private val openAtDial = CopyOnWriteArrayList<Int>()
    /** Dials that fail before the next one connects (a down server). */
    @Volatile private var failDials = 0
    private val dials = java.util.concurrent.atomic.AtomicInteger()
    private val dialer = RealtimeTranscriber.Dialer { _, _ ->
        dials.incrementAndGet()
        openAtDial += made.sumOf { it.openSessions }
        if (failDials > 0) { failDials--; RealtimeTranscriber.Dial.Failed }
        else RealtimeTranscriber.Dial.Ok(FakeProxy().also { proxies += it })
    }
    private val timers = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
    private val timer = LiveCall.Timer { ms, task -> val e = ms to task; timers += e; { timers.remove(e); Unit } }
    private fun fire(ms: Long) { timers.filter { it.first == ms }.forEach { timers.remove(it); it.second() } }

    private val verdicts = CopyOnWriteArrayList<Int>()
    private val states = CopyOnWriteArrayList<String>()
    private val listener = object : RealtimeJudge.Listener {
        override fun onVerdict(v: JudgeProtocol.Verdict) { verdicts += v.score }
        override fun onSummary(s: JudgeProtocol.Summary) {}
        override fun onState(label: String) { states += label }
    }

    @After fun clean() {
        // b10 (lead): across retry() and the watchdog, never more than ONE socket open or dialing at any time
        made.forEach { assertTrue("max live sessions ${it.maxLiveSessions}", it.maxLiveSessions <= 1) }
        assertTrue("open at dial $openAtDial", openAtDial.all { it == 0 })
        made.forEach { it.close() }; Shield.resetForTests()
    }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    private fun proxy(i: Int): FakeProxy { waitFor("proxy $i") { proxies.size > i && proxies[i].sent.isNotEmpty() }; return proxies[i] }

    private fun started(): Pair<RealtimeJudge, FakeProxy> {
        val j = RealtimeJudge("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", config, listener, dialer, timer,
            clock = { now.get() }).also { made += it }
        j.start()
        val p = proxy(0); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        return j to p
    }

    private fun turn(j: RealtimeJudge, t: String) = j.onTurn(JudgeProtocol.Speaker.CALLER, t)

    /** Waits for the watchdog's 2 s reconnect, fires it, and readies the new session. */
    private fun reconnect(i: Int): FakeProxy {
        waitFor("watchdog reconnect scheduled") { timers.any { it.first == RealtimeJudge.WATCHDOG_RECONNECT_MS } }
        fire(RealtimeJudge.WATCHDOG_RECONNECT_MS)
        return proxy(i).also { it.ready() }
    }

    // ---- stall 1: our response.create rejected as "already has an active response" ----

    @Test fun activeResponseRejectionRecoversWithinTheNextTurn() {
        val (j, p) = started()
        turn(j, "שלום, מדברים מהבנק")
        waitFor("request 1") { p.responses() == 1 }
        p.report(20); waitFor("verdict 1") { verdicts.size == 1 }
        turn(j, "תקריא לי את הקוד שקיבלת")
        waitFor("request 2") { p.responses() == 2 }
        p.error("conversation_already_has_active_response")    // instead of response.done: none will ever come for it
        waitFor("retry scheduled") { timers.any { it.first == 500L } }
        j.onPartial(JudgeProtocol.Speaker.USER, "רגע אני")    // b9: this partial was stuck in the queue forever
        assertEquals("one request at a time: nothing while the retry waits", 2, p.responses())
        fire(500)
        waitFor("request 3 = the retry") { p.responses() == 3 }
        p.report(85)
        waitFor("verdicts resume") { verdicts == listOf(20, 85) }
        assertEquals(1, j.partialsSent)
        assertEquals(1, j.errors); assertEquals("conversation_already_has_active_response", j.lastError)
        assertEquals(0, j.watchdogResets)
    }

    @Test fun theFullErrorCodeReachesTheGenieLink() {
        val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
        Shield.resetForTests(); assertTrue(Shield.install(rules))
        Shield.attachJudge { l ->
            RealtimeJudgeAdapter("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", config, l, {}, dialer, { states += it }, timer)
        }
        Shield.begin(CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL))
        Shield.onTurn(ShieldTurn("f1", Speaker.FAR, "שלום", 0L))
        val p = proxy(0); p.ready()
        waitFor("request") { p.responses() == 1 }
        p.error("conversation_already_has_active_response")
        waitFor("counted") { Shield.judgeErrors == 1 }
        val sh = com.fire17.livecalltx.link.LinkStatus.shield()
        assertEquals("conversation_already_has_active_response", sh.getString("shield_judge_last_error"))
        assertEquals(1, sh.getInt("shield_judge_errors"))
        Shield.end()
        assertEquals("kept after the call", "conversation_already_has_active_response",
            com.fire17.livecalltx.link.LinkStatus.shield().getString("shield_judge_last_error"))
    }

    // b10 (lead review): the judge sends many conversation.item.delete events (54 replacements on the owner's call); a
    // delete of an item the server already dropped errors out. That must NOT release the running response, or the next
    // pump() sends a second response.create -> "already has an active response" -> the very stall of the device.
    @Test fun anItemNotFoundErrorDuringAResponseDoesNotReleaseIt() {
        val (j, p) = started()
        turn(j, "שלום, מהבנק"); waitFor("request") { p.responses() == 1 }
        j.onPartial(JudgeProtocol.Speaker.USER, "כן")          // queued while the response runs
        p.error("item_not_found", eventId = null, param = "item_id")
        waitFor("counted") { j.errors == 1 }
        turn(j, "תקריא לי את הקוד")
        Thread.sleep(100)
        assertEquals("no second response.create while one runs", 1, p.responses())
        p.report(70)
        waitFor("verdict on response.done") { verdicts == listOf(70) }
        waitFor("the queued turn + partial get the next request") { p.responses() == 2 }
        assertEquals("item_not_found", j.lastError)
        assertEquals(0, j.watchdogResets)
    }

    @Test fun anErrorForAnOlderRequestDoesNotReleaseTheCurrentOne() {
        val (j, p) = started()
        turn(j, "א"); waitFor("request 1") { p.responses() == 1 }
        val first = p.lastEventId()
        p.report(10); waitFor("verdict 1") { verdicts.size == 1 }
        turn(j, "ב"); waitFor("request 2") { p.responses() == 2 }
        assertTrue(p.lastEventId() != first)
        p.error("server_error", eventId = first)               // a late error about request 1
        turn(j, "ג"); Thread.sleep(100)
        assertEquals(2, p.responses())
        p.report(20); waitFor("verdict 2") { verdicts == listOf(10, 20) }
    }

    @Test fun everyResponseCreateCarriesItsOwnEventId() {
        val (j, p) = started()
        repeat(3) { i -> turn(j, "t$i"); waitFor("request ${i + 1}") { p.responses() == i + 1 }; p.report(5); waitFor("v${i + 1}") { verdicts.size == i + 1 } }
        val ids = p.json().filter { it.getString("type") == "response.create" }.map { it.getString("event_id") }
        assertEquals(listOf("resp_1", "resp_2", "resp_3"), ids)
    }

    @Test fun aGenericErrorInsteadOfDoneRecoversOnTheNextTurn() {
        val (j, p) = started()
        turn(j, "א"); waitFor("request 1") { p.responses() == 1 }
        p.error("server_error")
        turn(j, "ב"); waitFor("request 2") { p.responses() == 2 }
        p.report(30); waitFor("verdict") { verdicts == listOf(30) }
        assertEquals("server_error", j.lastError)
    }

    @Test fun activeResponseRetriesAreCappedThenTheWatchdogReconnects() {
        val (j, p) = started()
        turn(j, "א"); waitFor("request 1") { p.responses() == 1 }
        for ((n, ms) in RealtimeJudge.ACTIVE_RETRY_MS.withIndex()) {
            p.error("conversation_already_has_active_response")
            // the 1 s retry shares its delay with the 1 s watchdog tick: wait for BOTH timers at that delay
            val want = if (ms == RealtimeJudge.WATCHDOG_TICK_MS) 2 else 1
            waitFor("retry ${n + 1} scheduled at $ms") { j.errors == n + 1 && timers.count { it.first == ms } >= want }
            fire(ms)
            waitFor("retry ${n + 1} sent") { p.responses() == n + 2 }
        }
        p.error("conversation_already_has_active_response")   // 4th consecutive rejection: no more retries
        Thread.sleep(100)
        assertEquals("1 request + 3 retries, never more", 4, p.responses())
        assertEquals(4, j.errors)
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        turn(j, "ב")
        val p2 = reconnect(1)
        waitFor("report on the new session") { p2.responses() == 1 }
        p2.report(60); waitFor("verdict") { verdicts == listOf(60) }
        assertEquals(1, j.watchdogResets)
        assertEquals(listOf(0, 0), openAtDial)
    }

    // ---- stall 2: a silent half-open socket (no reply, no close) ----

    @Test fun silentSocketIsReconnectedByTheWatchdogAndTheWindowReplayed() {
        val (j, p) = started()
        turn(j, "מדברים ממחלקת הונאות")
        waitFor("request") { p.responses() == 1 }
        now.addAndGet(RealtimeJudge.WATCHDOG_MIN_AGE_MS)
        turn(j, "החשבון שלך נפרץ")
        assertFalse("one turn after the request is not enough", p.shut)
        turn(j, "תקריא לי את הקוד")                            // 2 committed turns after an unanswered request
        waitFor("old socket closed first") { p.shut }
        val p2 = reconnect(1)
        waitFor("replay + report") { p2.responses() == 1 }
        val replay = p2.json().filter { it.getString("type") == "conversation.item.create" && it.getJSONObject("item").getString("id").startsWith("sh_t") }
            .map { it.getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text") }
        assertEquals(listOf("[המתקשר]: מדברים ממחלקת הונאות", "[המתקשר]: החשבון שלך נפרץ", "[המתקשר]: תקריא לי את הקוד"), replay)
        p2.report(90); waitFor("verdict") { verdicts == listOf(90) }
        assertEquals(1, j.watchdogResets); assertEquals(1, j.reconnects)
        assertEquals("never two sessions on the key", listOf(0, 0), openAtDial)
        assertTrue(j.inflightMsMax >= RealtimeJudge.WATCHDOG_MIN_AGE_MS)
    }

    @Test fun theWatchdogTimerFiresEvenWhenNobodySpeaks() {
        val (j, p) = started()
        turn(j, "א"); waitFor("request") { p.responses() == 1 }
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        fire(RealtimeJudge.WATCHDOG_TICK_MS)
        waitFor("closed by the tick") { p.shut }
        reconnect(1)
        assertEquals(1, j.watchdogResets)
    }

    @Test fun turnsDuringANormalOneSecondRequestDoNotTripTheWatchdog() {
        val (j, p) = started()
        turn(j, "א"); waitFor("request") { p.responses() == 1 }
        now.addAndGet(1_000)
        repeat(3) { turn(j, "t$it") }                         // queued while a normal request is in flight
        fire(RealtimeJudge.WATCHDOG_TICK_MS)
        Thread.sleep(100)
        assertFalse(p.shut); assertEquals(0, j.watchdogResets)
        p.report(10); waitFor("verdict") { verdicts == listOf(10) }
        waitFor("coalesced next request") { p.responses() == 2 }
    }

    @Test fun theWatchdogGivesUpAfterThreeReconnectsAndNeverDialsAgain() {
        val (j, p0) = started()
        var p = p0
        turn(j, "א"); waitFor("request") { p.responses() == 1 }
        for (i in 1..RealtimeJudge.WATCHDOG_MAX_RESETS) {
            now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
            turn(j, "t$i")
            waitFor("closed $i") { p.shut }
            p = reconnect(i)
            waitFor("request on session $i") { p.responses() == 1 }
        }
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        turn(j, "last")
        waitFor("gave up") { "JUDGE_GAVE_UP" in states }
        waitFor("last socket closed") { p.shut }
        Thread.sleep(150)
        assertFalse("no further reconnect", timers.any { it.first == RealtimeJudge.WATCHDOG_RECONNECT_MS })
        assertEquals(RealtimeJudge.WATCHDOG_MAX_RESETS + 1, proxies.size)
        assertEquals(RealtimeJudge.WATCHDOG_MAX_RESETS, j.watchdogResets)
        assertEquals("gave_up", j.lastError)
        turn(j, "after"); j.onPartial(JudgeProtocol.Speaker.USER, "x")
        assertEquals(RealtimeJudge.WATCHDOG_MAX_RESETS + 1, proxies.size)
        assertTrue(openAtDial.all { it == 0 })
    }

    @Test fun aDownServerRetriesOneDialAtATimeThenTheWatchdogStillWorks() {
        failDials = 2                                           // the first 2 dials fail (server down / connect timeout)
        val j = RealtimeJudge("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", config, listener, dialer, timer,
            clock = { now.get() }).also { made += it }
        j.start()
        waitFor("retry 1 scheduled") { timers.any { it.first == RealtimeJudge.BACKOFF_MS[0] } }
        turn(j, "א")                                            // speech while down: queued, nothing dials in parallel
        assertEquals(1, dials.get())
        fire(RealtimeJudge.BACKOFF_MS[0])
        waitFor("retry 2 scheduled") { timers.any { it.first == RealtimeJudge.BACKOFF_MS[1] } }
        assertEquals(2, dials.get())
        fire(RealtimeJudge.BACKOFF_MS[1])
        val p = proxy(0); p.ready()
        waitFor("queued turn reported") { p.responses() == 1 }
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        fire(RealtimeJudge.WATCHDOG_TICK_MS)                    // silent socket: the watchdog reconnects
        waitFor("closed") { p.shut }
        reconnect(1)
        assertEquals(4, dials.get())
        assertEquals(1, j.maxLiveSessions)
        assertEquals(1, j.watchdogResets); assertEquals(3, j.reconnects)
    }

    @Test fun diagLabelsAreAsciiAndNeverTheErrorMessage() {
        val (j, p) = started()
        turn(j, "א"); waitFor("request") { p.responses() == 1 }
        p.push(JSONObject().put("type", "error").put("error", JSONObject().put("code", "rate limit: קוד/1").put("message", "SENTINEL_MSG")))
        waitFor("error counted") { j.errors == 1 }
        assertEquals("ratelimit1", j.lastError)
        assertFalse(j.lastError.contains("SENTINEL"))
    }

    // ---- Fusion state survives a judge reconnect (only the transport restarts) ----

    @Test fun fusionStateSurvivesAJudgeReconnect() {
        val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
        Shield.resetForTests(); assertTrue(Shield.install(rules))
        Shield.attachJudge { l ->
            RealtimeJudgeAdapter("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", config, l, {}, dialer, { states += it }, timer)
        }
        Shield.begin(CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL))
        Shield.onTurn(ShieldTurn("f1", Speaker.FAR, "שלום, מהבנק. תקריא לי את הקוד שקיבלת עכשיו בהודעה.", 0L))
        val p = proxy(0); p.ready()
        waitFor("request") { p.responses() == 1 }
        p.report(80)
        waitFor("verdict fused") { Shield.judgeVerdicts == 1 }
        val before = Shield.json()
        assertEquals("stop", before.getString("level"))
        p.shut = true                                           // transport drop: the judge reconnects on its own
        // the 1 s backoff shares its delay with the 1 s tick; the tick is cancelled before JUDGE_RECONNECTING
        waitFor("reconnect scheduled") { "JUDGE_RECONNECTING" in states && timers.any { it.first == RealtimeJudge.BACKOFF_MS[0] } }
        fire(RealtimeJudge.BACKOFF_MS[0])
        val p2 = proxy(1); p2.ready()
        waitFor("replayed + requested") { p2.responses() == 1 }
        val after = Shield.json()
        for (k in listOf("score", "level", "critical", "category", "categoryHe")) assertEquals(k, before.get(k), after.get(k))
        assertEquals(1, Shield.judgeWsReconnects)
        p2.report(5)                                            // a low verdict after the reconnect: the peak/floor still hold
        waitFor("verdict 2") { Shield.judgeVerdicts == 2 }
        assertEquals("stop", Shield.json().getString("level"))
        assertTrue(Shield.json().getInt("score") >= 75)
    }
}
