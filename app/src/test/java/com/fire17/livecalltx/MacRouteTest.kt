package com.fire17.livecalltx

import android.content.SharedPreferences
import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.call.LiveBanner
import com.fire17.livecalltx.call.LiveRoute
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.MacLiveCall
import com.fire17.livecalltx.stt.MacRelay
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** v0.3.7 (owner ACC4D8B5): the "Mac (Codex)" Live 1.1 route: phone offer -> Genie Link -> our Mac host -> answer. */
class MacRouteTest {
    private val offerSdp = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\nSENTINEL_OFFER\r\n"
    private val answerSdp = "v=0\r\no=- 3 4 IN IP4 127.0.0.1\r\n"

    private class FakeRtc(val side: Int, val listener: LiveCall.Rtc.Listener) : LiveCall.Rtc {
        val pushed = AtomicInteger(); @Volatile var answered: String? = null; @Volatile var closed = false
        override fun offer() = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\nSENTINEL_OFFER\r\n"
        override fun answer(sdp: String): Boolean { answered = sdp; return true }
        override fun push(samples16k: ShortArray) { pushed.addAndGet(samples16k.size) }
        override fun close() { closed = true }
    }
    private val rtcs = CopyOnWriteArrayList<FakeRtc>()
    private val rtcFactory = LiveCall.Rtc.Factory { side, l -> FakeRtc(side, l).also { rtcs += it } }
    private val noTimers = LiveCall.Timer { _, _ -> {} }

    /** Every fake-Mac thread of a test is stopped and joined before the next test (they share MacRelay). */
    private val macThreads = CopyOnWriteArrayList<Thread>()
    @Volatile private var macRunning = true
    @Before fun setUp() { macRunning = true; MacRelay.resetForTests(); DiagStore.reset(); CallScreenState.clear() }
    @After fun clean() {
        macRunning = false; macThreads.forEach { it.join(2_000) }; macThreads.clear()
        MacRelay.resetForTests(); DiagStore.reset(); CallScreenState.clear()
    }

    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    /** The Mac host, as the phone sees it: live_poll / live_answer / live_event through the real MacRelay verbs. */
    private fun macAnswers(modality: String = "text", error: String? = null): Thread = Thread {
        repeat(4) {
            if (!macRunning) return@Thread
            val r = MacRelay.poll(300)
            if (r.optString("op") == "offer") {
                MacRelay.answer(if (error == null) JSONObject().put("id", r.getString("id")).put("sdp", answerSdp).put("modality", modality)
                    else JSONObject().put("id", r.getString("id")).put("error", error).put("status", 502))
            }
        }
    }.apply { isDaemon = true; macThreads += this; start() }

    @Test fun relayVerbsCarryOfferAnswerAndEventsOnly() {
        MacRelay.poll(0) // the host is alive
        val got = CopyOnWriteArrayList<JSONObject>()
        val t = Thread { got += MacRelay.poll(2_000) }.apply { start() }
        val listener = object : MacRelay.SideListener { override fun onEvent(json: JSONObject) {} }
        val a = Thread {
            val ans = MacRelay.offer("id1", PcmFrames.SIDE_FAR, offerSdp, 2_000, listener)
            assertTrue(ans is MacRelay.Answer.Ok); assertEquals(answerSdp, (ans as MacRelay.Answer.Ok).sdp); assertEquals("text", ans.modality)
        }.apply { start() }
        t.join(3_000)
        val req = got.single()
        assertEquals("offer", req.getString("op")); assertEquals("far", req.getString("side")); assertEquals(offerSdp, req.getString("sdp"))
        assertEquals(setOf("ok", "op", "id", "side", "sdp"), req.keys().asSequence().toSet())   // no key, no settings
        MacRelay.answer(JSONObject().put("id", req.getString("id")).put("sdp", answerSdp).put("modality", "text"))
        a.join(3_000)
        assertEquals("none", MacRelay.poll(10).getString("op"))
        assertEquals("unknown_id", MacRelay.answer(JSONObject().put("id", "nope").put("sdp", answerSdp)).getString("error"))
        assertTrue(MacRelay.hostAlive)
    }

