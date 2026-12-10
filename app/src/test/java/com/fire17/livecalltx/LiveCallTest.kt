package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.call.ModelChoice
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.EngineStatus
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LivePcmFeed
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.RealtimeTranscriber
import com.fire17.livecalltx.stt.SpeechGuard
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * v0.3.5: Live 1.1 over WebRTC (notes/PHONE-LIVE-1.1-PROTOCOL.md), proven with fakes for HTTP, the sideband WebSocket
 * and the RTCPeerConnection. No network, no WebRTC native code.
 */
class LiveCallTest {
    private val host = "apiplan.example.test"
    private val hostHash = MessageDigest.getInstance("SHA-256").digest(host.toByteArray()).joinToString("") { "%02x".format(it) }
    private val key = "SENTINEL_FAKE_KEY_9f8e7d6c5b4a"
    private val sdpOffer = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\nSENTINEL_OFFER_SDP\r\n"
    private val sdpAnswer = "v=0\r\no=- 3 4 IN IP4 127.0.0.1\r\nSENTINEL_ANSWER_SDP\r\n"
    private val clc = "clc_SENTINELHANDLE42"

    /** Every timer fires only when the test says so. */
    private class Timers : LiveCall.Timer {
        class T(val ms: Long, val task: () -> Unit) { @Volatile var cancelled = false }
        val all = CopyOnWriteArrayList<T>()
        override fun after(ms: Long, task: () -> Unit): () -> Unit { val t = T(ms, task); all += t; return { t.cancelled = true } }
        fun fire(ms: Long) = all.filter { it.ms == ms && !it.cancelled }.forEach { it.task() }
    }

    private class Post(val url: String, val key: String, val contentType: String?, val headers: Map<String, String>, val body: String)
    private inner class FakeHttp(var status: Int = 201, var location: String? = "/v1/live/calls/$clc") : LiveCall.Http {
        val posts = CopyOnWriteArrayList<Post>()
        override fun post(url: String, key: String, contentType: String?, headers: Map<String, String>, body: ByteArray): LiveCall.Resp {
            posts += Post(url, key, contentType, headers, String(body))
            return if (url.endsWith("/hangup")) LiveCall.Resp(200, "{\"status\":\"ended\"}", null)
            else LiveCall.Resp(status, if (status == 201) sdpAnswer else "{\"error\":{}}", location)
        }
        val hangups get() = posts.count { it.url.endsWith("/hangup") }
    }

    private class FakeWs : RealtimeTranscriber.Conn {
        val sent = CopyOnWriteArrayList<String>()
        val inbox = LinkedBlockingQueue<String>()
        @Volatile var shut = false
        override fun sendBinary(b: ByteArray) { throw AssertionError("Live never sends audio on the sideband") }
        override fun sendText(s: String) { sent += s }
        override fun read(): String? { while (!shut) { inbox.poll(10, TimeUnit.MILLISECONDS)?.let { return it } }; return null }
        override fun shutdown() { shut = true }
    }

    private inner class FakeSideband(var refuse: Int? = null) : RealtimeTranscriber.Dialer {
        val dials = CopyOnWriteArrayList<String>()
        val conns = CopyOnWriteArrayList<FakeWs>()
        override fun dial(url: String, key: String): RealtimeTranscriber.Dial {
            dials += url
            refuse?.let { return RealtimeTranscriber.Dial.Refused(it) }
            return RealtimeTranscriber.Dial.Ok(FakeWs().also { conns += it })
        }
    }

    private class FakeRtc(val side: Int, val listener: LiveCall.Rtc.Listener) : LiveCall.Rtc {
        val pushed = AtomicInteger(); @Volatile var answered: String? = null; @Volatile var closed = false
        var offerSdp: String? = null
        override fun offer() = offerSdp
        override fun answer(sdp: String): Boolean { answered = sdp; return true }
        override fun push(samples16k: ShortArray) { pushed.addAndGet(samples16k.size) }
        override fun close() { closed = true }
    }

