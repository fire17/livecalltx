package com.fire17.livecalltx

import com.fire17.livecalltx.shield.JudgeProtocol
import com.fire17.livecalltx.shield.RealtimeJudge
import com.fire17.livecalltx.shield.RollingSummary
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** β Shield L1: the Realtime 2.1 judge against a fake proxy (no network, invented text only). */
class RealtimeJudgeTest {

    private class FakeProxy : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        @Volatile var responseId = ""
        private var responseSeq = 0
        override fun sendBinary(b: ByteArray) { throw AssertionError("the judge never sends audio") }
        override fun sendText(s: String) {
            sent += s
            if (JSONObject(s).optString("type") == "response.create") {
                responseId = "server_${System.identityHashCode(this)}_${++responseSeq}"
                push(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", responseId)))
            }
        }
        override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
        override fun shutdown() { shut = true }
        fun json() = sent.map { JSONObject(it) }
        fun types() = json().map { it.getString("type") }
        fun responses() = json().filter { it.getString("type") == "response.create" }
        fun push(o: JSONObject) { inbox.put(o.toString()) }
        fun ready() = push(JSONObject().put("type", "session.updated"))
        fun call(name: String, args: JSONObject, itemId: String = "fc_${System.nanoTime()}") {
            push(JSONObject().put("type", "response.function_call_arguments.done").put("name", name).put("response_id", responseId).put("arguments", args.toString()))
            push(JSONObject().put("type", "response.done").put("response", JSONObject().put("id", responseId).put("status", "completed")
                .put("output", JSONArray().put(JSONObject().put("id", itemId).put("type", "function_call")))))
        }
    }

    private val config = JudgeProtocol.Config.parse(JSONObject()
        .put("instructions", "אתה צופה שקט בשיחה בין אנשים אחרים. אל תענה להם.")
        .put("speaker_labels", JSONObject().put("caller", "[המתקשר]").put("user", "[המשתמש]"))
        .put("report_tool", JSONObject().put("type", "function").put("name", "report").put("parameters", JSONObject()))
        .put("summary_tool", JSONObject().put("type", "function").put("name", "summarize").put("parameters", JSONObject()))
        .put("report_instructions", "דרג עכשיו.")
        .put("summary_instructions", "סכם עכשיו.")
        .put("window_turns", 8)
        .put("summary_first_s", 20).put("summary_every_s", 30).toString())

    private val proxies = CopyOnWriteArrayList<FakeProxy>()
    private var refuse: Int? = null
    private val dialer = RealtimeTranscriber.Dialer { _, _ ->
        refuse?.let { RealtimeTranscriber.Dial.Refused(it) } ?: RealtimeTranscriber.Dial.Ok(FakeProxy().also { proxies += it })
    }
    /** Manual timers: tests fire them explicitly. */
    private val timers = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
    private val timer = LiveCall.Timer { ms, task -> val e = ms to task; timers += e; { timers.remove(e); Unit } }
    private fun fire(ms: Long) { timers.filter { it.first == ms }.forEach { timers.remove(it); it.second() } }

    private val verdicts = CopyOnWriteArrayList<JudgeProtocol.Verdict>()
    private val summaries = CopyOnWriteArrayList<JudgeProtocol.Summary>()
    private val states = CopyOnWriteArrayList<String>()
    private val listener = object : RealtimeJudge.Listener {
        override fun onVerdict(v: JudgeProtocol.Verdict) { verdicts += v }
        override fun onSummary(s: JudgeProtocol.Summary) { summaries += s }
        override fun onState(label: String) { states += label }
    }
    private val made = CopyOnWriteArrayList<RealtimeJudge>()
    @After fun clean() { made.forEach { it.close() } }

    private fun judge() = RealtimeJudge("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", config, listener, dialer, timer)
        .also { made += it }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    private fun proxy(i: Int = 0): FakeProxy { waitFor("proxy $i") { proxies.size > i && proxies[i].sent.isNotEmpty() }; return proxies[i] }

    private fun report(score: Int, level: String = JudgeProtocol.levelFor(score)) = JSONObject().put("score", score).put("level", level)
        .put("category", "bank_impersonation").put("signals", JSONArray().put("בקשת קוד"))
        .put("asked", JSONArray().put("קוד SMS")).put("given", JSONArray()).put("now", "המתקשר מבקש קוד")

