package com.fire17.livecalltx

import com.fire17.livecalltx.shield.*
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** b12 health acceptance through the ACTUAL production adapter + Shield, using raw fake server events.
 * No caller supplies currentSession/eligible flags. No keys, sockets or live endpoint access.
 */
class JudgeAvailabilityProtocolTest {
    private class Wire : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        override fun sendBinary(b: ByteArray) { error("text only") }
        override fun sendText(s: String) { check(!shut); sent += s }
        override fun read(): String? {
            while (!shut) inbox.poll(5, TimeUnit.MILLISECONDS)?.let { return it }
            return null
        }
        override fun shutdown() { shut = true }
        fun push(e: JSONObject) { inbox.put(e.toString()) }
        fun event(type: String) = push(JSONObject().put("type", type))
        fun created(id: String) = push(JSONObject().put("type", "response.created").put("response", JSONObject().put("id", id)))
        fun done(id: String) = push(JSONObject().put("type", "response.done").put("response", JSONObject().put("id", id).put("status", "completed")))
        fun args(id: String, score: Int, now: String = "") = push(arguments(id, score, now))
        fun clientId() = sent.map { JSONObject(it) }.last { it.optString("type") == "response.create" }.getString("event_id")
        companion object {
            fun arguments(id: String, score: Int, now: String = "") = JSONObject()
                .put("type", "response.function_call_arguments.done").put("response_id", id).put("name", "report")
                .put("arguments", JSONObject().put("score", score).put("level", Level.forScore(score).id)
                    .put("category", "none").put("now", now).toString())
        }
    }
    private val config = JudgeProtocol.Config.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/judge.json").readText())
    private val time = AtomicLong(1_000_000)
    private val wires = CopyOnWriteArrayList<Wire>()
    private val tasks = CopyOnWriteArrayList<Pair<Long, () -> Unit>>()
    private val timer = LiveCall.Timer { ms, f -> val e = ms to f; tasks += e; { tasks.remove(e); Unit } }
    private lateinit var adapter: RealtimeJudgeAdapter
    private val transport: RealtimeJudge get() = RealtimeJudgeAdapter::class.java.getDeclaredField("judge")
        .let { it.isAccessible = true; it.get(adapter) as RealtimeJudge }
    private var turn = 0
    private val ctx = CallContext(direction=CallContext.Direction.INCOMING, known=false, kind=CallContext.NumberKind.LOCAL)
    private fun waitFor(label: String, f: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
        while (!f()) { if (System.nanoTime()>end) fail("timeout: $label"); Thread.sleep(2) }
    }
    private fun fire(ms: Long) = tasks.filter { it.first==ms }.forEach { tasks.remove(it); it.second() }
    private fun drainCallbacks() {
        val sourceQueue = RealtimeJudge::class.java.getDeclaredField("observer").let {
            it.isAccessible=true; it.get(transport) as java.util.concurrent.ExecutorService
        }
        if(!sourceQueue.isShutdown) sourceQueue.submit {}.get(3,TimeUnit.SECONDS)
        val executor = RealtimeJudgeAdapter::class.java.getDeclaredField("notifications").let {
            it.isAccessible=true; it.get(adapter) as java.util.concurrent.ExecutorService
        }
        executor.submit {}.get(3, TimeUnit.SECONDS)
    }
    private fun barrier(w: Wire) {
        val marker = if (transport.lastServerEvent=="rate_limits_updated") "conversation.item.done" else "rate_limits.updated"
        w.event(marker)
        waitFor("reader marker") { transport.lastServerEvent==JudgeProtocol.label(marker) }
        val observer = RealtimeJudge::class.java.getDeclaredField("observer").let {
            it.isAccessible=true; it.get(transport) as java.util.concurrent.ExecutorService
        }
        if(!observer.isShutdown) observer.submit {}.get(3,TimeUnit.SECONDS)
        drainCallbacks()
    }
    private fun speak(text: String = "שלום") {
        Shield.onTurn(ShieldTurn("t${++turn}", Speaker.FAR, text, time.get()))
    }
    private fun requestCount(w: Wire) = w.sent.map { JSONObject(it) }.count { it.optString("type")=="response.create" }
    @Before fun setup() {
        Shield.resetForTests()
        assertTrue(Shield.install(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()))
        Shield.attachJudge { listener -> RealtimeJudgeAdapter("wss://fake.invalid", "FAKE", config, listener,
            { v -> Shield.onSummary(v.now, v.summary, v.asked, v.given) },
            RealtimeTranscriber.Dialer { _, _ -> RealtimeTranscriber.Dial.Ok(Wire().also { wires += it }) },
            timer=timer, clock={ time.get() }).also { adapter=it } }
        Shield.begin(ctx); speak()
        waitFor("dial") { wires.size==1 && wires[0].sent.isNotEmpty() }
        wires[0].event("session.updated")
        waitFor("first request") { requestCount(wires[0])==1 }
        barrier(wires[0])
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
    }
    @After fun close() { Shield.resetForTests() }
    private fun establishA(w: Wire) {
        w.created("A"); w.args("A",10); w.done("A"); barrier(w)
        assertEquals("available", Shield.json().getString("judgeAvailability"))
    }
    /** A genuine item error marks health unavailable without rejecting any report request. No state is injected. */
    private fun degradeWithoutChangingCurrentRequest(w: Wire) {
        w.push(JSONObject().put("type","error").put("error",JSONObject().put("code","item_not_found").put("param","item_id")))
        barrier(w)
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
    }
    private fun assertIgnored(before: Int, peak: Int) {
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
        assertTrue(Shield.json().getString("judgeWarning").isNotEmpty())
        assertEquals(before, Shield.judgeVerdicts)
        assertEquals(peak, Shield.scoreMax)
    }

    @Test fun lateCreatedAAndArgumentsACannotReplaceAcknowledgedBOrRestoreHealth() {
        val w=wires[0]; establishA(w)
        speak(); waitFor("B request") { requestCount(w)==2 }
        w.created("B"); barrier(w)
        degradeWithoutChangingCurrentRequest(w)
        val count=Shield.judgeVerdicts; val peak=Shield.scoreMax
        w.created("A"); w.args("A",100,"STALE_A"); barrier(w)
        assertIgnored(count,peak)
        assertFalse(Shield.json().getString("now").contains("STALE_A"))
        w.args("B",10); barrier(w)
        assertTrue("acknowledged B may restore health normally", Shield.json().getBoolean("judgeAvailable"))
        assertEquals(count+1,Shield.judgeVerdicts)
    }

    @Test fun staleAArgumentsBeforeAnyCurrentAcknowledgementStayDegraded() {
        val w=wires[0]; establishA(w)
        speak(); waitFor("B request") { requestCount(w)==2 }
        degradeWithoutChangingCurrentRequest(w)
        val count=Shield.judgeVerdicts; val peak=Shield.scoreMax
        w.created("A"); w.args("A",100); barrier(w) // duplicate A cannot take B's acknowledgement slot
        assertIgnored(count,peak)
        w.args("B",100); barrier(w) // even B's arguments are unqualified until created(B) is observed
        assertIgnored(count,peak)
        w.created("B"); w.args("B",10); barrier(w)
        assertTrue(Shield.json().getBoolean("judgeAvailable"))
    }

    @Test fun rejectionAbandonsAmbiguousSessionAndOnlyCleanSessionVerdictRestoresHealth() {
        val old=wires[0]
        old.push(JSONObject().put("type","error").put("error",JSONObject()
            .put("code","conversation_already_has_active_response").put("event_id",old.clientId())))
        waitFor("abandoned old session") { old.shut && transport.openSessions==0 && tasks.any { it.first==RealtimeJudge.RECOVERY_BACKOFF_MS } }
        old.created("late_unknown_A"); old.args("late_unknown_A",100); old.done("late_unknown_A")
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
        assertEquals("no 500ms same-session retry",1,requestCount(old))
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        waitFor("clean second session") { wires.size==2 && wires[1].sent.isNotEmpty() }
        val fresh=wires[1]; fresh.event("session.updated")
        waitFor("fresh request") { requestCount(fresh)==1 }; barrier(fresh)
        assertFalse("socket ready is not healthy",Shield.json().getBoolean("judgeAvailable"))
        fresh.args("late_unknown_A",100); barrier(fresh)
        assertFalse(Shield.json().getBoolean("judgeAvailable"))
        fresh.created("clean_C"); fresh.args("clean_C",10); barrier(fresh)
        assertTrue(Shield.json().getBoolean("judgeAvailable"))
    }

    @Test fun closedOldEpochFramesCannotRestoreHealthAfterReconnect() {
        val old=wires[0]; establishA(old)
        old.shut=true
        waitFor("old epoch ended") { transport.openSessions==0 && tasks.any { it.first==RealtimeJudge.RECOVERY_BACKOFF_MS } }
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        waitFor("new connection") { wires.size==2 && wires[1].sent.isNotEmpty() }
        val current=wires[1]; current.event("session.updated")
        waitFor("new request") { requestCount(current)==1 }; barrier(current)
        current.created("B"); barrier(current)
        val count=Shield.judgeVerdicts; val peak=Shield.scoreMax
        // Frames/callbacks left on the CLOSED old epoch never qualify on the new one. Feed its actual fake socket,
        // not a manufactured trusted Verdict. Also feed its obsolete response ID on the new socket defensively.
        old.created("A"); old.args("A",100,"OLD_EPOCH"); old.done("A")
        current.args("A",100,"OLD_EPOCH"); barrier(current)
        assertIgnored(count,peak)
        assertFalse(Shield.json().getString("now").contains("OLD_EPOCH"))
        current.args("B",10); barrier(current)
        assertTrue(Shield.json().getBoolean("judgeAvailable"))
        assertEquals(count+1,Shield.judgeVerdicts)
    }

    @Test fun duplicateAcceptedAndRetiredIdsCannotChangeCurrentBOrFlushQueuedTurns() {
        val w=wires[0]
        w.created("A"); w.args("A",10); barrier(w)
        val first=Shield.judgeVerdicts
        w.created("A"); w.args("A",100); barrier(w)
        assertEquals("duplicate arguments are not another verdict",first,Shield.judgeVerdicts)
        w.done("A"); barrier(w)
        speak(); waitFor("B request") { requestCount(w)==2 }
        w.created("B"); barrier(w)
        speak("queued harmless turn")
        val mutations=w.sent.map { JSONObject(it) }.count { it.optString("type").startsWith("conversation.item.") }
        w.created("A"); w.args("A",100); w.done("A"); barrier(w)
        assertEquals("active",transport.requestPhase)
        assertEquals(2,requestCount(w)); assertEquals(first,Shield.judgeVerdicts)
        assertEquals(mutations,w.sent.map { JSONObject(it) }.count { it.optString("type").startsWith("conversation.item.") })
        w.args("B",10); w.done("B"); barrier(w)
        assertEquals(first+1,Shield.judgeVerdicts)
        assertEquals("queued turn gets exactly one next request after matching done",3,requestCount(w))
    }

    @Test fun matchingFailedCancelledAndIncompleteStatusesDegradeAndUnknownDoneDoesNotRelease() {
        val w=wires[0]
        for((i,status) in listOf("failed","cancelled","incomplete").withIndex()) {
            if(i>0) speak()
            waitFor("request $i") { requestCount(w)==i+1 }
            val id="status_$i"; w.created(id); barrier(w)
            w.push(JSONObject().put("type","response.done").put("response",JSONObject().put("id","other_$i").put("status",status)))
            barrier(w)
            assertEquals("unknown terminal event does not release our active response","active",transport.requestPhase)
            assertEquals(i+1,requestCount(w))
            w.args(id,80)
            w.push(JSONObject().put("type","response.done").put("response",JSONObject().put("id",id).put("status",status)))
            barrier(w)
            assertEquals("idle",transport.requestPhase)
            assertFalse("terminal $status is not a successful healthy assessment",Shield.json().getBoolean("judgeAvailable"))
            assertEquals("unavailable",Shield.judgeAvailability.id)
            assertEquals("rules",Shield.json().getString("source"))
            assertEquals(0,Shield.json().getInt("score"))
            assertEquals(i+1,requestCount(w))
        }
    }

    @Test fun callbacksCapturedOnOldEpochCannotAffectCurrentBWithEvenAMatchingId() {
        val old=wires[0]
        val epochField=RealtimeJudge::class.java.getDeclaredField("session").also { it.isAccessible=true }
        val oldEpoch=epochField.getInt(transport)
        old.shut=true
        waitFor("old epoch ended") { transport.openSessions==0 && tasks.any { it.first==RealtimeJudge.RECOVERY_BACKOFF_MS } }
        fire(RealtimeJudge.RECOVERY_BACKOFF_MS)
        waitFor("new socket") { wires.size==2 && wires[1].sent.isNotEmpty() }
        val fresh=wires[1]; fresh.event("session.updated")
        waitFor("current request") { requestCount(fresh)==1 }
        fresh.created("B"); barrier(fresh)
        assertTrue(epochField.getInt(transport)>oldEpoch)
        val parser=RealtimeJudge::class.java.getDeclaredMethod("onMessageForSession",String::class.java,Integer.TYPE).also { it.isAccessible=true }
        for(frame in listOf(
            JSONObject().put("type","response.created").put("response",JSONObject().put("id","late_A")),
            Wire.arguments("B",100,"OLD_EPOCH_CALLBACK"),
            JSONObject().put("type","response.done").put("response",JSONObject().put("id","B").put("status","completed"))))
            parser.invoke(transport,frame.toString(),oldEpoch)
        barrier(fresh)
        assertEquals("active",transport.requestPhase); assertEquals(1,requestCount(fresh))
        assertFalse(Shield.json().getBoolean("judgeAvailable")); assertEquals(0,Shield.judgeVerdicts)
        fresh.args("B",10); barrier(fresh)
        assertTrue(Shield.json().getBoolean("judgeAvailable"))
    }

    @Test fun terminalGiveUpRejectsLateCurrentAndOldFramesThroughProductionQualification() {
        var w=wires[0]
        w.created("A"); w.args("A",10); w.done("A"); barrier(w)
        speak(); waitFor("hung request") { requestCount(w)==2 }
        for (trip in 1..4) {
            w.created("active_$trip"); barrier(w)
            time.addAndGet(8_100); fire(1000)
            waitFor("closed on trip $trip") { w.shut }
            if (trip<=3) {
                waitFor("watchdog retry") { transport.openSessions==0 && tasks.any { it.first==2000L } }
                fire(2000)
                waitFor("next dial") { wires.size==trip+1 && wires.last().sent.isNotEmpty() }
                w=wires.last(); w.event("session.updated")
                waitFor("replay request") { requestCount(w)==1 }; barrier(w)
            }
        }
        drainCallbacks()
        assertEquals("gave_up",Shield.json().getString("judgeAvailability"))
        val count=Shield.judgeVerdicts; val peak=Shield.scoreMax
        // Simulate callbacks already buffered when the socket closed. Inject RAW server frames at the real event
        // dispatcher; no eligibility/session metadata is manufactured and the production adapter still qualifies them.
        val parser=RealtimeJudge::class.java.getDeclaredMethod("onMessage",String::class.java).also { it.isAccessible=true }
        for (id in listOf("A","active_4","late_new_id")) {
            parser.invoke(transport,JSONObject().put("type","response.created").put("response",JSONObject().put("id",id)).toString())
            parser.invoke(transport,Wire.arguments(id,100,"LATE_AI").toString())
            parser.invoke(transport,JSONObject().put("type","response.done").put("response",JSONObject().put("id",id)).toString())
        }
        val observer = RealtimeJudge::class.java.getDeclaredField("observer").let {
            it.isAccessible=true; it.get(transport) as java.util.concurrent.ExecutorService
        }
        if(!observer.isShutdown) observer.submit {}.get(3,TimeUnit.SECONDS)
        drainCallbacks()
        assertIgnored(count,peak)
        assertEquals("gave_up",Shield.json().getString("judgeAvailability"))
        assertFalse(Shield.json().getString("now").contains("LATE_AI"))
        assertEquals(3,Shield.judgeWatchdogResets)
    }
}