    @Test fun macOfflineIsShownPlainly() {
        val states = CopyOnWriteArrayList<String>()
        val c = MacLiveCall(PcmFrames.SIDE_ME, {}, { states += it }, {}, rtcFactory, timer = noTimers, gate = { true })
        c.start()
        waitFor("offline") { states.contains("socket_error:MAC_OFFLINE") }
        assertEquals("המק לא זמין (live-host לא מחובר)", LiveBanner.reason("MAC_OFFLINE", "MAC"))
        waitFor("closed") { rtcs.all { it.closed } }
    }

    @Test fun answerFromMacConnectsAndTranscriptsFold() {
        MacRelay.poll(0)
        val states = CopyOnWriteArrayList<String>(); val events = CopyOnWriteArrayList<TranscriptEvent>()
        val mac = macAnswers()
        val c = MacLiveCall(PcmFrames.SIDE_ME, { events += it }, { states += it }, {}, rtcFactory, timer = noTimers, gate = { true })
        c.start()
        waitFor("answer applied") { rtcs.isNotEmpty() && rtcs[0].answered == answerSdp }
        assertTrue(states.contains("live:step:MAC")); assertTrue(states.contains(MacLiveCall.MOD + "text"))
        rtcs[0].listener.onConnected()
        waitFor("ready") { states.contains(LiveCall.READY) }
        c.append(ShortArray(160)); assertEquals(160, rtcs[0].pushed.get())
        // Transcript events from the Mac: deltas fold, the other stream of the same item is a duplicate, done finalizes.
        val id = Regex("lctx_[0-9a-f]+").find(MacRelay.poll(0).toString())?.value
        assertNull(id) // nothing pending
        mac.join(2_000)
        c.cancel()
    }

    @Test fun macErrorIsShownWithItsLabel() {
        MacRelay.poll(0)
        val states = CopyOnWriteArrayList<String>()
        macAnswers(error = "NOT_LOGGED_IN")
        MacLiveCall(PcmFrames.SIDE_ME, {}, { states += it }, {}, rtcFactory, timer = noTimers, gate = { true }).start()
        waitFor("refused") { states.contains("socket_error:NOT_LOGGED_IN") }
        assertTrue(states.contains("live:http:502"))
        assertEquals("Codex במק לא מחובר לחשבון", LiveBanner.reason("NOT_LOGGED_IN", "MAC"))
    }

    @Test fun macRouteInTheCallScreenAndDiag() {
        MacRelay.poll(0)
        macAnswers(modality = "audio")
        lateinit var core: CallSessionCore
        core = CallSessionCore({ true }, { LiveRoute.MAC.label }) {  // both sides on the Mac route
            lateinit var lt: LiveTranscription
            lt = LiveTranscription(gate = { true }) { side, onEvent, onEnd ->
                if (side == PcmFrames.SIDE_ME) MacLiveCall(side, onEvent, { st -> core.liveState(lt, side, st) }, onEnd, rtcFactory, timer = noTimers, gate = { true })
                else null
            }
            lt
        }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertEquals("Live 1.1 · Mac (Codex)", JSONObject(CallScreenState.snapshot(gateOn = true)).getString("engine"))
        core.callEnded()
        // (a null factory for the far side means the call opened nothing; the route label is what this test checks)
        val d = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertTrue(d.has("live_me_modality")); assertTrue(d.has("live_far_modality"))
        assertFalse(d.toString().contains("SENTINEL"))
    }