    @Test fun sessionIsTextOnlySilentObserverWithBothTools() {
        judge().start()
        val u = proxy().json().first()
        assertEquals("session.update", u.getString("type"))
        val s = u.getJSONObject("session")
        assertEquals("[\"text\"]", s.getJSONArray("output_modalities").toString())
        assertTrue(s.getJSONObject("audio").getJSONObject("input").isNull("turn_detection"))
        val tools = s.getJSONArray("tools")
        assertEquals(listOf("report", "summarize"), (0 until tools.length()).map { tools.getJSONObject(it).getString("name") })
        assertTrue(s.getString("instructions").contains("צופה שקט"))
    }

    @Test fun turnsBeforeReadyAreQueuedThenLabelledAndReported() {
        val j = judge(); j.start()
        val p = proxy()
        j.onTurn(JudgeProtocol.Speaker.CALLER, "שלום, מדברים מהבנק")
        j.onTurn(JudgeProtocol.Speaker.USER, "כן?")
        assertEquals(1, p.sent.size)                       // only the session.update until ready
        p.ready()
        waitFor("report requested") { p.responses().isNotEmpty() }
        val items = p.json().filter { it.getString("type") == "conversation.item.create" }
            .map { it.getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text") }
        assertEquals(listOf("[המתקשר]: שלום, מדברים מהבנק", "[המשתמש]: כן?"), items)
        val r = p.responses().single().getJSONObject("response")
        assertEquals("report", r.getJSONObject("tool_choice").getString("name"))
        assertTrue(r.getString("instructions").startsWith("אתה צופה שקט"))
        assertTrue(r.getString("instructions").endsWith("דרג עכשיו."))
    }

    @Test fun oneResponseInFlightAndTurnsCoalesce() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        j.onTurn(JudgeProtocol.Speaker.CALLER, "החשבון שלך נפרץ")
        waitFor("first report") { p.responses().size == 1 }
        j.onTurn(JudgeProtocol.Speaker.CALLER, "תקריא לי את הקוד שקיבלת")
        j.onTurn(JudgeProtocol.Speaker.USER, "רגע")
        Thread.sleep(50)
        assertEquals("still one in flight", 1, p.responses().size)
        p.call("report", report(82), itemId = "fc_1")
        waitFor("verdict") { verdicts.size == 1 }
        waitFor("coalesced second report") { p.responses().size == 2 }
        Thread.sleep(50)
        assertEquals(2, p.responses().size)
        val v = verdicts.single()
        assertEquals(82, v.score); assertEquals("stop", v.level); assertEquals(listOf("קוד SMS"), v.asked)
        assertTrue("spent function item deleted", p.json().any { it.getString("type") == "conversation.item.delete" && it.getString("item_id") == "fc_1" })
    }

