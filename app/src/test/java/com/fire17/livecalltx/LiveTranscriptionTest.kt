package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.shizu.tap.TranscriberWiring
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.LiveSocket
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.RealtimeTranscriber
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * v0.3.0: per-side live transcription. Gate off => no socket ever; only the pinned APIPlan route can be dialed;
 * every way a call session ends closes every socket (fake dialer, real RealtimeTranscriber + LiveTranscription +
 * CallSessionCore); the transcript lives in memory only and is wiped at the end.
 */
class LiveTranscriptionTest {
    @After fun clean() { CallScreenState.clear(); TranscriberWiring.sink = null }

    // ---------------- fakes ----------------

    private class FakeConn(private val sendReady: Boolean = true) : RealtimeTranscriber.Conn {
        val inbox = LinkedBlockingQueue<String>()
        val binary = AtomicInteger(); val texts: MutableList<String> = Collections.synchronizedList(ArrayList())
        val closed = AtomicBoolean(false)
        init { if (sendReady) inbox.add("""{"type":"ready"}""") }
        override fun sendBinary(b: ByteArray) { if (closed.get()) throw java.io.IOException("closed"); binary.incrementAndGet() }
        override fun sendText(s: String) { texts += s }
        override fun read(): String? {
            while (!closed.get()) { val m = inbox.poll(10, TimeUnit.MILLISECONDS); if (m != null) return m }
            return null
        }
        override fun shutdown() { closed.set(true) }
    }

    /**
     * Both sides dial concurrently (one lctx-ws thread each), so [conns] is in DIAL order, which is a race.
     * [bySide] records which side each connection belongs to; tests that care about a side look it up there.
     */
    private class FakeDialer : RealtimeTranscriber.Dialer {
        val dials = AtomicInteger(); val conns: MutableList<FakeConn> = Collections.synchronizedList(ArrayList())
        val bySide = java.util.concurrent.ConcurrentHashMap<Int, FakeConn>()
        override fun dial(url: String, key: String): RealtimeTranscriber.Dial = dial(url, key, null)
        fun dial(url: String, key: String, side: Int?): RealtimeTranscriber.Dial {
            dials.incrementAndGet(); val c = FakeConn(); conns += c; if (side != null) bySide[side] = c; return RealtimeTranscriber.Dial.Ok(c)
        }
        fun forSide(side: Int) = RealtimeTranscriber.Dialer { url, key -> dial(url, key, side) }
    }