    @Test fun routeDefaultIsMacAndRemembered() {
        val m = HashMap<String, Any?>()
        val p = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = HashMap(m)
            override fun getString(k: String?, d: String?): String? = m[k] as String? ?: d
            override fun getStringSet(k: String?, d: MutableSet<String>?): MutableSet<String>? = d
            override fun getInt(k: String?, d: Int) = d
            override fun getLong(k: String?, d: Long) = d
            override fun getFloat(k: String?, d: Float) = d
            override fun getBoolean(k: String?, d: Boolean) = d
            override fun contains(k: String?) = m.containsKey(k)
            override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                override fun putString(k: String?, v: String?): SharedPreferences.Editor { m[k!!] = v; return this }
                override fun putStringSet(k: String?, v: MutableSet<String>?): SharedPreferences.Editor = this
                override fun putInt(k: String?, v: Int): SharedPreferences.Editor = this
                override fun putLong(k: String?, v: Long): SharedPreferences.Editor = this
                override fun putFloat(k: String?, v: Float): SharedPreferences.Editor = this
                override fun putBoolean(k: String?, v: Boolean): SharedPreferences.Editor = this
                override fun remove(k: String?): SharedPreferences.Editor = this
                override fun clear(): SharedPreferences.Editor = this
                override fun commit(): Boolean = true
                override fun apply() = Unit
            }
        }
        // v0.3.9 (owner AC56E29E): a route PER SIDE. v0.4.0-b2 (owner ACBF9DFE, מגן שיחות): default both -> APIPlan
        // (the far side never depends on a Mac live-host by default); Mac stays a per-side choice.
        assertEquals(LiveRoute.APIPLAN, LiveRoute.get(p, 0)); assertEquals(LiveRoute.APIPLAN, LiveRoute.get(p, 1))
        assertEquals(LiveRoute.Preset.BOTH_APIPLAN, LiveRoute.preset(p))
        assertEquals("אני: APIPlan · הצד השני: APIPlan", LiveRoute.summary(p))
        LiveRoute.set(p, 1, LiveRoute.MAC); assertEquals(LiveRoute.MAC, LiveRoute.get(p, 1)); assertEquals(LiveRoute.Preset.MIXED, LiveRoute.preset(p))
        LiveRoute.set(p, 1, LiveRoute.APIPLAN); assertEquals(LiveRoute.APIPLAN, LiveRoute.get(p, 1)); assertEquals(LiveRoute.Preset.BOTH_APIPLAN, LiveRoute.preset(p))
        LiveRoute.apply(p, LiveRoute.Preset.BOTH_MAC); assertEquals(LiveRoute.MAC, LiveRoute.get(p, 0)); assertEquals(LiveRoute.MAC, LiveRoute.get(p, 1))
        LiveRoute.apply(p, LiveRoute.Preset.MIXED); assertEquals(LiveRoute.APIPLAN, LiveRoute.get(p, 0)); assertEquals(LiveRoute.MAC, LiveRoute.get(p, 1))
        assertEquals("APIPlan (ישיר)", LiveRoute.APIPLAN.label)
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val settings = File(main, "ui/SettingsActivity.kt").readText()
        assertTrue(settings.contains("LiveRoute.set(this@SettingsActivity, side, r)")); assertTrue(settings.contains("LiveRoute.apply(this@SettingsActivity, p)"))
        // ICE like New Live: full gathering or 1.5 s.
        assertTrue(File(main, "stt/WebRtcPeer.kt").readText().contains("gathered.await(1500, TimeUnit.MILLISECONDS)"))
        // Nothing in the Mac route logs, prints or persists.
        listOf("stt/MacRelay.kt", "stt/MacLiveCall.kt").forEach { f ->
            val s = File(main, f).readText()
            listOf("android.util.Log", "println", "SharedPreferences", "FileOutputStream", "File(", "DeviceStore", ".key()").forEach { w -> assertFalse("$f has $w", s.contains(w)) }
        }
    }
}

class MacInstructionsTest {
    @Test fun instructionsTravelWithTheOfferToTheMac() {
        MacRelay.resetForTests(); MacRelay.poll(0)
        val got = CopyOnWriteArrayList<JSONObject>()
        val t = Thread { got += MacRelay.poll(2_000) }.apply { start() }
        val l = object : MacRelay.SideListener { override fun onEvent(json: JSONObject) {} }
        Thread { MacRelay.offer("i1", PcmFrames.SIDE_ME, "v=0\r\n", 500, l, "  סכם בסוף  ") }.apply { isDaemon = true; start() }
        t.join(3_000)
        assertEquals("סכם בסוף", got.single().getString("instructions"))
        MacRelay.resetForTests()
    }
}

