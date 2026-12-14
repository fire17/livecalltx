package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Judge
import com.fire17.livecalltx.shield.JudgeProtocol
import com.fire17.livecalltx.shield.JudgeVerdict
import com.fire17.livecalltx.shield.RealtimeJudgeAdapter
import com.fire17.livecalltx.shield.RollingSummary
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** β Shield: the adapter between the app's Judge contract and the Realtime 2.1 judge (fake proxy, invented text only). */
class RealtimeJudgeAdapterTest {

    private class FakeProxy : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        /** b11: answer every report at once (the judge holds item changes while a response is outstanding). */
        @Volatile var autoReport = false
        @Volatile var responseId = ""
        private var responses = 0
        override fun sendBinary(b: ByteArray) { throw AssertionError("the judge never sends audio") }
        override fun sendText(s: String) {
            sent += s
            if (JSONObject(s).getString("type") == "response.create") {
                responseId = "server_${System.identityHashCode(this)}_${++responses}"
                push(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", responseId)))
                if (autoReport) call("report", JSONObject().put("score", 5).put("level", JudgeProtocol.levelFor(5)))
            }
        }
        override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
        override fun shutdown() { shut = true }
        fun json() = sent.map { JSONObject(it) }
        fun items() = json().filter { it.getString("type") == "conversation.item.create" }
            .map { it.getJSONObject("item").getJSONArray("content").getJSONObject(0).getString("text") }
        fun push(o: JSONObject) { inbox.put(o.toString()) }
        fun ready() = push(JSONObject().put("type", "session.updated"))
        fun call(name: String, args: JSONObject) {
            push(JSONObject().put("type", "response.function_call_arguments.done").put("name", name).put("arguments", args.toString()).put("response_id", responseId))
            push(JSONObject().put("type", "response.done").put("response", JSONObject()
                .put("output", JSONArray().put(JSONObject().put("id", "fc_${System.nanoTime()}").put("type", "function_call")))))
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
    private val dialer = RealtimeTranscriber.Dialer { _, _ -> RealtimeTranscriber.Dial.Ok(FakeProxy().also { proxies += it }) }
    private val timer = LiveCall.Timer { _, _ -> { Unit } }
    private val verdicts = CopyOnWriteArrayList<JudgeVerdict>()
    private val views = CopyOnWriteArrayList<RollingSummary.View>()
    private val made = CopyOnWriteArrayList<RealtimeJudgeAdapter>()
    @After fun clean() { made.forEach { it.close() } }

    private fun adapter() = RealtimeJudgeAdapter("wss://x.test/v1/realtime?model=gpt-realtime-2.1", "SENTINEL_KEY", config,
        Judge.Listener { verdicts += it }, { views += it }, dialer, timer = timer).also { made += it }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    private fun proxy(): FakeProxy { waitFor("proxy") { proxies.isNotEmpty() && proxies[0].sent.isNotEmpty() }; return proxies[0] }

    private val ctx = CallContext.of(CallContext.Direction.INCOMING, "+972501234567", null, true)   // not a contact

    @Test fun farIsCallerMeIsUserAndTheNumberNeverLeaves() {
        val a = adapter(); val p = proxy(); p.autoReport = true; p.ready()
        a.onTurn(ShieldTurn("t1", Speaker.FAR, "שלום, מדברים מהבנק", 0L), ctx)
        a.onTurn(ShieldTurn("t2", Speaker.ME, "כן?", 1L), ctx)
        waitFor("both turns") { p.items().count { it.startsWith("[המתקשר]") || it.startsWith("[המשתמש]") } >= 2 }
        val turns = p.items().filter { it.startsWith("[המתקשר]") || it.startsWith("[המשתמש]") }
        assertEquals(listOf("[המתקשר]: שלום, מדברים מהבנק", "[המשתמש]: כן?"), turns)
        val all = p.sent.joinToString("\n")
        assertFalse("number leaked", all.contains("501234567"))
        assertFalse("key leaked", all.contains("SENTINEL_KEY"))
        assertFalse(a.toString().contains("SENTINEL_KEY"))
    }

    @Test fun realReconnectKeepsShieldDegradedUntilAFreshCurrentSessionReport() {
        val timers = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
        val manual = LiveCall.Timer { ms, f -> val entry = ms to f; timers += entry; { timers.remove(entry); Unit } }
        val shield = com.fire17.livecalltx.shield.Shield
        shield.resetForTests()
        val rules = java.io.File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
        assertTrue(shield.install(rules))
        shield.attachJudge { l -> RealtimeJudgeAdapter("wss://fake.invalid", "FAKE", config, l,
            dialer = dialer, timer = manual).also { made += it } }
        try {
            shield.begin(ctx)
            shield.onTurn(ShieldTurn("a", Speaker.FAR, "שלום", 0L))
            val first = proxy(); first.ready()
            waitFor("first request") { first.responseId.isNotEmpty() }
            first.call("report", JSONObject().put("score", 10))
            waitFor("available") { shield.json().getBoolean("judgeAvailable") }
            val staleId = first.responseId
            first.shut = true
            waitFor("reconnecting and retry timer") {
                shield.json().getString("judgeAvailability") == "reconnecting" && timers.any { it.first == 1000L }
            }
            timers.filter { it.first == 1000L }.forEach { timers.remove(it); it.second() }
            waitFor("new connection") { proxies.size == 2 && proxies[1].sent.isNotEmpty() }
            val second = proxies[1]; second.ready()
            waitFor("new session loading") { second.responseId.isNotEmpty() && shield.json().getString("judgeAvailability") == "loading" }
            assertFalse(shield.json().getBoolean("judgeAvailable"))
            second.push(JSONObject().put("type", "response.function_call_arguments.done").put("name", "report")
                .put("response_id", staleId).put("arguments", JSONObject().put("score", 0).toString()))
            Thread.sleep(80)
            assertFalse("old connection's report cannot restore availability", shield.json().getBoolean("judgeAvailable"))
            assertTrue(shield.json().getString("judgeWarning").isNotEmpty())
            second.push(JSONObject().put("type", "response.done").put("response", JSONObject().put("id", staleId)))
            Thread.sleep(80)
            assertFalse("a stale completion alone cannot mark healthy", shield.json().getBoolean("judgeAvailable"))
            assertTrue(shield.json().getString("judgeWarning").isNotEmpty())
            // b11's stale-done dispatch defect is intentionally NOT fixed by availability. A NEW request and its
            // current-session report are required to restore health, never the stale completion above.
            shield.onTurn(ShieldTurn("fresh", Speaker.FAR, "שלום שוב", 1L))
            waitFor("fresh request after the stale completion") { second.json().count { it.optString("type") == "response.create" } == 2 }
            second.call("report", JSONObject().put("score", 10))
            waitFor("fresh report restores available") { shield.json().getBoolean("judgeAvailable") }
            assertEquals("", shield.json().getString("judgeWarning"))
        } finally { shield.resetForTests() }
    }

    @Test fun onlyTheObservedCurrentResponseCanYieldAnAvailableVerdict() {
        val a = adapter(); val p = proxy(); p.ready()
        a.onTurn(ShieldTurn("t1", Speaker.FAR, "שלום", 0L), ctx)
        waitFor("response requested") { p.responseId.isNotEmpty() }
        p.push(JSONObject().put("type", "response.function_call_arguments.done").put("name", "report")
            .put("response_id", "obsolete_server_response").put("arguments", JSONObject().put("score", 5).toString()))
        Thread.sleep(80)
        assertTrue("stale response cannot yield a trusted current-session verdict", verdicts.isEmpty())
        p.call("report", JSONObject().put("score", 5))
        waitFor("valid current verdict") { verdicts.size == 1 }
        assertEquals(1, verdicts.single().session)
        assertTrue(verdicts.single().currentSession)
    }

    @Test fun contextIsSentOnceUntilItChanges() {
        val a = adapter(); val p = proxy(); p.autoReport = true; p.ready()
        repeat(3) { a.onTurn(ShieldTurn("t$it", Speaker.FAR, "משפט $it", it.toLong()), ctx) }
        waitFor("turns") { p.items().count { it.startsWith("[המתקשר]") } == 3 }
        val before = p.items().size - 3
        a.onTurn(ShieldTurn("t9", Speaker.FAR, "עוד משפט", 9L), CallContext.of(CallContext.Direction.INCOMING, "+972501234567", "דנה", true))
        waitFor("4th turn") { p.items().count { it.startsWith("[המתקשר]") } == 4 }
        assertEquals("one context item per distinct context", 1, before)
        assertEquals(before + 1 + 4, p.items().size)
    }

    @Test fun verdictIsForwardedAndFeedsTheRollingView() {
        val a = adapter(); val p = proxy(); p.ready()
        a.onTurn(ShieldTurn("t1", Speaker.FAR, "תקריא לי את הקוד שקיבלת", 0L), ctx)
        waitFor("report requested") { p.json().any { it.getString("type") == "response.create" } }
        p.call("report", JSONObject().put("score", 80).put("level", JudgeProtocol.levelFor(80))
            .put("category", "otp").put("asked", JSONArray().put("קוד")).put("now", "מבקש קוד"))
        waitFor("verdict") { verdicts.isNotEmpty() }
        assertEquals(80, verdicts[0].score)
        waitFor("view") { views.isNotEmpty() }
        assertTrue(views.last().asked.contains("קוד"))
    }
}
