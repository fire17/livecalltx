package com.fire17.livecalltx

import com.fire17.livecalltx.shield.JudgeProtocol
import com.fire17.livecalltx.shield.RealtimeJudge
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * v0.4.0-b11 (owner's b10 calls: 3 silent judge stalls in 2 calls, each after live-item replacements while a response
 * was in flight): while a response is outstanding no conversation item is created or deleted on the wire; queued
 * mutations flush in order before the next response.create; a session that ends discards them. Invented text only.
 */
class JudgeMutationDeferralTest {

    private class FakeProxy : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        @Volatile var responseId = ""
        private var responseSeq = 0
        /** Wire log: item mutations seen while a response.create had no response.done yet (must stay empty). */
        val midResponse = CopyOnWriteArrayList<String>()
        @Volatile var outstanding = false
        override fun sendBinary(b: ByteArray) { throw AssertionError("the judge never sends audio") }
        override fun sendText(s: String) {
            if (shut) return
            sent += s
            val t = JSONObject(s).getString("type")
            if (t == "response.create") {
                outstanding = true
                responseId = "server_${++responseSeq}"
                push(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", responseId)))
            }
            else if (outstanding && t.startsWith("conversation.item.")) midResponse += t
        }
        override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
        override fun shutdown() { shut = true }
        fun json() = sent.map { JSONObject(it) }
        fun responses() = json().count { it.getString("type") == "response.create" }
        fun push(o: JSONObject) { inbox.put(o.toString()) }
        fun ready() = push(JSONObject().put("type", "session.updated"))
        fun event(type: String) = push(JSONObject().put("type", type))
        fun report(score: Int) {
            push(JSONObject().put("type", "response.function_call_arguments.done").put("name", "report").put("response_id", responseId).put("arguments",
                JSONObject().put("score", score).put("level", JudgeProtocol.levelFor(score)).put("category", "none")
                    .put("signals", JSONArray()).put("asked", JSONArray()).put("given", JSONArray()).put("now", "").toString()))
            done()
        }
        fun summary(text: String) {
            push(JSONObject().put("type", "response.function_call_arguments.done").put("name", "summarize").put("response_id", responseId)
                .put("arguments", JSONObject().put("summary", text).put("now", "").toString()))
            done()
        }
        fun done() {
            outstanding = false
            push(JSONObject().put("type", "response.done").put("response", JSONObject().put("id", responseId).put("status", "completed")
                .put("output", JSONArray().put(JSONObject().put("id", "fc_${System.nanoTime()}").put("type", "function_call")))))
        }
        /** Wire order as "type:item_id" (create uses item.id). */
        fun wire() = json().map { it.getString("type") + ":" + (it.optString("item_id").ifEmpty { it.optJSONObject("item")?.optString("id").orEmpty() }) }
        fun texts(prefix: String) = json().filter { it.getString("type") == "conversation.item.create" }
            .map { it.getJSONObject("item") }.filter { it.optString("id").startsWith(prefix) }
            .map { it.getJSONArray("content").getJSONObject(0).getString("text") }
    }

    private val config = JudgeProtocol.Config.parse(JSONObject()
        .put("instructions", "אתה צופה שקט בשיחה.")
        .put("speaker_labels", JSONObject().put("caller", "[המתקשר]").put("user", "[המשתמש]"))
        .put("report_tool", JSONObject().put("type", "function").put("name", "report").put("parameters", JSONObject()))
        .put("summary_tool", JSONObject().put("type", "function").put("name", "summarize").put("parameters", JSONObject()))
        .put("report_instructions", "דרג.").put("summary_instructions", "סכם.")
        .put("window_turns", 8).put("summary_first_s", 20).put("summary_every_s", 30).toString())   // 8 = the config minimum
    /** A wide window: 64+ creates can pile up while one response runs (the only way to overflow the queue). */
    private val wide = JudgeProtocol.Config.parse(JSONObject()
        .put("instructions", "אתה צופה שקט בשיחה.")
        .put("speaker_labels", JSONObject().put("caller", "[המתקשר]").put("user", "[המשתמש]"))
        .put("report_tool", JSONObject().put("type", "function").put("name", "report").put("parameters", JSONObject()))
        .put("summary_tool", JSONObject().put("type", "function").put("name", "summarize").put("parameters", JSONObject()))
        .put("report_instructions", "דרג.").put("summary_instructions", "סכם.")
        .put("window_turns", 100).put("summary_first_s", 20).put("summary_every_s", 30).toString())