    private lateinit var http: FakeHttp
    private lateinit var sideband: FakeSideband
    private lateinit var timers: Timers
    private val rtcs = CopyOnWriteArrayList<FakeRtc>()
    private val states = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<Pair<Int, com.fire17.livecalltx.stt.TranscriptEvent>>()

    @Before fun setUp() {
        http = FakeHttp(); sideband = FakeSideband(); timers = Timers()
        ModelChoice.resetForTests(); DiagStore.reset(); CallScreenState.clear()
    }
    private val made = CopyOnWriteArrayList<LiveCall>()
    private val cores = CopyOnWriteArrayList<CallSessionCore>()
    @After fun clean() {
        made.forEach { it.cancel() }; cores.forEach { it.stopped() }
        ModelChoice.resetForTests(); DiagStore.reset(); CallScreenState.clear(); TranscriberWiring.sink = null
    }

    private val rtcFactory = LiveCall.Rtc.Factory { side, l -> FakeRtc(side, l).also { it.offerSdp = sdpOffer; rtcs += it } }

    private fun call(side: Int = PcmFrames.SIDE_ME, onState: (String) -> Unit = { states += it }, onEnd: () -> Unit = {}) =
        LiveCall(side, host, key, { e -> events += side to e }, onState, onEnd, rtcFactory, http, sideband,
            { u, p -> ApiPlanRoute.allowsLiveFor(u, hostHash, p) }, timers, gate = { true }).also { made += it }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    private fun ws(i: Int = 0): FakeWs { waitFor("sideband $i") { sideband.conns.size > i && sideband.conns[i].sent.isNotEmpty() }; return sideband.conns[i] }

    // ---------------- 1. the POST ----------------

    @Test fun postShapeAndSessionHeader() {
        call().start()
        ws()
        val p = http.posts.first()
        assertEquals("https://$host/v1/live/calls", p.url)
        assertEquals(key, p.key)                               // Bearer: the same stored key
        assertEquals("application/sdp", p.contentType)
        assertEquals(sdpOffer, p.body)                         // the SDP offer, starting with v=0
        assertEquals(setOf(LiveCall.SESSION_HEADER), p.headers.keys)
        val raw = p.headers.getValue(LiveCall.SESSION_HEADER)
        assertTrue("one ASCII line", raw.all { it.code in 0x20..0x7E })
        val h = JSONObject(raw)
        assertEquals(setOf("model", "instructions", "audio", "delegation", "voice_session_id"), h.keys().asSequence().toSet())
        assertEquals("gpt-live-1.1", h.getString("model"))
        assertEquals("alloy", h.getJSONObject("audio").getJSONObject("output").getString("voice"))
        assertEquals("client", h.getJSONObject("delegation").getString("type"))
        assertTrue(Regex("^[A-Za-z0-9_-]{1,128}$").matches(h.getString("voice_session_id")))
        assertEquals(LiveCall.INSTRUCTIONS, h.getString("instructions"))
        assertTrue(LiveCall.INSTRUCTIONS.contains("לעולם אל תדבר"))
        assertTrue(h.getString("instructions").length <= 24_000)
        // A fresh voice_session_id every session.
        assertNotEquals(LiveCall.newSessionId(), LiveCall.newSessionId())
    }

    // ---------------- 2 + 3. sideband right after the 201, then the exact session.update ----------------

    @Test fun sidebandOpensRightAfterThe201AndSendsTheExactUpdate() {
        call().start()
        val w = ws()
        assertEquals(listOf("wss://$host/v1/live/calls/$clc/sideband"), sideband.dials)
        assertEquals(1, http.posts.size)                       // nothing between the 201 and the sideband
        assertEquals(sdpAnswer, rtcs[0].answered)              // the answer was applied to our peer
        assertEquals(listOf(LiveCall.SESSION_UPDATE), w.sent)
        assertEquals("""{"type":"session.update","session":{"type":"realtime","output_modalities":["text"],""" +
            """"audio":{"input":{"transcription":{"model":"gpt-4o-transcribe","language":"he"},""" +
            """"turn_detection":{"type":"semantic_vad","eagerness":"low","create_response":false,"interrupt_response":false}}}}}""",
            LiveCall.SESSION_UPDATE)
        // The sideband must come within 30 s: its watchdog was armed; firing it now (sideband attached) does nothing.
        timers.fire(LiveCall.SIDEBAND_MS); assertTrue(states.none { it.startsWith("socket_error") })
    }

