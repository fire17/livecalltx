package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.call.LiveBanner
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.ApiPlanRoute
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
    private inner class FakeHttp(var status: Int = 201, var location: String? = "/v1/live/calls/$clc", var engine: String? = null) : LiveCall.Http {
        val posts = CopyOnWriteArrayList<Post>()
        override fun post(url: String, key: String, contentType: String?, headers: Map<String, String>, body: ByteArray): LiveCall.Resp {
            posts += Post(url, key, contentType, headers, String(body))
            return if (url.endsWith("/hangup")) LiveCall.Resp(200, "{\"status\":\"ended\"}", null)
            else LiveCall.Resp(status, if (status == 201) sdpAnswer else "{\"error\":{}}", location, engine)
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
        DiagStore.reset(); CallScreenState.clear()
    }
    private val made = CopyOnWriteArrayList<LiveCall>()
    private val cores = CopyOnWriteArrayList<CallSessionCore>()
    @After fun clean() {
        made.forEach { it.cancel() }; cores.forEach { it.stopped() }
        DiagStore.reset(); CallScreenState.clear(); TranscriberWiring.sink = null
    }

    private val rtcFactory = LiveCall.Rtc.Factory { side, l -> FakeRtc(side, l).also { it.offerSdp = sdpOffer; rtcs += it } }

    private fun call(side: Int = PcmFrames.SIDE_ME, onState: (String) -> Unit = { states += it }, onEnd: () -> Unit = {}) =
        // Callers' words only (Turn); Live's own replies (v0.3.11 Reply events) are tested separately via the chat.
        LiveCall(side, host, key, { e -> if (e !is com.fire17.livecalltx.stt.TranscriptEvent.Reply) events += side to e }, onState, onEnd, rtcFactory, http, sideband,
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

    // ---------------- 5. v0.3.6: remembered pick, visible banner, warnings (no auto hang-up), stagger, half-success ----

    private var livePick = true
    @Volatile private var showReplies = false
    private var instructionsText = ""

    /** A call session wired like CallWatchService (staggered sides), with optional HTTP / sideband overrides. */
    private fun liveCore(h: LiveCall.Http? = null, d: RealtimeTranscriber.Dialer? = null): CallSessionCore {
        livePick = true
        lateinit var core: CallSessionCore
        core = CallSessionCore({ livePick }, { "" }, { showReplies }, { instructionsText }) {
            lateinit var lt: LiveTranscription
            lt = LiveTranscription(gate = { true }) { side, onEvent, onEnd ->
                val me = side == PcmFrames.SIDE_ME
                if (lt.wantLive) LiveCall(side, host, key, onEvent, { st -> core.liveState(lt, side, st) }, onEnd, rtcFactory, h ?: http, d ?: sideband,
                    { u, p -> ApiPlanRoute.allowsLiveFor(u, hostHash, p) }, timers, gate = { true },
                    waitTurn = if (me) null else lt.liveTurn, releaseTurn = if (me) lt.liveTurn else null)
                else null // Realtime: no socket in this JVM test (a null factory = nothing opens)
            }
            lt
        }
        cores += core
        return core
    }

    private fun snap() = JSONObject(CallScreenState.snapshot(gateOn = true))
    private fun bannerLines(): List<String> = snap().getJSONArray("liveBanner").let { a -> (0 until a.length()).map { a.getString(it) } }
    private fun viz() = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
    private fun bothUp() = waitFor("both sidebands") { sideband.conns.size == 2 && sideband.conns.all { it.sent.isNotEmpty() } }

    @Test fun sidesAreStaggered_farPostsOnlyAfterMeSidebandIsAttached() {
        val dialing = java.util.concurrent.CountDownLatch(1); val hold = java.util.concurrent.CountDownLatch(1); val n = AtomicInteger()
        val slowFirst = RealtimeTranscriber.Dialer { u, k -> if (n.getAndIncrement() == 0) { dialing.countDown(); hold.await(2, TimeUnit.SECONDS) }; sideband.dial(u, k) }
        val core = liveCore(d = slowFirst)
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertTrue(dialing.await(3, TimeUnit.SECONDS))                       // me got its 201 and is attaching the sideband
        Thread.sleep(300)
        assertEquals("never two POSTs at once: far waits for me's sideband", 1, http.posts.count { it.url.endsWith("/v1/live/calls") })
        hold.countDown()
        waitFor("far POST after me attached") { http.posts.count { it.url.endsWith("/v1/live/calls") } == 2 }
        assertEquals(LiveCall.STAGGER_MS, 3_000L)
        core.callEnded()
    }

    @Test fun staggerReleasesAfterThreeSecondsAtMost() {
        val t = com.fire17.livecalltx.stt.LiveTurn()
        val t0 = System.nanoTime(); t.await(200); val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("waited $ms ms", ms in 150..2_000); assertFalse(t.released)
        t.release(); val t1 = System.nanoTime(); t.await(5_000); assertTrue((System.nanoTime() - t1) / 1_000_000 < 500)
    }

    @Test fun bannerShowsEachSideAndLiveChipWhileLiveIsThePick() {
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertEquals("Live 1.1", snap().getString("engine"))
        bothUp()
        assertEquals(listOf("אני: Live מתחבר…", "הצד השני: Live מתחבר…"), bannerLines())
        rtcs.forEach { it.listener.onConnected() }
        sideband.conns.forEach { it.inbox += """{"type":"session.updated","session":{}}""" }
        waitFor("both connected") { bannerLines() == listOf("אני: Live מחובר", "הצד השני: Live מחובר") }
        assertFalse(snap().getBoolean("liveProblem")); assertTrue(snap().getBoolean("liveCanDisconnect"))
        val v = viz()
        assertEquals("OK", v.getString("live_me_step")); assertEquals("OK", v.getString("live_far_step"))
        assertEquals(201, v.getInt("live_me_http")); assertEquals(201, v.getInt("live_far_http")); assertTrue(v.getBoolean("live_updated"))
        assertEquals("LIVE", v.getString("engine_active"))
        TranscriberWiring.sink!!(PcmFrames.SIDE_ME, ShortArray(160) { 1 })
        TranscriberWiring.sink!!(PcmFrames.SIDE_FAR, ShortArray(320) { 2 })
        assertEquals(setOf(160, 320), rtcs.map { it.pushed.get() }.toSet())
        core.callEnded()
        assertEquals("HUNG_UP", viz().getString("live_end_reason"))
        waitFor("hangups") { http.hangups == 2 }
    }

    @Test fun halfSuccess_failedSideIsShownAndTheWorkingSideStaysInLive() {
        val far502 = object : LiveCall.Http {
            override fun post(url: String, key: String, contentType: String?, headers: Map<String, String>, body: ByteArray): LiveCall.Resp {
                val n = http.posts.count { it.url.endsWith("/v1/live/calls") }
                return if (url.endsWith("/v1/live/calls") && n >= 1) { http.posts += Post(url, key, contentType, headers, ""); LiveCall.Resp(502, "{}", null) }
                else http.post(url, key, contentType, headers, body)
            }
        }
        val core = liveCore(h = far502)
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("me up") { sideband.conns.size == 1 && sideband.conns[0].sent.isNotEmpty() }
        rtcs.first { it.side == PcmFrames.SIDE_ME }.listener.onConnected()
        sideband.conns[0].inbox += """{"type":"session.updated"}"""
        waitFor("half") { bannerLines().contains(LiveBanner.ONE_SIDE) }
        assertEquals(listOf("אני: Live מחובר", "הצד השני: Live לא עלה – שגיאת שרת 502 בפתיחת השיחה", "Live פתוח רק לצד אחד"), bannerLines())
        assertTrue(snap().getBoolean("liveProblem"))
        assertTrue(core.transcription!!.wantLive)                         // no switch to Realtime, for either side
        assertFalse(rtcs.first { it.side == PcmFrames.SIDE_ME }.closed)   // the working side stays in Live
        assertEquals(0, http.hangups)
        val v = viz()
        assertEquals("OK", v.getString("live_me_step")); assertEquals(201, v.getInt("live_me_http")); assertEquals(JSONObject.NULL, v.get("live_me_end"))
        assertEquals("POST", v.getString("live_far_step")); assertEquals(502, v.getInt("live_far_http")); assertEquals("HTTP_502", v.getString("live_far_end"))
        assertEquals("FAR_POST", v.getString("live_first_fail"))
        // The working side still transcribes into the chat; the failed side shows nothing.
        sideband.conns[0].inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"m","transcript":"שלום מה נשמע"}"""
        waitFor("me bubble") { CallScreenState.turnCount() == 1 }
        assertEquals("me", snap().getJSONArray("chat").getJSONObject(0).getString("speaker"))
        core.callEnded()
    }

    @Test fun spokenOutputIsAWarningNotAHangUp() {
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR); bothUp()
        sideband.conns[1].inbox += """{"type":"response.output_audio.delta","delta":"AAAA"}"""
        waitFor("warn") { bannerLines().contains("הצד השני: Live מדבר") }
        rtcs.first { it.side == PcmFrames.SIDE_ME }.listener.onRemoteSpeech()
        waitFor("warn me") { bannerLines().contains("אני: Live מדבר") }
        Thread.sleep(80)
        assertEquals(0, http.hangups); assertTrue(rtcs.none { it.closed }); assertTrue(core.transcription!!.wantLive)
        assertTrue(snap().getBoolean("liveProblem")); assertTrue(snap().getBoolean("liveCanDisconnect"))
        assertEquals("SPOKE", viz().getString("live_far_warn"))
        // One tap "נתק Live": both hang up, the banner says so, nothing switches to Realtime by itself.
        core.disconnectLive()
        waitFor("both hung up") { http.hangups == 2 && rtcs.all { it.closed } && sideband.conns.all { it.shut } }
        assertEquals(listOf(LiveBanner.BY_YOU), bannerLines())
        assertFalse(snap().getBoolean("liveCanDisconnect"))
        assertNull(TranscriberWiring.sink)
        assertEquals(2, http.posts.count { it.url.endsWith("/v1/live/calls") })   // never a retry
    }

    @Test fun noSessionUpdatedIn5sIsAWarningAndAudioStartsAnyway() {
        val c = call(); c.start(); ws()
        c.append(ShortArray(160)); assertEquals(0, rtcs[0].pushed.get())        // nothing before updated / 5 s
        timers.fire(LiveCall.UPDATE_MS)
        assertTrue(states.contains(LiveCall.WARN + "NO_UPDATE"))
        assertTrue(states.none { it.startsWith("socket_error") })
        c.append(ShortArray(160)); assertEquals(160, rtcs[0].pushed.get())      // the timeout starts the audio
        assertEquals(0, http.hangups)
        assertEquals("Live לא אישר מצב טקסט בלבד", LiveBanner.warn("NO_UPDATE"))
        c.cancel()
    }

    @Test fun refusedUpdateIsAWarningNotAHangUp() {
        val c = call(); c.start(); val w = ws()
        w.inbox += """{"type":"error","error":{"message":"SENTINEL server text"}}"""
        waitFor("warn") { states.contains(LiveCall.WARN + "NO_UPDATE") }
        assertTrue(states.none { it.startsWith("socket_error") }); assertEquals(0, http.hangups)
        c.cancel()
    }

    @Test fun audioAfterSessionUpdated() {
        val c = call(); c.start(); ws()
        sideband.conns[0].inbox += """{"type":"session.updated"}"""
        waitFor("updated") { states.contains(LiveCall.UPDATED) }
        c.append(ShortArray(160)); assertEquals(160, rtcs[0].pushed.get())
        c.cancel()
    }

    /** v0.3.14 REQUIREMENT CHANGE (owner ACE4ACD6: "I don't want any limits ... It needs to go indefinitely"): the
     * 5-minute cap is gone. Replaces fiveMinuteCapIsTheOnlyAutoHangUp: nothing hangs up by time any more. */
    @Test fun noTimeCapAnyMore_onlyTheCallEndingHangsUp() {
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR); bothUp()
        rtcs.forEach { it.listener.onConnected() }
        timers.all.filter { it.ms >= 60_000L && it.ms != LiveCall.SIDEBAND_KEEPALIVE_MS }.forEach { assertTrue("no time cap timer: ${it.ms}", false) }
        timers.all.forEach { if (!it.cancelled && it.ms != LiveCall.SIDEBAND_KEEPALIVE_MS) it.task() }; Thread.sleep(80)
        assertEquals(0, http.hangups); assertTrue(rtcs.none { it.closed })
        assertTrue(viz().opt("live_me_end") == JSONObject.NULL)
        core.callEnded()
        waitFor("hung up at the call's end") { http.hangups == 2 }
    }

    @Test fun failureStaysVisibleAndNeverSwitchesToRealtime() {
        http.status = 502
        val core = liveCore()
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both failed") { bannerLines().size == 3 }
        assertEquals(listOf("אני: Live לא עלה – שגיאת שרת 502 בפתיחת השיחה", "הצד השני: Live לא עלה – שגיאת שרת 502 בפתיחת השיחה",
            LiveBanner.NONE_OPEN), bannerLines())
        assertTrue(core.transcription!!.wantLive); assertEquals("Live 1.1", snap().getString("engine"))
        assertEquals(0, http.hangups); assertTrue(sideband.dials.isEmpty())
        assertEquals("ME_POST", viz().getString("live_first_fail"))
        // Persistent: stays until dismissed; ✕ hides it; a new problem text shows again.
        CallScreenState.dismissBanner(); assertTrue(bannerLines().isEmpty())
        // The person decides: the toggle to Realtime reopens with Realtime (here, a null factory).
        livePick = false; core.engineChanged(); assertFalse(core.transcription!!.wantLive)
        core.callEnded()
        assertTrue(bannerLines().isEmpty())
    }

    @Test fun bannerReasonsArePlainHebrew() {
        assertEquals("שגיאת שרת 502 בחיבור ערוץ הבקרה", LiveBanner.reason("HTTP_502", "SIDEBAND"))
        assertEquals("שגיאת שרת 502 בפתיחת השיחה", LiveBanner.reason("HTTP_502", "POST"))
        assertEquals("חיבור השמע (WebRTC) נכשל", LiveBanner.reason("ICE_FAILED", "ICE"))
        assertEquals("ערוץ הבקרה לא נפתח", LiveBanner.reason("SIDEBAND_TIMEOUT", "SIDEBAND"))
        assertEquals("Live מדבר", LiveBanner.warn("SPOKE"))
    }

    @Test fun sidebandRefusedOrLateHangsUpThatSide() {
        sideband.refuse = 409
        val c = call(); c.start()
        waitFor("refused") { states.contains("socket_error:HTTP_409") }
        waitFor("hangup") { http.hangups == 1 && rtcs[0].closed }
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

    // ---------------- v0.3.8: srv2's Codex app-server engine (protocol §8) ----------------

    @Test fun appserverEngine_readOnlySideband_noSessionUpdate_audioOnConnect() {
        http.engine = "appserver"
        val c = call(); c.start()
        waitFor("sideband") { sideband.conns.isNotEmpty() }
        val w = sideband.conns[0]
        Thread.sleep(150)
        assertTrue("no session.update on the appserver engine", w.sent.isEmpty())
        assertTrue(states.contains(LiveCall.ENGINE + "appserver"))
        c.append(ShortArray(160)); assertEquals(0, rtcs[0].pushed.get())           // not before ICE connects
        rtcs[0].listener.onConnected()
        waitFor("ready") { states.contains(LiveCall.READY) }
        c.append(ShortArray(160)); assertEquals(160, rtcs[0].pushed.get())         // audio as soon as ICE connects
        timers.fire(LiveCall.UPDATE_MS)
        assertTrue("no NO_UPDATE warning on this engine", states.none { it == LiveCall.WARN + "NO_UPDATE" })
        assertTrue(timers.all.none { it.ms == LiveCall.UPDATE_MS })
        c.cancel()
    }

    @Test fun appserverEngine_transcriptsFoldIntoTheSidesBubbles_andEndedShowsALabel() {
        http.engine = "appserver"
        val c = call(); c.start()
        waitFor("sideband") { sideband.conns.isNotEmpty() }
        val w = sideband.conns[0]
        w.inbox += """{"type":"started"}"""
        w.inbox += """{"type":"transcript","role":"user","itemId":"t1","text":"שלום ","final":false}"""
        w.inbox += """{"type":"transcript","role":"user","itemId":"t1","text":"מה נשמע","final":false}"""
        w.inbox += """{"type":"transcript","role":"user","itemId":"t1","text":"שלום, מה נשמע?","final":true}"""
        w.inbox += """{"type":"transcript","role":"assistant","itemId":"a1","text":"אני כאן לעזור","final":false}"""
        w.inbox += """{"type":"transcript","role":"","itemId":"t2","text":"תודה","final":true}"""
        waitFor("events") { events.size == 4 }
        val turns = events.map { it.second as com.fire17.livecalltx.stt.TranscriptEvent.Turn }
        assertEquals(listOf("שלום ", "שלום מה נשמע", "שלום, מה נשמע?", "תודה"), turns.map { it.text })
        assertEquals(listOf("t1", "t1", "t1", "t2"), turns.map { it.itemId })
        assertEquals(listOf(false, false, true, true), turns.map { it.final })
        waitFor("spoke") { states.contains(LiveCall.WARN + "SPOKE") }                 // the model's speech: a warning only
        assertTrue(states.contains(LiveCall.STEP + "STARTED"))
        assertTrue(states.none { it.startsWith("socket_error") })
        w.inbox += """{"type":"ended","reason":"provider closed: SENTINEL free text"}"""
        waitFor("ended") { states.any { it.startsWith("socket_error:END_") } }
        val end = states.first { it.startsWith("socket_error:END_") }.removePrefix("socket_error:")
        assertTrue(Regex("^END_[A-Z0-9_]{1,27}$").matches(end))
        assertTrue(com.fire17.livecalltx.call.LiveBanner.reason(end, "OK").startsWith("השרת סיים את השיחה ("))
        waitFor("hangup") { http.hangups == 1 }
    }

    @Test fun withoutTheHeaderTheOldBehaviourStays() {
        val c = call(); c.start(); val w = ws()
        assertEquals(listOf(LiveCall.SESSION_UPDATE), w.sent)
        assertTrue(states.none { it.startsWith(LiveCall.ENGINE) })
        c.cancel()
    }

    @Test fun appserverEngineOnTheGenieLinkAndInTheCallScreen() {
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        // The appserver sideband is READ-ONLY: the app sends nothing on it (no session.update), so wait for both sidebands
        // to be ATTACHED, not for a sent frame (bothUp() waits for the old engine's session.update).
        waitFor("both sidebands attached") { sideband.conns.size == 2 }
        assertTrue("nothing is ever sent on the read-only sideband", sideband.conns.all { it.sent.isEmpty() })
        rtcs.forEach { it.listener.onConnected() }
        waitFor("both ok") { bannerLines() == listOf("אני: Live מחובר", "הצד השני: Live מחובר") }
        val v = viz()
        assertEquals("APPSERVER", v.getString("live_me_engine")); assertEquals("APPSERVER", v.getString("live_far_engine"))
        sideband.conns[0].inbox += """{"type":"transcript","role":"user","itemId":"x","text":"שלום מה נשמע","final":true}"""
        waitFor("bubble") { CallScreenState.turnCount() == 1 }
        core.callEnded()
    }

    // ---------------- v0.3.10: frame counters, robust §8 transcripts, one demo-style chat, "no transcript" line ----

    @Test fun frameCountersShowEveryFrameAsNumbersAndLabelsOnly() {
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands attached") { sideband.conns.size == 2 }
        val far = sideband.conns[1]
        far.inbox += """{"type":"started"}"""
        far.inbox += """{"type":"transcript","role":"user","itemId":"f1","text":"SENTINEL far words","final":true}"""
        far.inbox += """{"type":"transcript","role":"assistant","itemId":"a1","text":"SENTINEL live talking","final":false}"""
        far.inbox += """{"type":"transcript","role":"","itemId":"f2","text":"שלום","final":true}"""
        far.inbox += """{"type":"unknown.kind","SENTINEL":"x"}"""
        waitFor("counted") { viz().optInt("live_far_frames") == 5 }
        val v = viz()
        assertEquals(3, v.getInt("live_far_transcripts"))
        assertEquals("SENTINEL far words".length + "SENTINEL live talking".length + "שלום".length, v.getInt("live_far_text_chars"))
        val types = v.getJSONObject("live_far_types")
        assertEquals(1, types.getInt("started")); assertEquals(3, types.getInt("transcript")); assertEquals(1, types.getInt("other"))
        val roles = v.getJSONObject("live_far_roles")
        assertEquals(1, roles.getInt("user")); assertEquals(1, roles.getInt("assistant")); assertEquals(1, roles.getInt("empty"))
        assertEquals(0, v.getInt("live_me_frames"))
        val reply = LinkStatus.recent(DiagStore.snapshot()).toString()
        assertFalse(reply.contains("SENTINEL")); assertFalse(reply.contains("שלום"))
        core.callEnded()
    }

    @Test fun inputTranscriptVariantsAreShown_outputIsAWarning_missingIdGetsOne() {
        http.engine = "appserver"
        val c = call(); c.start()
        waitFor("sideband") { sideband.conns.isNotEmpty() }
        val w = sideband.conns[0]
        w.inbox += """{"type":"transcript","itemId":"n1","text":"בלי תפקיד","final":true}"""                      // no role: input
        w.inbox += """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i9","delta":"מה "}"""
        w.inbox += """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i9","transcript":"מה נשמע"}"""
        w.inbox += """{"type":"transcript","role":"user","text":"בלי מזהה","final":true}"""                       // no itemId
        w.inbox += """{"type":"response.output_audio_transcript.delta","delta":"Live talking"}"""
        waitFor("events") { events.size == 4 }
        val turns = events.map { it.second as com.fire17.livecalltx.stt.TranscriptEvent.Turn }
        assertEquals(listOf("בלי תפקיד", "מה ", "מה נשמע", "בלי מזהה"), turns.map { it.text })
        assertTrue(turns[3].itemId.startsWith("gen-"))
        waitFor("spoke") { states.contains(LiveCall.WARN + "SPOKE") }
        assertTrue(states.none { it.startsWith("socket_error") })
        c.cancel()
    }

    @Test fun bothSidesLandInOneDemoStyleChat() {
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands attached") { sideband.conns.size == 2 }
        val meWs = sideband.conns.first { it === sideband.conns[0] }
        sideband.conns[0].inbox += """{"type":"transcript","role":"user","itemId":"m1","text":"היי, מה שלומך היום","final":true}"""
        waitFor("me bubble") { CallScreenState.turnCount() == 1 }
        sideband.conns[1].inbox += """{"type":"transcript","role":"user","itemId":"f1","text":"מצוין תודה ששאלת","final":true}"""
        waitFor("far bubble") { CallScreenState.turnCount() == 2 }
        val chat = snap().getJSONArray("chat")
        assertEquals(2, chat.length())                                         // ONE timeline, both sides, in order
        val speakers = (0 until 2).map { chat.getJSONObject(it).getString("speaker") }
        assertEquals(setOf("me", "them"), speakers.toSet())
        assertEquals(setOf("אני", "הצד השני"), (0 until 2).map { chat.getJSONObject(it).getString("label") }.toSet())
        assertTrue(meWs.sent.isEmpty())
        core.callEnded()
    }

    @Test fun startedButNoTranscriptWhileSpeakingShowsOnePlainLine() {
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands attached") { sideband.conns.size == 2 }
        rtcs.forEach { it.listener.onConnected() }
        sideband.conns.forEach { it.inbox += """{"type":"started"}""" }
        waitFor("started") { states.size >= 0 && viz().optString("live_me_step") == "STARTED" }
        val loud = ShortArray(320) { if (it % 2 == 0) 8000 else -8000 }
        repeat(100) { TranscriberWiring.sink!!(PcmFrames.SIDE_ME, loud) }              // 2 s of speech on "me"
        timers.fire(LiveCall.NO_TRANSCRIPT_MS)
        waitFor("line") { bannerLines().any { it.endsWith(LiveBanner.NO_TRANSCRIPT) && it.startsWith("אני") } }
        assertTrue(bannerLines().none { it.startsWith("הצד השני") && it.endsWith(LiveBanner.NO_TRANSCRIPT) })  // far was silent
        // A transcript clears it.
        sideband.conns[0].inbox += """{"type":"transcript","role":"user","itemId":"m1","text":"עכשיו זה עובד","final":true}"""
        waitFor("cleared") { bannerLines().none { it.endsWith(LiveBanner.NO_TRANSCRIPT) } }
        core.callEnded()
    }

    @Test fun mixedRolesInOneFarStream_onlyUserWordsReachTheChat_assistantIsAWarningOnly() {
        // Field (11:29Z call): the far session carried 27 input transcripts AND 34 model (output) transcripts.
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands attached") { sideband.conns.size == 2 }
        val far = sideband.conns[1]
        listOf(
            """{"type":"transcript","role":"assistant","itemId":"a1","text":"SENTINEL_MODEL שלום, איך אפשר לעזור?","final":false}""",
            """{"type":"transcript","role":"user","itemId":"u1","text":"מה ","final":false}""",
            """{"type":"transcript","role":"assistant","itemId":"a1","text":"SENTINEL_MODEL אני כאן","final":true}""",
            """{"type":"transcript","role":"user","itemId":"u1","text":"מה קורה איתך","final":true}""",
            """{"type":"response.output_audio_transcript.delta","delta":"SENTINEL_MODEL out"}""",
            """{"type":"transcript","role":"user","itemId":"u2","text":"הכל בסדר תודה","final":true}""",
        ).forEach { far.inbox += it }
        waitFor("far words") { snap().getJSONArray("chat").toString().contains("הכל בסדר תודה") }
        val chat = snap().getJSONArray("chat")
        val all = (0 until chat.length()).map { chat.getJSONObject(it) }
        assertTrue(all.isNotEmpty()); assertTrue(all.all { it.getString("speaker") == "them" })        // the far side's bubbles only
        assertFalse("the model's words never appear in the chat", chat.toString().contains("SENTINEL_MODEL"))
        assertTrue(chat.toString().contains("מה קורה איתך"))
        waitFor("spoke") { bannerLines().any { it.startsWith("הצד השני") && it.endsWith(LiveBanner.SPOKE) } }
        assertTrue(core.transcription!!.wantLive); assertEquals(0, http.hangups)                         // a warning, never a hang-up
        assertEquals(2, viz().getJSONObject("live_far_roles").getInt("assistant"))
        core.callEnded()
    }

    // ---------------- v0.3.11: "הצג תשובות של Live" and instructions before the call ----------------

    private fun farStreamWithBothRoles(): CallSessionCore {
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("both sidebands attached") { sideband.conns.size == 2 }
        val far = sideband.conns[1]
        far.inbox += """{"type":"transcript","role":"user","itemId":"u1","text":"מה קורה איתך היום","final":true}"""
        far.inbox += """{"type":"transcript","role":"assistant","itemId":"a1","text":"השיחה ","final":false}"""
        far.inbox += """{"type":"transcript","role":"assistant","itemId":"a1","text":"השיחה עוסקת בתכנון","final":true}"""
        return core
    }

    @Test fun repliesOff_assistantNeverInTheChat_onlyTheWarning() {
        showReplies = false
        val core = farStreamWithBothRoles()
        waitFor("far words") { snap().getJSONArray("chat").toString().contains("מה קורה איתך היום") }
        waitFor("spoke") { bannerLines().any { it.endsWith(LiveBanner.SPOKE) } }
        Thread.sleep(100)
        val chat = snap().getJSONArray("chat")
        assertFalse(chat.toString().contains("השיחה עוסקת"))
        assertTrue((0 until chat.length()).none { chat.getJSONObject(it).getString("speaker") == "live" })
        core.callEnded()
    }

    @Test fun repliesOn_liveIsASeparateThirdSpeaker_neverMeOrFar() {
        showReplies = true
        val core = farStreamWithBothRoles()
        waitFor("live bubble") { snap().getJSONArray("chat").toString().contains("השיחה עוסקת בתכנון") }
        val chat = snap().getJSONArray("chat")
        val all = (0 until chat.length()).map { chat.getJSONObject(it) }
        val live = all.filter { it.getString("text").contains("השיחה") }
        assertEquals(1, live.size)                                                   // folded by itemId, final replaced
        assertEquals("live", live[0].getString("speaker")); assertEquals("Live", live[0].getString("label"))
        assertTrue(all.filter { it.getString("speaker") != "live" }.none { it.getString("text").contains("השיחה") })
        assertEquals("them", all.first { it.getString("text").contains("מה קורה") }.getString("speaker"))
        // Switching it off mid-call stops new replies from showing.
        showReplies = false
        sideband.conns[1].inbox += """{"type":"transcript","role":"assistant","itemId":"a2","text":"תשובה חדשה","final":true}"""
        Thread.sleep(150)
        assertFalse(snap().getJSONArray("chat").toString().contains("תשובה חדשה"))
        core.callEnded()
    }

    @Test fun instructionsGoInTheApiPlanHeader_trimmedAndBounded() {
        val c = LiveCall(PcmFrames.SIDE_ME, host, key, {}, { states += it }, {}, rtcFactory, http, sideband,
            { u, p -> ApiPlanRoute.allowsLiveFor(u, hostHash, p) }, timers, gate = { true },
            instructions = "  תאר מה קורה בשיחה  ").also { made += it }
        c.start(); ws()
        val h = JSONObject(http.posts.first().headers.getValue(LiveCall.SESSION_HEADER))
        assertEquals("תאר מה קורה בשיחה", h.getString("instructions"))
        assertEquals(LiveCall.MAX_INSTRUCTIONS, JSONObject(LiveCall.sessionHeader("x", "א".repeat(30_000))).getString("instructions").length)
        assertEquals(LiveCall.INSTRUCTIONS, JSONObject(LiveCall.sessionHeader("x", "   ")).getString("instructions"))
        c.cancel()
    }

    @Test fun instructionsChipLengthAndPresetOnly_neverTheTextOnTheLink() {
        instructionsText = "SENTINEL_INSTR " + com.fire17.livecalltx.call.LiveInstructions.Preset.DESCRIBE.text
        http.engine = "appserver"
        val core = liveCore(); core.callStarted(CallScreenState.Kind.CELLULAR)
        assertTrue(snap().getString("instructions").startsWith("הוראות: SENTINEL_INSTR"))
        assertTrue(snap().getString("instructions").endsWith("…"))
        val v = viz()
        assertEquals(instructionsText.length, LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer").getInt("live_instructions_len"))
        assertEquals("CUSTOM", v.getString("live_instructions_preset"))
        assertFalse(LinkStatus.recent(DiagStore.snapshot()).toString().contains("SENTINEL_INSTR"))
        assertFalse(LinkStatus.recent(DiagStore.snapshot()).toString().contains("תאר"))
        core.callEnded()
        assertEquals("DESCRIBE", com.fire17.livecalltx.call.LiveInstructions.preset(com.fire17.livecalltx.call.LiveInstructions.Preset.DESCRIBE.text))
        assertNull(com.fire17.livecalltx.call.LiveInstructions.clean("  \u0007 "))
        assertEquals(24_000, com.fire17.livecalltx.call.LiveInstructions.clean("x".repeat(30_000))!!.length)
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
        rtcs.first { it.side == PcmFrames.SIDE_FAR }.listener.onFailed()
        waitFor("far ended") { viz().opt("live_far_end") == "ICE_FAILED" }
        // The banner object only (the transcript is legitimately in the chat): fixed Hebrew + labels/codes, never server text.
        val banner = bannerLines().joinToString("\n")
        assertTrue(banner.isNotEmpty()); assertFalse(banner.contains("SENTINEL")); assertFalse(banner.contains("clc_")); assertFalse(banner.contains(key))
        val reply = LinkStatus.recent(DiagStore.snapshot()).toString()
        listOf(key, "SENTINEL", clc, "clc_", sdpOffer, "v=0", host, "TRANSCRIPT").forEach { assertFalse("leaks $it", reply.contains(it)) }
        assertTrue(states.none { it.contains("SENTINEL") || it.contains("clc_") })
        val viz = JSONObject(reply).getJSONObject("visualizer")
        listOf("live_end_reason", "live_http_status", "live_updated", "live_me_step", "live_me_http", "live_me_end", "live_far_step",
            "live_far_http", "live_far_end", "live_first_fail").forEach { assertTrue(it, viz.has(it)) }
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
        // No new manifest permission.
        val manifest = File(project, "src/main/AndroidManifest.xml").readText()
        listOf("CAMERA", "BLUETOOTH", "CHANGE_NETWORK_STATE", "ACCESS_WIFI_STATE", "WAKE_LOCK").forEach { assertFalse(it, manifest.contains(it)) }
        val notice = File(project.parentFile, "NOTICE").readText()
        assertTrue(notice.contains("io.github.webrtc-sdk:android:144.7559.15")); assertTrue(notice.contains("BSD"))
    }
}