class MacTranscriptTest {
    @Test fun macTranscriptsFoldAndAssistantSpeechIsAWarning() {
        MacRelay.resetForTests(); MacRelay.poll(0)
        val events = CopyOnWriteArrayList<TranscriptEvent.Turn>(); val states = CopyOnWriteArrayList<String>()
        var captured: MacRelay.SideListener? = null
        val relay = object : MacLiveCall.Relay {
            override val hostAlive = true
            override fun offer(id: String, side: Int, sdp: String, timeoutMs: Long, listener: MacRelay.SideListener, instructions: String?): MacRelay.Answer {
                captured = listener; return MacRelay.Answer.Ok("v=0\r\n", "text")
            }
            override fun hangup(id: String) {}
        }
        val c = MacLiveCall(PcmFrames.SIDE_FAR, { e -> if (e is TranscriptEvent.Turn) events += e }, { states += it }, {},
            LiveCall.Rtc.Factory { _, _ -> object : LiveCall.Rtc {
                override fun offer() = "v=0\r\n"; override fun answer(sdp: String) = true
                override fun push(samples16k: ShortArray) {}; override fun close() {} } },
            relay, LiveCall.Timer { _, _ -> {} }, gate = { true })
        c.start()
        val end = System.nanoTime() + 3_000_000_000; while (captured == null && System.nanoTime() < end) Thread.sleep(5)
        val l = captured!!
        fun ev(o: String) = l.onEvent(JSONObject(o))
        ev("""{"type":"transcript","method":"item/transcript/delta","itemId":"i1","text":"שלום ","final":false}""")
        ev("""{"type":"transcript","method":"transcript/delta","itemId":"i1","text":"שלום ","final":false}""")  // other stream: dup
        ev("""{"type":"transcript","method":"item/transcript/delta","itemId":"i1","text":"עולם","final":false}""")
        ev("""{"type":"transcript","method":"transcript/done","role":"user","itemId":"i1","text":"שלום עולם","final":true}""")
        ev("""{"type":"transcript","method":"transcript/delta","role":"assistant","itemId":"a1","text":"היי, איך אפשר לעזור","final":false}""")
        assertEquals(listOf("שלום ", "שלום עולם", "שלום עולם"), events.map { it.text })
        assertEquals(listOf(false, false, true), events.map { it.final })
        assertTrue(states.contains("live:warn:SPOKE"))                // the model spoke: shown, not hung up
        assertTrue(states.none { it.startsWith("socket_error") })
        ev("""{"type":"ended","reason":"REMOTE_CLOSED"}""")
        assertTrue(states.contains("socket_error:REMOTE_CLOSED"))
        MacRelay.resetForTests()
    }
}

/** v0.3.9: each side runs its own route in the SAME call (mixed mode); an unavailable route fails only its side. */
class MixedRouteTest {
    private class Rtc(val side: Int, val listener: LiveCall.Rtc.Listener) : LiveCall.Rtc {
        @Volatile var answered: String? = null; @Volatile var closed = false
        override fun offer() = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\n"
        override fun answer(sdp: String): Boolean { answered = sdp; return true }
        override fun push(samples16k: ShortArray) {}
        override fun close() { closed = true }
    }
    private val rtcs = CopyOnWriteArrayList<Rtc>()
    private val factory = LiveCall.Rtc.Factory { side, l -> Rtc(side, l).also { rtcs += it } }
    private val noTimers = LiveCall.Timer { _, _ -> {} }
    @Before fun setUp() { MacRelay.resetForTests(); DiagStore.reset(); CallScreenState.clear() }
    @After fun clean() { MacRelay.resetForTests(); DiagStore.reset(); CallScreenState.clear() }
    private fun waitFor(what: String, ms: Long = 3_000, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }
    private fun lines() = JSONObject(CallScreenState.snapshot(gateOn = true)).getJSONArray("liveBanner").let { a -> (0 until a.length()).map { a.getString(it) } }