    private val now = AtomicLong(1_000_000L)
    private val proxies = CopyOnWriteArrayList<FakeProxy>()
    private val made = CopyOnWriteArrayList<RealtimeJudge>()
    private val dialer = RealtimeTranscriber.Dialer { _, _ -> RealtimeTranscriber.Dial.Ok(FakeProxy().also { proxies += it }) }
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
        proxies.forEach { assertTrue("item mutations sent mid-response: ${it.midResponse}", it.midResponse.isEmpty()) }
        made.forEach { assertTrue(it.maxLiveSessions <= 1); it.close() }
    }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }
    private fun proxy(i: Int): FakeProxy { waitFor("proxy $i") { proxies.size > i && proxies[i].sent.isNotEmpty() }; return proxies[i] }
    private fun started(cfg: JudgeProtocol.Config = config): Pair<RealtimeJudge, FakeProxy> {
        val j = RealtimeJudge("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", cfg, listener, dialer, timer,
            clock = { now.get() }).also { made += it }
        j.start(); val p = proxy(0); p.ready(); waitFor("ready") { "JUDGE_READY" in states }
        return j to p
    }
    private val C = JudgeProtocol.Speaker.CALLER
    private val U = JudgeProtocol.Speaker.USER

    @Test fun theOwnersStallPatternSendsNothingMidResponseAndTheNextReportSeesTheCommit() {
        val (j, p) = started()
        j.onPartial(C, "אני צריך")                               // live item + report over it
        waitFor("request 1") { p.responses() == 1 }
        val before = p.sent.size
        j.onPartial(C, "אני צריך שתקריא לי")                      // replacement while in flight
        j.onTurn(C, "אני צריך שתקריא לי את הקוד שקיבלת")          // the commit while in flight
        j.onPartial(U, "רגע")
        Thread.sleep(80)
        assertEquals("nothing on the wire while the report runs", before, p.sent.size)
        p.report(30)
        waitFor("request 2") { p.responses() == 2 }
        val w = p.wire()
        val iResp2 = w.indexOfLast { it.startsWith("response.create") }
        val liveId = p.json().first { it.getString("type") == "conversation.item.create" && it.getJSONObject("item").getString("id").startsWith("sh_p") }
            .getJSONObject("item").getString("id")
        val iDel = w.indexOf("conversation.item.delete:$liveId")
        val iTurn = w.indexOfFirst { it.startsWith("conversation.item.create:sh_t") }
        assertTrue("live delete, then the turn, then the request: $w", iDel in 0 until iTurn && iTurn < iResp2)
        assertEquals(listOf("[המתקשר]: אני צריך שתקריא לי את הקוד שקיבלת"), p.texts("sh_t"))
        assertEquals("the caller's queued partial was superseded by the commit", listOf("[המתקשר]: אני צריך", "[המשתמש]: רגע"), p.texts("sh_p"))
        p.report(85); waitFor("verdicts") { verdicts == listOf(30, 85) }
    }

    @Test fun aQueuedCreateDeletedBeforeTheFlushIsDroppedWithIt() {
        val (j, p) = started()
        j.onTurn(C, "א"); waitFor("request 1") { p.responses() == 1 }
        // response outstanding: the window (8) slides twice; turns pushed AND trimmed meanwhile never hit the wire
        for (i in 1..9) j.onTurn(U, "t$i")
        p.report(10); waitFor("request 2") { p.responses() == 2 }
        val creates = p.wire().filter { it.startsWith("conversation.item.create:sh_t") }.map { it.substringAfter(':') }
        val deletes = p.wire().filter { it.startsWith("conversation.item.delete:sh_t") }.map { it.substringAfter(':') }
        assertTrue("never delete what was never created: $deletes vs $creates", creates.containsAll(deletes))
        val alive = p.texts("sh_t").filterIndexed { i, _ -> creates[i] !in deletes }
        assertEquals("window of 8: t2..t9 alive", (2..9).map { "[המשתמש]: t$it" }, alive)
        assertTrue("the turn sent before the response was really deleted", p.wire().indexOfFirst { it.startsWith("conversation.item.delete:sh_t") } > 0)
        assertTrue("trimmed turns that never reached the server were dropped, not deleted", made[0].coalescedOps > 0)
    }

    @Test fun theSummarySwapOfASummarizeResponseWaitsForItsDone() {
        val (j, p) = started()
        j.onTurn(C, "א"); waitFor("r1") { p.responses() == 1 }; p.report(5); waitFor("v1") { verdicts.size == 1 }
        fire(20_000); waitFor("summary req") { p.responses() == 2 }
        // the summary text arrives (arguments.done) BEFORE response.done: its root item must wait for the done
        p.push(JSONObject().put("type", "response.function_call_arguments.done").put("name", "summarize").put("response_id", p.responseId)
            .put("arguments", JSONObject().put("summary", "סיכום").put("now", "").toString()))
        waitFor("summary parsed (reader thread)") { j.summaries == 1 }
        for (i in 1..8) j.onTurn(U, "t$i")                     // slides the window (8) -> places the summary at root
        Thread.sleep(80)
        assertTrue("no root item before done", p.json().none { it.optString("previous_item_id") == "root" && it.getJSONObject("item").getString("id").startsWith("sh_s") })
        p.done()
        waitFor("summary placed after done") { p.json().any { it.optString("previous_item_id") == "root" && it.optJSONObject("item")?.optString("id")?.startsWith("sh_s") == true } }
    }

    @Test fun aReconnectDiscardsTheQueueAndReplaysCleanState() {
        val (j, p) = started()
        j.onPartial(C, "שלום"); waitFor("r1") { p.responses() == 1 }
        j.onPartial(C, "שלום מהבנק")
        j.onTurn(C, "שלום מהבנק, החשבון נפרץ")
        j.onTurn(U, "מה?")
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        fire(RealtimeJudge.WATCHDOG_TICK_MS)
        waitFor("old socket closed") { p.shut }
        waitFor("reconnect scheduled") { timers.any { it.first == RealtimeJudge.WATCHDOG_RECONNECT_MS } }
        fire(RealtimeJudge.WATCHDOG_RECONNECT_MS)
        val p2 = proxy(1); p2.ready()
        waitFor("replay + report") { p2.responses() == 1 }
        assertTrue("zero deletes on the fresh session: ${p2.wire()}", p2.wire().none { it.startsWith("conversation.item.delete") })
        assertEquals(listOf("[המתקשר]: שלום מהבנק, החשבון נפרץ", "[המשתמש]: מה?"), p2.texts("sh_t"))
        assertTrue("no stale live item replayed", p2.texts("sh_p").isEmpty())
        p2.report(60); waitFor("v") { verdicts == listOf(60) }
    }

    // lead (b11 review): a hung response holds every turn in the op queue until the watchdog fires; the reconnect must
    // rebuild from turn STATE (all 3 committed turns), never from the discarded queue, and never delete what was never sent
    @Test fun turnsCommittedDuringAHungResponseAllSurviveTheReconnect() {
        val (j, p) = started()
        j.onTurn(C, "שלום, מדברים מהבנק"); waitFor("r1") { p.responses() == 1 }   // this response hangs
        j.onPartial(U, "כן")
        j.onTurn(U, "כן, מה קרה?")
        j.onPartial(C, "תקריא")
        j.onTurn(C, "תקריא לי את הקוד שקיבלת")
        j.onTurn(U, "רגע אני מחפש")
        Thread.sleep(80)
        val firstSession = p.wire()
        val mutations = firstSession.filter { it.startsWith("conversation.item.") }
        assertEquals("only the first turn ever reached the hung session: $mutations", 1, mutations.size)
        assertTrue(mutations.single().startsWith("conversation.item.create:sh_t"))
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        fire(RealtimeJudge.WATCHDOG_TICK_MS)
        waitFor("old socket closed") { p.shut }
        waitFor("reconnect scheduled") { timers.any { it.first == RealtimeJudge.WATCHDOG_RECONNECT_MS } }
        fire(RealtimeJudge.WATCHDOG_RECONNECT_MS)
        val p2 = proxy(1); p2.ready()
        waitFor("replay + report") { p2.responses() == 1 }
        assertEquals("all 4 committed turns (the first + 3 queued) replayed in order",
            listOf("[המתקשר]: שלום, מדברים מהבנק", "[המשתמש]: כן, מה קרה?", "[המתקשר]: תקריא לי את הקוד שקיבלת", "[המשתמש]: רגע אני מחפש"),
            p2.texts("sh_t"))
        assertTrue("no deletes on the fresh session: ${p2.wire()}", p2.wire().none { it.startsWith("conversation.item.delete") })
        assertTrue("superseded partials are not replayed", p2.texts("sh_p").isEmpty())
        val iLastTurn = p2.wire().indexOfLast { it.startsWith("conversation.item.create:sh_t") }
        assertTrue("the turns land before the report request", iLastTurn < p2.wire().indexOfFirst { it.startsWith("response.create") })
        p2.report(80); waitFor("verdict") { verdicts == listOf(80) }
    }

    @Test fun stallDiagSaysWhereTheServerWentQuiet() {
        val (j, p) = started()
        j.onTurn(C, "א"); waitFor("r1") { p.responses() == 1 }
        p.event("response.created"); p.event("response.output_item.added")
        waitFor("events seen") { j.lastServerEvent == "response_output_item_added" }
        j.onPartial(U, "רגע")                                     // queued, not sent: mutations stay 0
        now.addAndGet(RealtimeJudge.WATCHDOG_INFLIGHT_MS + 1)
        fire(RealtimeJudge.WATCHDOG_TICK_MS)
        waitFor("tripped") { j.watchdogResets == 1 }
        assertEquals("response_output_item_added", j.stallLastEvent)
        assertTrue("silence ≈ the whole wait: ${j.stallSilenceMs}", j.stallSilenceMs >= RealtimeJudge.WATCHDOG_INFLIGHT_MS)
        assertEquals(0, j.stallMutations)
    }

    @Test fun thresholdIsEightSecondsCheckedEverySecond() {
        assertEquals(8_000L, RealtimeJudge.WATCHDOG_INFLIGHT_MS); assertEquals(1_000L, RealtimeJudge.WATCHDOG_TICK_MS)
        val (j, p) = started()
        j.onTurn(C, "א"); waitFor("r1") { p.responses() == 1 }
        now.addAndGet(7_900); fire(1_000); Thread.sleep(50)
        assertFalse("7.9 s is not a stall", p.shut)
        now.addAndGet(200); fire(1_000)
        waitFor("8.1 s is") { p.shut }
        assertEquals(1, j.watchdogResets)
    }

    @Test fun aQueueOverflowReconnectsCleanly() {
        // with a normal window the queue cannot grow past ~2x the window (a queued create and its later trim cancel
        // out); a 100-turn window can pile up more than 64 creates while one response runs
        val (j, p) = started(wide)
        j.onTurn(C, "א"); waitFor("r1") { p.responses() == 1 }
        var i = 0
        while (!p.shut && i < 200) { j.onTurn(if (i % 2 == 0) U else C, "t$i"); i++ }
        waitFor("overflow -> reconnect") { p.shut }
        assertEquals("queue_overflow", j.lastError)
        assertEquals(1, j.watchdogResets)
        assertTrue("bounded: ${made[0].deferredOps}", made[0].deferredOps <= RealtimeJudge.MAX_QUEUED_OPS + 2)
        waitFor("reconnect scheduled") { timers.any { it.first == RealtimeJudge.WATCHDOG_RECONNECT_MS } }
        fire(RealtimeJudge.WATCHDOG_RECONNECT_MS)
        val p2 = proxy(1); p2.ready()
        waitFor("clean replay") { p2.responses() == 1 }
        assertTrue(p2.wire().none { it.startsWith("conversation.item.delete") })
        assertTrue("window replayed, bounded", p2.texts("sh_t").size in 1..100)
    }
}