    @Test fun absoluteLocationOnOurHostIsAccepted_otherHostsAreNot() {
        http.location = "https://$host/v1/live/calls/$clc"
        call().start(); ws()
        assertEquals("wss://$host/v1/live/calls/$clc/sideband", sideband.dials.single())
        val bad = FakeHttp(location = "https://evil.example/v1/live/calls/$clc")
        http = bad; sideband = FakeSideband(); states.clear()
        call().start()
        waitFor("refused") { states.contains("socket_error:BAD_ANSWER") }
        assertTrue(sideband.dials.isEmpty())
    }

    // ---------------- 4. transcripts ----------------

    @Test fun transcriptsFromBothChannelsAreDedupedByItemId() {
        call().start()
        val w = ws()
        w.inbox += """{"type":"conversation.item.input_audio_transcription.delta","item_id":"it1","delta":"שלום "}"""
        waitFor("delta") { events.size == 1 }
        // The same item's delta on the data channel is a duplicate: dropped.
        rtcs[0].listener.onChannelText("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"it1","delta":"שלום "}""")
        w.inbox += """{"type":"conversation.item.input_audio_transcription.delta","item_id":"it1","delta":"עולם"}"""
        waitFor("delta 2") { events.size == 2 }
        w.inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"it1","transcript":"שלום עולם"}"""
        waitFor("final") { events.size == 3 }
        rtcs[0].listener.onChannelText("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"it1","transcript":"שלום עולם"}""")
        // A new item that only the data channel carries still arrives.
        rtcs[0].listener.onChannelText("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"it2","transcript":"מה שלומך"}""")
        waitFor("dc final") { events.size == 4 }
        Thread.sleep(50)
        val turns = events.map { it.second as com.fire17.livecalltx.stt.TranscriptEvent.Turn }
        assertEquals(listOf("שלום ", "שלום עולם", "שלום עולם", "מה שלומך"), turns.map { it.text })
        assertEquals(listOf(false, false, true, true), turns.map { it.final })
        assertEquals(listOf("it1", "it1", "it1", "it2"), turns.map { it.itemId })
    }

    @Test fun transcriptsLandInTheSameChatBubbles() {
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands") { sideband.conns.size == 2 && sideband.conns.all { it.sent.isNotEmpty() } }
        val byUrl = sideband.conns
        byUrl[0].inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"a","transcript":"שלום מה נשמע"}"""
        byUrl[1].inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"b","transcript":"הכל טוב תודה"}"""
        waitFor("two bubbles") { CallScreenState.turnCount() == 2 }
        val chat = JSONObject(CallScreenState.snapshot(gateOn = true)).getJSONArray("chat")
        assertEquals(setOf("שלום מה נשמע", "הכל טוב תודה"), (0 until 2).map { chat.getJSONObject(it).getString("text") }.toSet())
        assertEquals(setOf("me", "them"), (0 until 2).map { chat.getJSONObject(it).getString("speaker") }.toSet())
        core.callEnded()
    }

    // ---------------- 5. the chip ----------------

    @Test fun chipShowsLiveOnlyAfterBothSidesConnectedAndUpdated() {
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        fun engine() = JSONObject(CallScreenState.snapshot(gateOn = true)).getString("engine")
        assertEquals("Realtime", engine())
        assertEquals(EngineStatus.LIVE_CONNECTING, JSONObject(CallScreenState.snapshot(gateOn = true)).getString("engineLine"))
        waitFor("both sidebands") { sideband.conns.size == 2 && sideband.conns.all { it.sent.isNotEmpty() } }
        rtcs.forEach { it.listener.onConnected() }
        assertEquals("Realtime", engine())                     // connected, but no session.updated yet
        sideband.conns[0].inbox += """{"type":"session.updated","session":{}}"""
        Thread.sleep(80)
        assertEquals("Realtime", engine())                     // only ONE side confirmed
        sideband.conns[1].inbox += """{"type":"session.updated","session":{}}"""
        waitFor("Live chip") { engine() == EngineStatus.LIVE_CHIP }
        assertEquals("Live 1.1 (ניסיוני)", engine())
        val viz = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("LIVE", viz.getString("engine_active")); assertTrue(viz.getBoolean("live_updated")); assertEquals(201, viz.getInt("live_http_status"))
        // Audio reaches WebRTC only now, each side its own.
        TranscriberWiring.sink!!(PcmFrames.SIDE_ME, ShortArray(160) { 1 })
        TranscriberWiring.sink!!(PcmFrames.SIDE_FAR, ShortArray(320) { 2 })
        assertEquals(setOf(160, 320), rtcs.map { it.pushed.get() }.toSet())
        core.callEnded()
        assertEquals("HUNG_UP", LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer").getString("live_end_reason"))
        waitFor("hangups") { http.hangups == 2 }
    }

    @Test fun noAudioBeforeSessionUpdated() {
        val c = call(); c.start(); ws()
        c.append(ShortArray(160)); assertEquals(0, rtcs[0].pushed.get())
        sideband.conns[0].inbox += """{"type":"session.updated"}"""
        waitFor("updated") { states.contains(LiveCall.UPDATED) }
        c.append(ShortArray(160)); assertEquals(160, rtcs[0].pushed.get())
        c.cancel()
    }

    // ---------------- 6. the cost guard: every path hangs up BOTH and never retries ----------------

    private fun liveCore(): CallSessionCore {
        ModelChoice.pick(ModelChoice.LIVE)
        lateinit var core: CallSessionCore
        core = CallSessionCore({ ModelChoice.current() == ModelChoice.LIVE }) {
            lateinit var lt: LiveTranscription
            lt = LiveTranscription(gate = { true }) { side, onEvent, onEnd ->
                if (lt.wantLive) LiveCall(side, host, key, onEvent, { st -> core.liveState(lt, side, st) }, onEnd, rtcFactory, http, sideband,
                    { u, p -> ApiPlanRoute.allowsLiveFor(u, hostHash, p) }, timers, gate = { true })
                else null // Realtime: no socket in this JVM test (a null factory = nothing opens)
            }
            lt
        }
        cores += core
        return core
    }

    private fun tripAndCheck(reason: String, line: String, trip: (CallSessionCore) -> Unit) {
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands") { sideband.conns.size == 2 && sideband.conns.all { it.sent.isNotEmpty() } }
        val posts = http.posts.count { it.url.endsWith("/v1/live/calls") }
        assertEquals(2, posts)
        trip(core)
        waitFor("both hung up ($reason)") { http.hangups == 2 && rtcs.all { it.closed } && sideband.conns.all { it.shut } }
        assertFalse(core.transcription!!.wantLive)                // Realtime for the rest of this call
        assertEquals(ModelChoice.REALTIME, ModelChoice.current())
        val snap = JSONObject(CallScreenState.snapshot(gateOn = true))
        assertEquals("Realtime", snap.getString("engine")); assertEquals(line, snap.getString("engineLine"))
        val viz = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals(reason, viz.getString("live_end_reason")); assertEquals("REALTIME", viz.getString("engine_active"))
        // Never a retry: the person tapping Live again in THIS call does not reopen it, and nothing else is ever posted.
        ModelChoice.pick(ModelChoice.LIVE); core.engineChanged()
        timers.all.forEach { if (!it.cancelled) it.task() }
        Thread.sleep(100)
        assertEquals(posts, http.posts.count { it.url.endsWith("/v1/live/calls") })
        assertEquals(2, sideband.dials.size)
        assertFalse(core.transcription!!.wantLive)
        core.callEnded()
    }

    @Test fun guardSpokenOutputEventHangsUpBoth() = tripAndCheck("GUARD_SPOKE", EngineStatus.LIVE_SPOKE) {
        sideband.conns[1].inbox += """{"type":"response.output_audio.delta","delta":"AAAA"}"""
    }

    @Test fun guardResponseCarryingAudioHangsUpBoth() = tripAndCheck("GUARD_SPOKE", EngineStatus.LIVE_SPOKE) {
        rtcs[0].listener.onChannelText("""{"type":"response.created","response":{"output_modalities":["audio"]}}""")
    }

    @Test fun guardRemoteTrackEnergyHangsUpBoth() = tripAndCheck("GUARD_SPOKE", EngineStatus.LIVE_SPOKE) {
        rtcs[1].listener.onRemoteSpeech()
    }

    @Test fun guardNoSessionUpdatedIn5sHangsUpBoth() = tripAndCheck("GUARD_NO_UPDATE", EngineStatus.LIVE_UNAVAILABLE) {
        timers.fire(LiveCall.UPDATE_MS)
    }

    @Test fun guardRefusedUpdateHangsUpBoth() = tripAndCheck("GUARD_NO_UPDATE", EngineStatus.LIVE_UNAVAILABLE) {
        sideband.conns[0].inbox += """{"type":"error","error":{"message":"SENTINEL server text"}}"""
    }

    @Test fun guardFiveMinuteCapHangsUpBoth() = tripAndCheck("GUARD_CAP", EngineStatus.LIVE_CAP) {
        assertEquals(LiveCall.CAP_MS, 300_000L)
        timers.fire(LiveCall.CAP_MS)
    }

    @Test fun iceFailureHangsUpBoth() = tripAndCheck("ICE_FAILED", EngineStatus.LIVE_UNAVAILABLE) {
        rtcs[0].listener.onFailed()
    }

    @Test fun httpRefusalFallsBackWithoutRetry() {
        http.status = 429
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("fallback") { !core.transcription!!.wantLive }
        waitFor("peers closed") { rtcs.isNotEmpty() && rtcs.all { it.closed } }
        Thread.sleep(100)
        // Each side tried at most once (the other may be stopped before it posts), never again.
        assertTrue(http.posts.count { it.url.endsWith("/v1/live/calls") } in 1..2)
        assertEquals(0, http.hangups)                                           // no call handle: nothing to hang up
        assertTrue(sideband.dials.isEmpty())
        val viz = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("HTTP_429", viz.getString("live_end_reason")); assertEquals(429, viz.getInt("live_http_status"))
        assertFalse(viz.getBoolean("live_updated"))
        assertEquals(EngineStatus.LIVE_UNAVAILABLE, JSONObject(CallScreenState.snapshot(gateOn = true)).getString("engineLine"))
        core.callEnded()
    }

    @Test fun sidebandRefusedOrLateHangsUp() {
        sideband.refuse = 409
        val c = call(); c.start()
        waitFor("refused") { states.contains("socket_error:HTTP_409") }
        waitFor("hangup") { http.hangups == 1 && rtcs[0].closed }
        // And a sideband that never attaches within 30 s.
        val stuck = object : RealtimeTranscriber.Dialer {
            override fun dial(url: String, key: String): RealtimeTranscriber.Dial { Thread.sleep(300); return RealtimeTranscriber.Dial.Failed }
        }
        states.clear(); http = FakeHttp()
        LiveCall(PcmFrames.SIDE_FAR, host, key, {}, { states += it }, {}, rtcFactory, http, stuck,
            { u, p -> ApiPlanRoute.allowsLiveFor(u, hostHash, p) }, timers, gate = { true }).also { made += it }.start()
        waitFor("sideband watchdog armed") { timers.all.any { it.ms == LiveCall.SIDEBAND_MS && !it.cancelled } }
        timers.fire(LiveCall.SIDEBAND_MS)
        assertTrue(states.contains("socket_error:SIDEBAND_TIMEOUT"))
        waitFor("hangup 2") { http.hangups == 1 }
    }

    @Test fun nextCallStartsRealtimeAfterALiveCall() {
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertTrue(core.transcription!!.wantLive)
        core.callEnded()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertFalse(core.transcription!!.wantLive)
        core.callEnded()
    }

    // ---------------- 7. the route ----------------

    @Test fun routeAllowsOnlyTheThreeLivePathsOnThePinnedHost() {
        val calls = "https://$host/v1/live/calls"
        val sb = "wss://$host/v1/live/calls/$clc/sideband"
        val hang = "https://$host/v1/live/calls/$clc/hangup"
        assertTrue(ApiPlanRoute.allowsLiveFor(calls, hostHash, ApiPlanRoute.LivePath.CALLS))
        assertTrue(ApiPlanRoute.allowsLiveFor(sb, hostHash, ApiPlanRoute.LivePath.SIDEBAND))
        assertTrue(ApiPlanRoute.allowsLiveFor(hang, hostHash, ApiPlanRoute.LivePath.HANGUP))
        assertTrue(ApiPlanRoute.allowsLiveFor(calls.replace(".test/", ".test:443/"), hostHash, ApiPlanRoute.LivePath.CALLS))
        val refused = listOf(
            calls to ApiPlanRoute.LivePath.SIDEBAND, sb to ApiPlanRoute.LivePath.CALLS, hang to ApiPlanRoute.LivePath.SIDEBAND,
            calls.replace("https://", "http://") to ApiPlanRoute.LivePath.CALLS,
            sb.replace("wss://", "ws://") to ApiPlanRoute.LivePath.SIDEBAND,
            sb.replace("wss://", "https://") to ApiPlanRoute.LivePath.SIDEBAND,
            calls.replace("apiplan.", "evil.") to ApiPlanRoute.LivePath.CALLS,
            calls.replace(".test/", ".test:8443/") to ApiPlanRoute.LivePath.CALLS,
            "$calls?x=1" to ApiPlanRoute.LivePath.CALLS, "$calls#f" to ApiPlanRoute.LivePath.CALLS,
            calls.replace("https://", "https://user@") to ApiPlanRoute.LivePath.CALLS,
            "$calls/" to ApiPlanRoute.LivePath.CALLS, "$calls/clc_x" to ApiPlanRoute.LivePath.CALLS,
            "https://$host/v1/live/calls/clc_/hangup" to ApiPlanRoute.LivePath.HANGUP,
            "https://$host/v1/live/calls/clc_a/b/hangup" to ApiPlanRoute.LivePath.HANGUP,
            "https://$host/v1/live/calls/xyz/hangup" to ApiPlanRoute.LivePath.HANGUP,
            "https://$host/v1/live/calls/clc_a/../hangup" to ApiPlanRoute.LivePath.HANGUP,
            "wss://$host/v1/live/calls/clc_a/sideband/x" to ApiPlanRoute.LivePath.SIDEBAND,
            "https://$host/v1/audio/transcriptions/live" to ApiPlanRoute.LivePath.CALLS,
            "not a url" to ApiPlanRoute.LivePath.CALLS,
        )
        refused.forEach { (u, p) -> assertFalse("$u as $p", ApiPlanRoute.allowsLiveFor(u, hostHash, p)) }
        // The real pin refuses the test host, before any network.
        assertFalse(ApiPlanRoute.allowsLive(calls, ApiPlanRoute.LivePath.CALLS))
        assertTrue(ApiPlanRoute.dialLive(sb, "fixture-not-a-real-key") is RealtimeTranscriber.Dial.Failed)
        assertEquals(0, com.fire17.livecalltx.stt.LiveHttp.post(calls, "fixture-not-a-real-key", "application/sdp", emptyMap(), ByteArray(0)).status)
        // The Realtime route is unchanged and still refuses the Live paths.
        assertFalse(ApiPlanRoute.allowsFor(sb, hostHash))
    }

    @Test fun aRefusedRouteNeverPostsOrDials() {
        val c = LiveCall(PcmFrames.SIDE_ME, host, key, {}, { states += it }, {}, rtcFactory, http, sideband,
            { _, _ -> false }, timers, gate = { true }).also { made += it }
        c.start()
        waitFor("refused") { states.contains("socket_error:ROUTE_REFUSED") }
        assertTrue(http.posts.isEmpty()); assertTrue(sideband.dials.isEmpty())
    }

    // ---------------- 8. nothing secret in DiagStore or replies ----------------

    @Test fun noKeySdpHandleOrTextInDiagOrReplies() {
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands") { sideband.conns.size == 2 && sideband.conns.all { it.sent.isNotEmpty() } }
        sideband.conns[0].inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"x","transcript":"SENTINEL TRANSCRIPT words"}"""
        sideband.conns[0].inbox += """{"type":"error","error":{"message":"SENTINEL server message"}}"""
        waitFor("fallback") { !core.transcription!!.wantLive }
        val reply = LinkStatus.recent(DiagStore.snapshot()).toString()
        listOf(key, "SENTINEL", clc, "clc_", sdpOffer, "v=0", host, "TRANSCRIPT").forEach { assertFalse("leaks $it", reply.contains(it)) }
        assertTrue(states.none { it.contains("SENTINEL") || it.contains("clc_") })
        val viz = JSONObject(reply).getJSONObject("visualizer")
        assertTrue(viz.has("live_end_reason")); assertTrue(viz.has("live_http_status")); assertTrue(viz.has("live_updated"))
        core.callEnded()
        // Nothing in the Live sources logs, prints or persists.
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        listOf("stt/LiveCall.kt", "stt/LiveHttp.kt", "stt/LiveAudio.kt", "stt/WebRtcPeer.kt").forEach { f ->
            val s = File(main, f).readText()
            listOf("android.util.Log", "Log.d(", "Log.e(", "println", "SharedPreferences", "FileOutputStream", "openFileOutput", "File(", "DiagStore")
                .forEach { w -> assertFalse("$f has $w", s.contains(w)) }
        }
        assertTrue(File(main, "stt/WebRtcPeer.kt").readText().contains("Logging.Severity.LS_NONE"))
        assertEquals("LiveCall([redacted])", call().toString())
    }

    // ---------------- audio injection and the energy guard (pure JVM) ----------------

    @Test fun pcmFeedFillsTenMsBuffersFromTheSideAndPadsSilence() {
        var now = 0L
        val feed = LivePcmFeed(nanos = { now }, sleep = { now += it })
        feed.push(ShortArray(100) { (it + 1).toShort() })
        val buf = ByteBuffer.allocateDirect(320) // 10 ms of 16 kHz mono PCM16
        feed.fill(buf, 1)
        val b = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1, b.getShort(0).toInt()); assertEquals(100, b.getShort(198).toInt()); assertEquals(0, b.getShort(200).toInt())
        feed.fill(buf, 1)
        assertEquals(LivePcmFeed.TICK_NS, now)                // paced: one 10 ms slot per buffer
        feed.push(ShortArray(LivePcmFeed.CAPACITY + 50) { 7 })
        assertEquals(LivePcmFeed.CAPACITY, feed.buffered)     // bounded, oldest dropped
        val stereo = ByteBuffer.allocateDirect(640); feed.fill(stereo, 2)
        val s = stereo.duplicate().order(ByteOrder.LITTLE_ENDIAN); assertEquals(7, s.getShort(0).toInt()); assertEquals(7, s.getShort(2).toInt())
    }

    @Test fun speechGuardTripsOnSustainedRemoteEnergyOnly() {
        val g = SpeechGuard()
        fun block(amp: Int): ByteBuffer = ByteBuffer.allocate(960).order(ByteOrder.LITTLE_ENDIAN).also { b -> repeat(480) { b.putShort(if (it % 2 == 0) amp.toShort() else (-amp).toShort()) }; b.flip() }
        repeat(50) { assertFalse(g.feed(block(0), 16, 48_000, 1, 480)) }          // silence: never
        repeat(19) { assertFalse(g.feed(block(3000), 16, 48_000, 1, 480)) }       // 190 ms of speech: not yet
        assertFalse(g.feed(block(0), 16, 48_000, 1, 480))                          // a gap resets
        repeat(19) { assertFalse(g.feed(block(3000), 16, 48_000, 1, 480)) }
        assertTrue(g.feed(block(3000), 16, 48_000, 1, 480))                        // 200 ms: trips, once
        assertFalse(g.feed(block(3000), 16, 48_000, 1, 480)); assertTrue(g.tripped)
    }

    @Test fun spokenOutputDetection() {
        fun spoke(j: String) = JSONObject(j).let { LiveCall.spoke(it.optString("type"), it) }
        assertTrue(spoke("""{"type":"response.output_audio.delta"}"""))
        assertTrue(spoke("""{"type":"response.output_audio_transcript.delta"}"""))
        assertTrue(spoke("""{"type":"response.audio.delta"}"""))
        assertTrue(spoke("""{"type":"output_audio_buffer.started"}"""))
        assertTrue(spoke("""{"type":"response.done","response":{"output":[{"content":[{"type":"output_audio"}]}]}}"""))
        assertTrue(spoke("""{"type":"response.created","response":{"modalities":["text","audio"]}}"""))
        assertFalse(spoke("""{"type":"response.done","response":{"output_modalities":["text"]}}"""))
        assertFalse(spoke("""{"type":"session.updated","session":{"output_modalities":["text"]}}"""))
        assertFalse(spoke("""{"type":"conversation.item.input_audio_transcription.completed","transcript":"audio"}"""))
    }

    // ---------------- wiring, library, manifest ----------------

    @Test fun wiringLibraryAndManifest() {
        val project = File(System.getProperty("lctx.project"))
        val gradle = File(project, "build.gradle.kts").readText()
        assertTrue(gradle.contains("implementation(\"io.github.webrtc-sdk:android:144.7559.15\")"))   // an exact pin
        val main = File(project, "src/main/java/com/fire17/livecalltx")
        val peer = File(main, "stt/WebRtcPeer.kt").readText()
        assertTrue(peer.contains("a.setAudioRecordEnabled(false)"))   // never the microphone
        assertTrue(peer.contains("a.setSpeakerMute(true)"))       // never plays Live's audio
        assertTrue(peer.contains("PeerConnection.RTCConfiguration(emptyList())")) // no STUN/TURN servers
        assertTrue(peer.contains("createDataChannel(\"oai-events\""))
        val svc = File(main, "call/CallWatchService.kt").readText()
        assertTrue(svc.contains("ApiPlanRoute.allowsLive(LiveCall.callsUrl(host), ApiPlanRoute.LivePath.CALLS)"))
        // Live is never persisted (MIND b4a82c36): the choice lives in memory only.
        assertFalse(File(main, "call/ModelChoice.kt").readText().contains("putString"))
        // No new manifest permission.
        val manifest = File(project, "src/main/AndroidManifest.xml").readText()
        listOf("CAMERA", "BLUETOOTH", "CHANGE_NETWORK_STATE", "ACCESS_WIFI_STATE", "WAKE_LOCK").forEach { assertFalse(it, manifest.contains(it)) }
        val notice = File(project.parentFile, "NOTICE").readText()
        assertTrue(notice.contains("io.github.webrtc-sdk:android:144.7559.15")); assertTrue(notice.contains("BSD"))
    }
}