    /** me -> a fake APIPlan route (an always-OK side), far -> the real MacLiveCall over MacRelay. */
    private fun mixedCore(macAlive: Boolean): CallSessionCore {
        if (macAlive) MacRelay.poll(0)
        lateinit var core: CallSessionCore
        core = CallSessionCore({ true }, { side -> if (side == 0) LiveRoute.APIPLAN.label else LiveRoute.MAC.label }) {
            lateinit var lt: LiveTranscription
            lt = LiveTranscription(gate = { true }) { side, onEvent, onEnd ->
                if (side == PcmFrames.SIDE_ME) object : LiveTranscription.SideSession {
                    override fun start() { listOf("live:step:POST", "live:http:201", "live:step:OK", LiveCall.READY).forEach { core.liveState(lt, side, it) } }
                    override fun append(samples16k: ShortArray) {}; override fun finish() {}; override fun cancel() {}
                } else MacLiveCall(side, onEvent, { st -> core.liveState(lt, side, st) }, onEnd, factory, timer = noTimers, gate = { true })
            }
            lt
        }
        return core
    }

    @Test fun mixedMode_chipBannerAndDiagShowTheRoutePerSide() {
        val core = mixedCore(macAlive = true)
        val mac = Thread { repeat(6) { val r = MacRelay.poll(300); if (r.optString("op") == "offer")
            MacRelay.answer(JSONObject().put("id", r.getString("id")).put("sdp", "v=0\r\n").put("modality", "audio").put("home", "2")) } }
            .apply { isDaemon = true; start() }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertEquals("Live 1.1 · אני: APIPlan · הצד השני: Mac", JSONObject(CallScreenState.snapshot(gateOn = true)).getString("engine"))
        waitFor("far answered") { rtcs.any { it.side == PcmFrames.SIDE_FAR && it.answered != null } }
        rtcs.first { it.side == PcmFrames.SIDE_FAR }.listener.onConnected()
        waitFor("both connected") { lines() == listOf("אני · APIPlan: Live מחובר", "הצד השני · Mac: Live מחובר") }
        val v = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("APIPLAN", v.getString("live_me_route")); assertEquals("MAC", v.getString("live_far_route"))
        assertEquals("HOME_2", v.getString("live_far_home")); assertEquals("AUDIO", v.getString("live_far_modality"))
        mac.join(3_000); core.callEnded()
    }

    @Test fun macOffline_failsOnlyTheFarSide_meKeepsWorking() {
        val core = mixedCore(macAlive = false)
        core.callStarted(CallScreenState.Kind.CELLULAR)
        waitFor("far offline") { lines().any { it.startsWith("הצד השני · Mac: Live לא עלה – המק לא זמין") } }
        assertEquals("אני · APIPlan: Live מחובר", lines()[0])
        assertTrue(lines().contains(LiveBanner.ONE_SIDE))
        assertTrue(core.transcription!!.wantLive)
        val v = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("MAC_OFFLINE", v.getString("live_far_end")); assertEquals(JSONObject.NULL, v.get("live_me_end"))
        core.callEnded()
    }

    @Test fun noApiPlanKey_failsOnlyThatSide() {
        val states = CopyOnWriteArrayList<String>()
        com.fire17.livecalltx.stt.FailedSide("NO_APIPLAN_KEY") { states += it }.start()
        assertEquals(listOf("socket_error:NO_APIPLAN_KEY"), states)
        assertEquals("אין מפתח APIPlan במכשיר", LiveBanner.reason("NO_APIPLAN_KEY", null))
        val svc = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/call/CallWatchService.kt").readText()
        assertTrue(svc.contains("com.fire17.livecalltx.stt.FailedSide(\"NO_APIPLAN_KEY\", onState)"))   // v0.3.14 label move
    }
}