    @Test fun summaryRunsAfterFirstWindowThenPeriodically() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        j.onTurn(JudgeProtocol.Speaker.CALLER, "שלום")
        waitFor("report") { p.responses().size == 1 }
        p.call("report", report(5))
        waitFor("verdict") { verdicts.size == 1 }
        fire(20_000)
        waitFor("summary requested") { p.responses().size == 2 }
        assertEquals("summarize", p.responses()[1].getJSONObject("response").getJSONObject("tool_choice").getString("name"))
        p.call("summarize", JSONObject().put("summary", "שיחה קצרה, ברכה בלבד").put("now", "פתיחה"))
        waitFor("summary") { summaries.size == 1 }
        assertTrue("next tick scheduled at 30 s", timers.any { it.first == 30_000L })
        fire(30_000)
        Thread.sleep(50)
        assertEquals("no new turns → no new summary", 2, p.responses().size)
    }

    @Test fun windowSlidesAndKeepsSummaryAtRoot() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        j.onTurn(JudgeProtocol.Speaker.CALLER, "t0")
        waitFor("report") { p.responses().size == 1 }
        p.call("report", report(10))
        fire(20_000)
        waitFor("summary req") { p.responses().size == 2 }
        p.call("summarize", JSONObject().put("summary", "סיכום א"))
        waitFor("summary") { summaries.size == 1 }
        for (i in 1..9) j.onTurn(JudgeProtocol.Speaker.USER, "t$i")
        // b11: turns 2-9 and the window trim wait for the in-flight report (t1's), then land before the next request
        waitFor("report for t1") { p.responses().size == 3 }
        p.call("report", report(10))
        waitFor("deletes") { p.json().count { it.getString("type") == "conversation.item.delete" && it.getString("item_id").startsWith("sh_t") } >= 2 }
        val root = p.json().filter { it.getString("type") == "conversation.item.create" && it.optString("previous_item_id") == "root" }
        assertEquals(1, root.size)
        assertEquals("[סיכום עד כה]: סיכום א", root.single().getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text"))
    }

    @Test fun dropReconnectsAndReplaysWindow() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        j.onTurn(JudgeProtocol.Speaker.CALLER, "מדברים מהמשטרה")
        waitFor("report") { p.responses().size == 1 }
        p.shut = true                                       // socket drops
        waitFor("reconnect scheduled") { "JUDGE_RECONNECTING" in states && timers.any { it.first == RealtimeJudge.RECOVERY_BACKOFF_MS } }
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        val p2 = proxy(1); p2.ready()
        waitFor("replayed + reported") { p2.responses().isNotEmpty() }
        val replay = p2.json().filter { it.getString("type") == "conversation.item.create" }
            .map { it.getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text") }
        assertEquals(listOf("[המתקשר]: מדברים מהמשטרה"), replay)
        assertEquals(1, j.reconnects)
    }

    @Test fun refusedKeyStopsWithoutRetry() {
        refuse = 401
        judge().start()
        waitFor("refused") { "JUDGE_REFUSED" in states }
        assertTrue(timers.none { it.first in listOf(RealtimeJudge.RECOVERY_BACKOFF_MS) })
        assertTrue(proxies.isEmpty())
    }

    @Test fun verdictParsingIsDefensive() {
        assertNull(JudgeProtocol.parseVerdict("not json"))
        assertNull(JudgeProtocol.parseVerdict("{\"level\":\"danger\"}"))
        val v = JudgeProtocol.parseVerdict("{\"score\":140,\"level\":\"weird\"}")!!
        assertEquals(100, v.score); assertEquals("stop", v.level)
        assertEquals("safe", JudgeProtocol.parseVerdict("{\"score\":3}")!!.level)
        assertEquals("other", JudgeProtocol.label("response.output_audio.delta"))
    }

    @Test fun rollingSummaryAccumulatesAskedAndGiven() {
        val r = RollingSummary { 1L }
        r.onVerdict(JudgeProtocol.parseVerdict(report(60).toString())!!)
        r.onSummary(JudgeProtocol.Summary("המתקשר טוען שהוא מהבנק", "", listOf("קוד sms", "תעודת זהות"), listOf("תעודת זהות")))
        val v = r.view()
        assertEquals("המתקשר טוען שהוא מהבנק", v.summary)
        assertEquals("המתקשר מבקש קוד", v.now)                   // a blank "now" never erases the last one
        assertEquals(listOf("קוד SMS", "תעודת זהות"), v.asked)  // dedup ignores case
        assertEquals(listOf("תעודת זהות"), v.given)
        r.clear(); assertEquals("", r.view().summary)
    }

    @Test fun contextGoesToRootWithoutTheNumber() {
        val j = judge(); j.start(); val p = proxy()
        j.setContext("נכנסת", false, "נייד")
        p.ready()
        waitFor("context") { p.json().any { it.optString("previous_item_id") == "root" } }
        val text = p.json().first { it.optString("previous_item_id") == "root" }
            .getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text")
        assertEquals("[פרטי השיחה]: כיוון=נכנסת; איש קשר מוכר=לא; סוג מספר=נייד", text)
    }

    @Test fun harnessLayoutParsesWithFourBands() {
        val c = JudgeProtocol.Config.parse(JSONObject()
            .put("instructions", "x")
            .put("tool", JSONObject().put("type", "function").put("name", "report").put("parameters", JSONObject()))
            .put("levels", JSONArray()
                .put(JSONObject().put("id", "safe").put("he", "בטוח").put("min", 0))
                .put(JSONObject().put("id", "suspicious").put("he", "חשוד").put("min", 25))
                .put(JSONObject().put("id", "danger").put("he", "סכנה").put("min", 50))
                .put(JSONObject().put("id", "stop").put("he", "עצור").put("min", 75))).toString())
        assertEquals("summarize", c.summaryName)
        assertEquals("suspicious", JudgeProtocol.levelFor(30, c.bands))
        assertEquals("עצור", JudgeProtocol.hebrew(JudgeProtocol.levelFor(90, c.bands), c.bands))
    }

    @Test fun neverLeaksKey() {
        assertFalse(judge().toString().contains("SENTINEL"))
    }

    // ---- b6 (owner AC7B466E): the judge hears still-spoken text ----

    private fun created(p: FakeProxy, prefix: String) = p.json().filter { it.getString("type") == "conversation.item.create" }
        .map { it.getJSONObject("item") }.filter { it.optString("id").startsWith(prefix) }
    private fun deleted(p: FakeProxy) = p.json().filter { it.getString("type") == "conversation.item.delete" }.map { it.getString("item_id") }
    private fun text(item: JSONObject) = item.getJSONArray("content").getJSONObject(0).getString("text")

    @Test fun threePartialChangesAreThreeSendsOfOneItem() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        val words = listOf("שלום מדברים", "שלום מדברים מהבנק", "שלום מדברים מהבנק תקריא לי את הקוד")
        for ((i, w) in words.withIndex()) {
            j.onPartial(JudgeProtocol.Speaker.CALLER, w)
            waitFor("report ${i + 1}") { p.responses().size == i + 1 }
            p.call("report", report(30 + 20 * i), itemId = "fc_$i")
            waitFor("verdict ${i + 1}") { verdicts.size == i + 1 }
        }
        j.onPartial(JudgeProtocol.Speaker.CALLER, words.last())          // unchanged text: nothing sent
        Thread.sleep(50)
        assertEquals(3, j.partialsSent); assertEquals(2, j.replacements)
        val made = created(p, "sh_p")
        assertEquals(words.map { "[המתקשר]: $it" }, made.map { text(it) })
        val alive = made.map { it.getString("id") } - deleted(p).toSet()
        assertEquals("one live item for the speaker", 1, alive.size)
        assertEquals(3, p.responses().size)
    }

    @Test fun onlyTheNewestPartialPerSpeakerWaitsForTheResponseInFlight() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        j.onPartial(JudgeProtocol.Speaker.CALLER, "החשבון שלך")
        waitFor("first report") { p.responses().size == 1 }
        j.onPartial(JudgeProtocol.Speaker.CALLER, "החשבון שלך נפרץ")
        j.onPartial(JudgeProtocol.Speaker.CALLER, "החשבון שלך נפרץ תקריא לי")
        j.onPartial(JudgeProtocol.Speaker.USER, "רגע")
        Thread.sleep(50)
        assertEquals("nothing new while a response is in flight", 1, created(p, "sh_p").size)
        p.call("report", report(40), itemId = "fc_a")
        waitFor("second report") { p.responses().size == 2 }
        val made = created(p, "sh_p").map { text(it) }
        assertEquals(listOf("[המתקשר]: החשבון שלך", "[המתקשר]: החשבון שלך נפרץ תקריא לי", "[המשתמש]: רגע"), made)
        assertEquals(3, j.partialsSent); assertEquals(1, j.replacements)
    }

    @Test fun theCommittedTurnReplacesTheLiveItem() {
        val j = judge(); j.start(); val p = proxy(); p.ready()
        waitFor("ready") { "JUDGE_READY" in states }
        j.onPartial(JudgeProtocol.Speaker.CALLER, "תקריא לי את")
        waitFor("report") { p.responses().size == 1 }
        val liveId = created(p, "sh_p").single().getString("id")
        j.onTurn(JudgeProtocol.Speaker.CALLER, "תקריא לי את הקוד שקיבלת")
        Thread.sleep(50)
        // b11: nothing touches the conversation while the report over the live item runs
        assertFalse("no delete while in flight", liveId in deleted(p))
        assertTrue("no turn create while in flight", created(p, "sh_t").isEmpty())
        p.call("report", report(80), itemId = "fc_b")
        waitFor("coalesced report") { p.responses().size == 2 }
        val turn = created(p, "sh_t").single()
        assertEquals("[המתקשר]: תקריא לי את הקוד שקיבלת", text(turn))
        val types = p.json().map { it.getString("type") + ":" + (it.optString("item_id").ifEmpty { it.optJSONObject("item")?.optString("id").orEmpty() }) }
        val iDel = types.indexOf("conversation.item.delete:$liveId"); val iCre = types.indexOf("conversation.item.create:${turn.getString("id")}")
        val iResp2 = types.withIndex().filter { it.value.startsWith("response.create") }[1].index
        assertTrue("delete, then create, then the next request: $types", iDel in 0 until iCre && iCre < iResp2)
        Thread.sleep(50)
        assertEquals("no stale partial resent", 1, created(p, "sh_p").size)
    }

    @Test fun partialsBeforeReadyWaitAndOnlyTheNewestGoesIn() {
        val j = judge(); j.start(); val p = proxy()
        j.onPartial(JudgeProtocol.Speaker.CALLER, "שלום")
        j.onPartial(JudgeProtocol.Speaker.CALLER, "שלום מהבנק")
        assertEquals(1, p.sent.size)
        p.ready()
        waitFor("report") { p.responses().isNotEmpty() }
        assertEquals(listOf("[המתקשר]: שלום מהבנק"), created(p, "sh_p").map { text(it) })
        assertEquals(1, j.partialsSent); assertEquals(0, j.replacements)
    }
}