    private fun waitFor(ms: Long, what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!cond()) { if (System.nanoTime() > end) fail("timeout: $what"); Thread.sleep(5) }
    }

    private val URL = "wss://example.invalid/v1/audio/transcriptions/live?language=he&model=gpt-4o-transcribe"

    private fun live(dialer: FakeDialer, gateOn: Boolean = true) = LiveTranscription(gate = { gateOn }) { side, onEvent, onEnd ->
        RealtimeTranscriber(URL, "fixture-not-a-real-key", onEvent, {}, onEnd, dialer.forSide(side), gate = { gateOn }, readyTimeoutMs = 2_000, settleMs = 200)
    }

    private fun session(dialer: FakeDialer, gateOn: Boolean = true) = CallSessionCore { live(dialer, gateOn) }

    // ---------------- gate off: no socket ----------------

    @Test fun gateOffOpensNoSocket() {
        // v0.3.1: the production gate is ON (owner AC95ACF5, MIND 4f6ed956); "gate off => no socket" is still proven
        // with the gate injected off, through the same classes.
        assertTrue(ReleaseGate.REAL_AUDIO_NETWORK_ENABLED)
        val factoryCalls = AtomicInteger()
        val lt = LiveTranscription(gate = { false }) { _, _, _ -> factoryCalls.incrementAndGet(); null }
        assertFalse(lt.open(callActive = true) { _, _ -> })
        assertEquals(0, factoryCalls.get())
        // The transcriber itself refuses too, before any dial.
        val dialer = FakeDialer(); val ended = AtomicBoolean(false); val states = Collections.synchronizedList(ArrayList<String>())
        RealtimeTranscriber(URL, "fixture-not-a-real-key", {}, { states += it }, { ended.set(true) }, dialer, gate = { false }).start()
        assertEquals(0, dialer.dials.get()); assertTrue(ended.get()); assertEquals(listOf("socket:blocked_offline_release"), states.toList())
        // A whole call with the gate off: nothing is wired, the bubbles show the placeholder.
        val core = CallSessionCore { LiveTranscription(gate = { false }) { _, _, _ -> factoryCalls.incrementAndGet(); null } }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertNull(TranscriberWiring.sink)
        assertEquals(0, factoryCalls.get())
        val snap = JSONObject(CallScreenState.snapshot(gateOn = false))
        assertEquals(CallScreenState.PLACEHOLDER, snap.getJSONObject("far").getString("placeholder"))
        assertEquals(CallScreenState.PLACEHOLDER, snap.getJSONObject("me").getString("placeholder"))
        assertEquals("התמלול כבוי", snap.getString("notice"))
        core.callEnded()
    }

    @Test fun gateOnButNoKeyOpensNoSocket() {
        // Production gate, no stored key: the factory yields nothing, so no socket and a plain status line.
        val dialer = FakeDialer()
        val core = CallSessionCore { LiveTranscription { _, _, _ -> null } }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertNull(TranscriberWiring.sink); assertEquals(0, dialer.dials.get())
        // v0.4.0-b2 (owner ACED184E): the plain line names the consequence too (no words = no judging).
        assertEquals(CallScreenState.NO_KEY, JSONObject(CallScreenState.snapshot()).getString("status"))
        TranscriberWiring.route(PcmFrames.SIDE_FAR, ShortArray(320)) // no sink: dropped
        core.callEnded()
    }

    @Test fun noCallNoSocket() {
        val dialer = FakeDialer()
        assertFalse(live(dialer).open(callActive = false) { _, _ -> })
        Thread.sleep(50); assertEquals(0, dialer.dials.get())
    }

    // ---------------- network target ----------------

    @Test fun onlyThePinnedApiPlanRouteIsAllowed() {
        val h = MessageDigest.getInstance("SHA-256").digest("apiplan.example.test".toByteArray()).joinToString("") { "%02x".format(it) }
        val ok = "wss://apiplan.example.test/v1/audio/transcriptions/live?language=he&model=gpt-4o-transcribe"
        assertTrue(ApiPlanRoute.allowsFor(ok, h))
        assertTrue(ApiPlanRoute.allowsFor(ok.replace(".test/", ".test:443/"), h))
        listOf(
            ok.replace("wss://", "ws://"), ok.replace("wss://", "https://"), ok.replace("apiplan.", "evil."),
            ok.replace(".test/", ".test:8443/"), ok.replace("/live?", "/other?"), ok.replace("wss://", "wss://user@"),
            "$ok#x", "wss://127.0.0.1/v1/audio/transcriptions/live", "not a url",
        ).forEach { assertFalse(it, ApiPlanRoute.allowsFor(it, h)) }
        // The real route refuses any other host, without touching the network (dial returns before LiveSocket.open).
        assertFalse(ApiPlanRoute.allows(ok)); assertFalse(ApiPlanRoute.allows("ws://127.0.0.1:1/v1/audio/transcriptions/live"))
        assertTrue(ApiPlanRoute.dial(ok, "fixture-not-a-real-key") is RealtimeTranscriber.Dial.Failed)
        // A pinned open over plain ws:// is refused before any connect.
        assertTrue(LiveSocket.open("ws://127.0.0.1:9/x", "k", spkiPins = ApiPlanRoute.SPKI_PINS) is LiveSocket.Open.Failed)
        assertEquals(4, ApiPlanRoute.SPKI_PINS.size)
    }

    @Test fun pinMatchingIsSpkiSha256() {
        val spki = "fake-spki-bytes".toByteArray()
        val pin = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(spki))
        assertTrue(LiveSocket.pinMatches(listOf("other".toByteArray(), spki), setOf(pin)))
        assertFalse(LiveSocket.pinMatches(listOf("other".toByteArray()), setOf(pin)))
        assertFalse(LiveSocket.pinMatches(emptyList(), setOf(pin)))
    }

    // ---------------- every close path ----------------

    private fun openCall(dialer: FakeDialer): CallSessionCore {
        val core = session(dialer)
        core.callStarted(CallScreenState.Kind.VOIP)
        waitFor(2000, "two sockets") { dialer.conns.size == 2 && dialer.bySide.size == 2 }
        assertNotNull(TranscriberWiring.sink)
        TranscriberWiring.sink!!(PcmFrames.SIDE_ME, ShortArray(320) { 100 })
        TranscriberWiring.sink!!(PcmFrames.SIDE_FAR, ShortArray(320) { 200 })
        waitFor(2000, "audio sent per side") { dialer.conns.all { it.binary.get() >= 1 } }
        // Each side's frames went to that side's own socket.
        assertEquals(1, dialer.bySide.getValue(PcmFrames.SIDE_ME).binary.get()); assertEquals(1, dialer.bySide.getValue(PcmFrames.SIDE_FAR).binary.get())
        return core
    }

    @Test fun socketClosesOnCallEnd() {
        val d = FakeDialer(); val core = openCall(d)
        core.callEnded()
        waitFor(2000, "closed") { d.conns.all { it.closed.get() } }
        assertTrue(d.conns.all { c -> c.texts.contains("""{"type":"stop"}""") }) // graceful stop first
        assertNull(TranscriberWiring.sink)
    }

    @Test fun socketClosesOnError() {
        val d = FakeDialer(); val core = openCall(d)
        d.conns[0].inbox.add("""{"type":"error"}""") // one side fails -> both close
        waitFor(2000, "both closed") { d.conns.all { it.closed.get() } }
        assertEquals(LiveTranscription.Close.ERROR, core.transcription?.closeReason)
        core.callEnded()
    }

    @Test fun socketClosesOnCaptureCrash() {
        val d = FakeDialer(); val core = openCall(d)
        core.captureEnded("CAPTURE_READ_FAILED")
        waitFor(1000, "closed") { d.conns.all { it.closed.get() } }
        assertNull(core.transcription)
    }

    @Test fun socketClosesOnStopTapOrServiceStop() {
        val d = FakeDialer(); val core = openCall(d)
        core.stopped()
        waitFor(1000, "closed") { d.conns.all { it.closed.get() } }
        assertTrue(d.conns.none { c -> c.texts.contains("""{"type":"stop"}""") }) // hard close, no settle
    }

    @Test fun socketClosesOnProcessDeath() {
        val d = FakeDialer()
        val lt = live(d)
        assertTrue(lt.open(callActive = true) { _, _ -> })
        waitFor(2000, "two sockets") { d.conns.size == 2 }
        lt.close(LiveTranscription.Close.PROCESS_DEATH) // what the JVM shutdown hook calls
        waitFor(1000, "closed") { d.conns.all { it.closed.get() } }
        assertEquals(LiveTranscription.Close.PROCESS_DEATH, lt.closeReason)
        val src = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/stt/LiveTranscription.kt").readText()
        assertTrue(src.contains("Thread({ close(Close.PROCESS_DEATH) }"))
        assertTrue(src.contains("Runtime.getRuntime().addShutdownHook(hook)"))
        val svc = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/call/CallWatchService.kt").readText()
        assertTrue(svc.substringAfter("override fun onDestroy()").contains("core.stopped()"))
    }

    @Test fun eachSideHasItsOwnSessionAndBubbles() {
        val d = FakeDialer(); val core = openCall(d)
        d.bySide.getValue(PcmFrames.SIDE_ME).inbox.add("""{"type":"final","text":"שלום","start_ms":0,"end_ms":500}""")
        d.bySide.getValue(PcmFrames.SIDE_FAR).inbox.add("""{"type":"final","text":"היי","start_ms":0,"end_ms":400}""")
        waitFor(2000, "two turns") { CallScreenState.turnCount() == 2 }
        val snap = JSONObject(CallScreenState.snapshot(gateOn = true))
        assertEquals("שלום", snap.getJSONObject("me").getJSONArray("turns").getJSONObject(0).getString("text"))
        assertEquals("היי", snap.getJSONObject("far").getJSONArray("turns").getJSONObject(0).getString("text"))
        assertEquals("אני", snap.getJSONObject("me").getString("label")); assertEquals("הצד השני", snap.getJSONObject("far").getString("label"))
        assertEquals("מתמלל", snap.getString("notice"))
        core.callEnded()
        assertEquals(0, CallScreenState.turnCount()) // wiped when the call ends
    }

    // ---------------- transcript is screen-only ----------------

    @Test fun noTranscriptPersistencePath() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val screen = listOf("call/CallScreenState.kt", "call/CallScreenActivity.kt", "call/CallSessionCore.kt", "stt/LiveTranscription.kt",
            "stt/RealtimeTranscriber.kt", "stt/TranscriptParser.kt")
        val forbidden = listOf("SharedPreferences", "getSharedPreferences", "openFileOutput", "FileOutputStream", "FileWriter", "File(",
            "Room", "SQLite", "ContentResolver", "sendBroadcast", "Intent(", "putExtra", "Log.", "println", "clipboard", "DataStore")
        screen.forEach { f -> val s = File(main, f).readText()
            forbidden.filter { !(f.endsWith("CallScreenActivity.kt") && it == "Intent(") }.forEach { assertFalse("$f has $it", s.contains(it)) } }
        // The Activity's only Intent is the Stop action to its own service.
        assertEquals(1, Regex("Intent\\(").findAll(File(main, "call/CallScreenActivity.kt").readText()).count())
        // Nothing outside the screen path reads the transcript store, and the Genie Link never touches it.
        main.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val s = f.readText(); val rel = f.relativeTo(main).path
            if (rel.startsWith("link/") || rel.startsWith("diag/")) {
                listOf("CallScreenState", "LiveTranscription", "TranscriptEvent", "CallSessionCore").forEach { assertFalse("$rel references $it", s.contains(it)) }
            }
            if (s.contains("CallScreenState.snapshot")) assertTrue("$rel reads the transcript", rel == "call/CallScreenActivity.kt")
        }
        // The call screen's WebView cannot load or send anything.
        // v0.3.4 label move: the WebView is built by the shared CallScreenView (launcher + CallScreenActivity).
        val act = File(main, "call/CallScreenView.kt").readText()
        listOf("blockNetworkLoads = true", "FLAG_SECURE", "domStorageEnabled = false", "allowFileAccess = false").forEach { assertTrue(it, act.contains(it)) }
        val html = File(main.parentFile.parentFile.parentFile.parentFile, "assets/call/index.html").readText()
        assertTrue(html.contains("connect-src 'none'"))
        val js = File(main.parentFile.parentFile.parentFile.parentFile, "assets/call/client.js").readText()
        listOf("fetch", "XMLHttpRequest", "WebSocket", "localStorage", "sessionStorage", "indexedDB", "innerHTML").forEach { assertFalse(it, js.contains(it)) }
    }

    @Test fun framesLeaveThePhoneOnlyThroughTheGatedPinnedPath() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        // sendBinary is called in exactly one place: the transcriber's send loop.
        val senders = main.walkTopDown().filter { it.extension == "kt" && it.readText().contains(".sendBinary(") }.map { it.name }.toList()
        assertEquals(listOf("RealtimeTranscriber.kt"), senders)
        val tx = File(main, "stt/RealtimeTranscriber.kt").readText()
        assertTrue(tx.contains("private val dialer: Dialer = ApiPlanRoute"))
        assertTrue(tx.contains("private val gate: () -> Boolean = { ReleaseGate.REAL_AUDIO_NETWORK_ENABLED }"))
        // Production code never overrides the gate.
        main.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            assertFalse(f.name, Regex("gate\\s*=\\s*\\{\\s*true").containsMatchIn(f.readText()))
        }
        val svc = File(main, "call/CallWatchService.kt").readText()
        // v0.3.5 label move: the Live->Realtime fallback hook moved to LiveCall (CallSessionCore.liveState), so the Realtime
        // state callback is empty again (the v0.3.3 form); the dialer is still ApiPlanRoute.
        // v0.3.14 label move: the 4o socket now reports its states to its RolloverSide (reconnect on a drop).
        assertTrue(svc.contains("RealtimeTranscriber(url, k, onEvent, onState, onEnd, ApiPlanRoute)"))
        assertTrue(svc.contains("!ApiPlanRoute.allows(url)"))
    }

    // ---------------- consent, never-list, auto-start boundaries ----------------

    @Test fun consentNoticeAndStopAreAlwaysVisible() {
        // v0.3.1 requirement change ordered by the owner (AC95ACF5: no disclaimers): a small plain "מתמלל" chip while
        // live; Stop stays always visible.
        assertEquals("מתמלל", CallScreenState.notice(gateOn = true))
        assertEquals("התמלול כבוי", CallScreenState.notice(gateOn = false))
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val svc = File(main, "call/CallWatchService.kt").readText()
        assertTrue(svc.contains("setContentText(CallScreenState.notice())"))
        assertTrue(svc.contains("Notification.Action.Builder(null, \"עצור\", stop)"))
        // v0.3.4 label move: the Stop button is drawn by the shared screen (CallScreenView), wired by CallScreenActivity.
        assertTrue(File(main, "call/CallScreenView.kt").readText().contains("pill(\"עצור\""))
        assertTrue(File(main, "call/CallScreenActivity.kt").readText().contains("onStop = { stopThisCall(CallWatchService.STOP_CALL) }"))
    }

    @Test fun notThisCallStopsOnlyTheCurrentCall() {
        // CallWatchService.STOP_CALL -> endCall(byStop = true) -> machine.recorderFailed(): this call stays off,
        // the next call auto-starts. Same CallStateMachine instance the service uses.
        val m = com.fire17.livecalltx.call.CallStateMachine()
        var t = 0L
        fun ev(e: com.fire17.livecalltx.call.CallEvent) = m.onEvent(e, t)
        val cell = { s: com.fire17.livecalltx.call.CellState -> ev(com.fire17.livecalltx.call.CallEvent.Cellular(s)) }
        assertTrue(cell(com.fire17.livecalltx.call.CellState.OFFHOOK).any { it is com.fire17.livecalltx.call.CallAction.Start })
        m.recorderFailed() // "לא בשיחה הזו"
        t += 1_000; assertTrue(cell(com.fire17.livecalltx.call.CellState.OFFHOOK).none { it is com.fire17.livecalltx.call.CallAction.Start })
        t += 1_000; cell(com.fire17.livecalltx.call.CellState.IDLE)
        t += 10_000; assertTrue("next cellular call starts again", cell(com.fire17.livecalltx.call.CellState.OFFHOOK).any { it is com.fire17.livecalltx.call.CallAction.Start })
        t += 1_000; cell(com.fire17.livecalltx.call.CellState.IDLE)
        // An app (VoIP) call: stopped for this call, back on for the next one.
        t += 10_000; ev(com.fire17.livecalltx.call.CallEvent.AudioMode(true))
        t += 2_000; assertTrue(ev(com.fire17.livecalltx.call.CallEvent.Tick).any { it is com.fire17.livecalltx.call.CallAction.Start })
        m.recorderFailed()
        t += 5_000; assertTrue(ev(com.fire17.livecalltx.call.CallEvent.Tick).none { it is com.fire17.livecalltx.call.CallAction.Start })
        t += 1_000; ev(com.fire17.livecalltx.call.CallEvent.AudioMode(false))
        t += 10_000; ev(com.fire17.livecalltx.call.CallEvent.AudioMode(true))
        t += 2_000; assertTrue("next app call starts again", ev(com.fire17.livecalltx.call.CallEvent.Tick).any { it is com.fire17.livecalltx.call.CallAction.Start })
    }

    @Test fun notThisCallButtonAndGlobalSwitchAreWired() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val act = File(main, "call/CallScreenActivity.kt").readText()
        // v0.3.4 label move: buttons drawn by CallScreenView, actions wired here.
        assertTrue(act.contains("onNotThisCall = { stopThisCall(CallWatchService.NOT_THIS_CALL) }"))
        assertTrue(act.contains("onStop = { stopThisCall(CallWatchService.STOP_CALL) }"))
        val view = File(main, "call/CallScreenView.kt").readText()
        assertTrue(view.contains("pill(\"לא בשיחה הזו\"")); assertTrue(view.contains("pill(\"עצור\""))
        assertEquals(1, Regex("Intent\\(").findAll(act).count()) // one stop intent builder, two buttons
        val svc = File(main, "call/CallWatchService.kt").readText()
        assertTrue(svc.contains("STOP_CALL -> { endCall(byStop = true, reason = \"STOP_TAP\"); return START_STICKY }"))
        assertTrue(svc.contains("NOT_THIS_CALL -> { endCall(byStop = true, reason = \"NOT_THIS_CALL\"); return START_STICKY }"))
        assertTrue(svc.contains("if (byStop) machine.recorderFailed()"))
        assertTrue(svc.contains("Notification.Action.Builder(null, \"לא בשיחה הזו\","))
        // The global switch can be turned back on from the app.
        // v0.3.4 label move: the global auto-start switch moved to Settings → שיחות.
        val settings = File(main, "ui/SettingsActivity.kt").readText()
        assertTrue(settings.contains("com.fire17.livecalltx.call.AutoStart.setEnabled(this@SettingsActivity, on)"))
        // The never-list is gone (nothing unwired ships).
        main.walkTopDown().filter { it.extension == "kt" }.forEach { assertFalse(it.name, it.readText().contains("NeverList")) }
    }

    @Test fun autoStartUsesNoDialerNumbersOrCallLog() {
        val project = File(System.getProperty("lctx.project"))
        val call = File(project, "src/main/java/com/fire17/livecalltx/call")
        listOf("CallWatchService.kt", "CallScreenActivity.kt", "CallSessionCore.kt", "BootReceiver.kt", "CallScreenState.kt").forEach { n ->
            val s = File(call, n).readText()
            listOf("EXTRA_INCOMING_NUMBER", "getLine1Number", "CallLog", "ContactsContract", "phoneNumber", "RoleManager", "READ_CALL_LOG", "READ_CONTACTS")
                .forEach { assertFalse("$n has $it", s.contains(it)) }
        }
        val svc = File(call, "CallWatchService.kt").readText()
        assertTrue(svc.contains("TelephonyCallback.CallStateListener")); assertTrue(svc.contains("addOnModeChangedListener"))
        val manifest = File(project, "src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".call.CallWatchService\" android:exported=\"false\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"microphone|specialUse\""))
        assertTrue(manifest.contains("android.intent.action.MY_PACKAGE_REPLACED"))
        assertFalse(manifest.contains("BOOT_COMPLETED"))
    }
}
