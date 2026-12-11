package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.Realtime21Call
import com.fire17.livecalltx.stt.RealtimeTranscriber
import com.fire17.livecalltx.stt.ToolRegistry
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** v0.3.12: Realtime 2.1 through APIPlan's generic proxy, proven against a fake proxy (no network). */
class Realtime21Test {
    private val host = "apiplan.example.test"
    private val hostHash = MessageDigest.getInstance("SHA-256").digest(host.toByteArray()).joinToString("") { "%02x".format(it) }
    private val key = "SENTINEL_FAKE_KEY_9f8e7d6c5b4a"

    private class FakeProxy : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        override fun sendBinary(b: ByteArray) { throw AssertionError("Realtime 2.1 sends JSON text frames only") }
        override fun sendText(s: String) { sent += s }
        override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
        override fun shutdown() { shut = true }
        fun json() = sent.map { JSONObject(it) }
        fun types() = json().map { it.getString("type") }
    }

    private val proxies = CopyOnWriteArrayList<FakeProxy>()
    private val dials = CopyOnWriteArrayList<String>()
    private val dialer = RealtimeTranscriber.Dialer { url, _ -> dials += url; RealtimeTranscriber.Dial.Ok(FakeProxy().also { proxies += it }) }
    private val noTimers = LiveCall.Timer { _, _ -> {} }
    private val states = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<TranscriptEvent>()
    private val made = CopyOnWriteArrayList<Realtime21Call>()
    @Volatile private var replies = false

    @Before fun setUp() { DiagStore.reset(); CallScreenState.clear() }
    @After fun clean() { made.forEach { it.cancel() }; DiagStore.reset(); CallScreenState.clear() }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    private fun call(side: Int = PcmFrames.SIDE_ME, tools: ToolRegistry = ToolRegistry.NONE, instructions: String = "תמלל בלבד") =
        Realtime21Call(side, ApiPlanRoute.realtime21Url(host), key, { events += it }, { states += it }, {}, dialer, instructions,
            { replies }, tools, noTimers, gate = { true }).also { made += it }

    private fun proxy(i: Int = 0): FakeProxy { waitFor("proxy $i") { proxies.size > i && proxies[i].sent.isNotEmpty() }; return proxies[i] }

    @Test fun sessionUpdateShape() {
        call(instructions = "  תאר מה קורה  ").start()
        val p = proxy()
        assertEquals("wss://$host/v1/realtime?model=gpt-realtime-2.1", dials.single())
        val u = p.json().first()
        assertEquals("session.update", u.getString("type"))
        val s = u.getJSONObject("session")
        assertEquals("realtime", s.getString("type"))
        assertEquals("[\"text\"]", s.getJSONArray("output_modalities").toString())
        assertEquals("תאר מה קורה", s.getString("instructions"))
        val audio = s.getJSONObject("audio")
        assertFalse("nothing ever plays into the call", audio.has("output"))
        val input = audio.getJSONObject("input")
        assertEquals(24_000, input.getJSONObject("format").getInt("rate")); assertEquals("audio/pcm", input.getJSONObject("format").getString("type"))
        assertEquals("gpt-4o-transcribe", input.getJSONObject("transcription").getString("model"))
        assertEquals("he", input.getJSONObject("transcription").getString("language"))
        val td = input.getJSONObject("turn_detection")
        assertEquals("server_vad", td.getString("type")); assertFalse(td.getBoolean("create_response")); assertFalse(td.getBoolean("interrupt_response"))
        assertEquals("minimal", s.getJSONObject("reasoning").getString("effort"))
        assertFalse("zero tools ship -> no tools field", s.has("tools"))
    }

    @Test fun audioIsBase64Pcm16At24k_andRepliesSwitchResendsTheSession() {
        val c = call(); c.start(); val p = proxy()
        c.append(ShortArray(320) { 1000 })                                     // 20 ms at 16 kHz
        waitFor("append") { p.types().contains("input_audio_buffer.append") }
        val a = p.json().first { it.getString("type") == "input_audio_buffer.append" }
        val bytes = Base64.getDecoder().decode(a.getString("audio"))
        assertTrue("~480 samples at 24 kHz", bytes.size / 2 in 470..482)
        assertFalse(a.toString().contains(key))
        p.inbox += """{"type":"session.updated","session":{}}"""
        waitFor("ready") { states.contains(LiveCall.READY) }
        replies = true
        c.append(ShortArray(320))
        waitFor("resent") { p.json().count { it.getString("type") == "session.update" } == 2 }
        val again = p.json().last { it.getString("type") == "session.update" }
        assertTrue(again.getJSONObject("session").getJSONObject("audio").getJSONObject("input").getJSONObject("turn_detection").getBoolean("create_response"))
        c.cancel()
    }

    @Test fun perSideFold_deltaAppends_completedReplaces() {
        val c = call(PcmFrames.SIDE_FAR); c.start(); val p = proxy()
        p.inbox += """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i1","delta":"שלום "}"""
        p.inbox += """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i1","delta":"לך"}"""
        p.inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i1","transcript":"שלום לך!"}"""
        waitFor("events") { events.size == 3 }
        val t = events.map { it as TranscriptEvent.Turn }
        assertEquals(listOf("שלום ", "שלום לך", "שלום לך!"), t.map { it.text })
        assertEquals(listOf(false, false, true), t.map { it.final })
        assertEquals(setOf("i1"), t.map { it.itemId }.toSet())
        c.cancel()
    }

    @Test fun repliesAreSeparateEvents_shownOnlyWhenOn() {
        lateinit var core: CallSessionCore
        core = CallSessionCore({ true }, { "" }, { replies }, { "" }, { "Realtime 2.1" }, { "realtime21" }) {
            lateinit var lt: LiveTranscription
            lt = LiveTranscription(gate = { true }) { side, onEvent, onEnd ->
                Realtime21Call(side, ApiPlanRoute.realtime21Url(host), key, onEvent, { st -> core.liveState(lt, side, st) }, onEnd,
                    dialer, "x", { replies }, ToolRegistry.NONE, noTimers, gate = { true },
                    waitTurn = if (side == 0) null else lt.liveTurn, releaseTurn = if (side == 0) lt.liveTurn else null)
            }
            lt
        }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertEquals("Realtime 2.1", JSONObject(CallScreenState.snapshot(gateOn = true)).getString("engine"))
        waitFor("two sockets") { proxies.size == 2 && proxies.all { it.sent.isNotEmpty() } }
        val far = proxies[1]
        far.inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"f1","transcript":"מה שלומך היום"}"""
        far.inbox += """{"type":"response.output_text.delta","item_id":"r1","delta":"SENTINEL_REPLY "}"""
        far.inbox += """{"type":"response.output_text.done","item_id":"r1","text":"SENTINEL_REPLY done"}"""
        waitFor("far words") { CallScreenState.turnCount() == 1 }
        Thread.sleep(150)
        assertFalse(CallScreenState.snapshot(gateOn = true).contains("SENTINEL_REPLY"))       // replies OFF
        replies = true
        far.inbox += """{"type":"response.output_text.done","item_id":"r2","text":"תשובה גלויה"}"""
        waitFor("reply shown") { CallScreenState.snapshot(gateOn = true).contains("תשובה גלויה") }
        val chat = JSONObject(CallScreenState.snapshot(gateOn = true)).getJSONArray("chat")
        val reply = (0 until chat.length()).map { chat.getJSONObject(it) }.first { it.getString("text") == "תשובה גלויה" }
        assertEquals("live", reply.getString("speaker"))                                       // never me / far
        val v = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("REALTIME21", v.getString("live_far_engine")); assertEquals("REALTIME21", v.getString("live_me_engine"))
        assertTrue(v.getInt("live_far_reply_deltas") >= 2)
        assertEquals(1, v.getJSONObject("live_far_types").getInt("input_done"))
        assertFalse(v.toString().contains("SENTINEL")); assertFalse(v.toString().contains("שלומך"))
        core.callEnded()
    }

    @Test fun toolRoundTrip_andUnknownTool() {
        val echo = ToolRegistry(mapOf("echo" to ToolRegistry.Tool("echo back", JSONObject().put("type", "object")) { a -> JSONObject().put("said", a.optString("x")) }))
        val c = call(tools = echo); c.start(); val p = proxy()
        val s = p.json().first().getJSONObject("session")
        assertEquals("echo", s.getJSONArray("tools").getJSONObject(0).getString("name")); assertEquals("auto", s.getString("tool_choice"))
        p.inbox += """{"type":"response.function_call_arguments.done","call_id":"c1","name":"echo","arguments":"{\"x\":\"hi\"}"}"""
        waitFor("tool reply") { p.types().contains("response.create") }
        val out = p.json().first { it.getString("type") == "conversation.item.create" }.getJSONObject("item")
        assertEquals("function_call_output", out.getString("type")); assertEquals("c1", out.getString("call_id"))
        assertEquals("hi", JSONObject(out.getString("output")).getString("said"))
        p.inbox += """{"type":"response.function_call_arguments.done","call_id":"c2","name":"nope","arguments":"{}"}"""
        waitFor("unknown") { p.json().count { it.getString("type") == "conversation.item.create" } == 2 }
        val unk = p.json().last { it.getString("type") == "conversation.item.create" }.getJSONObject("item")
        assertEquals("unknown_tool", JSONObject(unk.getString("output")).getString("error"))
        assertEquals("{\"error\":\"unknown_tool\"}", ToolRegistry.NONE.call("anything", "{}"))
        c.cancel()
    }

    @Test fun imageFrame() {
        val c = call(); c.start(); val p = proxy()
        assertTrue(c.sendImage(byteArrayOf(1, 2, 3), "image/jpeg"))
        assertFalse(c.sendImage(byteArrayOf(1), "text/plain"))
        val m = p.json().first { it.getString("type") == "conversation.item.create" }.getJSONObject("item")
        assertEquals("message", m.getString("type")); assertEquals("user", m.getString("role"))
        val part = m.getJSONArray("content").getJSONObject(0)
        assertEquals("input_image", part.getString("type"))
        assertEquals("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)), part.getString("image_url"))
        c.cancel()
    }

    @Test fun errorIsAFixedLabel_andRouteAllowsOnlyTheRealtime21Url() {
        val c = call(); c.start(); val p = proxy()
        p.inbox += """{"type":"error","error":{"code":"invalid_value","message":"SENTINEL server text"}}"""
        waitFor("label") { states.contains(LiveCall.WARN + "RT_INVALID_VALUE") }
        assertTrue(states.none { it.contains("SENTINEL") })
        c.cancel()
        val ok = "wss://$host/v1/realtime?model=gpt-realtime-2.1"
        assertTrue(ApiPlanRoute.allowsRealtime21For(ok, hostHash))
        listOf(ok.replace("wss://", "ws://"), ok.replace("2.1", "2"), "$ok&x=1", ok.replace("/v1/realtime", "/v1/realtime/x"),
            ok.replace("apiplan.", "evil."), ok.replace(".test/", ".test:8443/"), "$ok#f", ok.replace("wss://", "wss://u@"))
            .forEach { assertFalse(it, ApiPlanRoute.allowsRealtime21For(it, hostHash)) }
        assertFalse(ApiPlanRoute.allowsRealtime21(ok))                                          // the real pin refuses the test host
        assertTrue(ApiPlanRoute.realtime21.dial(ok, "fixture") is RealtimeTranscriber.Dial.Failed)
    }
}
