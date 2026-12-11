package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.EngineStatus
import com.fire17.livecalltx.stt.Endpoint
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.TranscriptEvent
import com.fire17.livecalltx.stt.TranscriptParser
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** v0.3.4 Realtime | Live: one query arg on the pinned route; the screen shows the engine the server CONFIRMS. */
class EngineTest {
    @After fun clean() { CallScreenState.clear(); DiagStore.reset() }

    /** v0.3.5 (coordinator: "remove that arg from Endpoint"): Live 1.1 is its own WebRTC path (LiveCallTest), so the
     * Realtime URL never carries an engine arg; the pin is unchanged. */
    @Test fun realtimeUrlHasNoEngineArgAndKeepsThePin() {
        val rt = Endpoint.live("apiplan.example.test")
        assertFalse(rt.contains("engine="))
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        assertFalse(File(main, "stt/Endpoint.kt").readText().contains("engine"))
        val h = MessageDigest.getInstance("SHA-256").digest("apiplan.example.test".toByteArray()).joinToString("") { "%02x".format(it) }
        assertTrue(ApiPlanRoute.allowsFor(rt, h))
        assertFalse(ApiPlanRoute.allowsFor(rt.replace("/live?", "/live-1.1?"), h))
    }

    @Test fun readyWithoutEchoShowsRealtimeAndTheLine() {
        assertEquals(EngineStatus.Engine.REALTIME to EngineStatus.NOT_AVAILABLE, EngineStatus.resolve(true, null))
        assertEquals(EngineStatus.Engine.REALTIME to EngineStatus.NOT_AVAILABLE, EngineStatus.resolve(true, "gpt-4o-transcribe"))
        assertEquals(EngineStatus.Engine.LIVE to null, EngineStatus.resolve(true, "live-1.1"))
        assertEquals(EngineStatus.Engine.REALTIME to null, EngineStatus.resolve(false, "live-1.1")) // Realtime chosen: no line
        assertEquals("Live עוד לא זמין בשרת – פועל Realtime", EngineStatus.NOT_AVAILABLE)
        val p = TranscriptParser()
        assertEquals(TranscriptEvent.Ready, p.parse("""{"type":"ready"}"""))
        assertEquals(TranscriptEvent.ReadyEngine("live-1.1"), p.parse("""{"type":"ready","engine":"live-1.1"}"""))
        assertEquals(TranscriptEvent.ReadyEngine("gpt-4o-transcribe"), p.parse("""{"type":"ready","model":"gpt-4o-transcribe"}"""))
    }

    private fun screenWith(readyJson: String, wantLive: Boolean): JSONObject {
        // No socket in a JVM test: the factory opens nothing; the ready event is fed through the session's own path.
        val core = CallSessionCore({ wantLive }) { LiveTranscription(gate = { true }) { _, _, _ -> null } }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertEquals(wantLive, core.transcription!!.wantLive)
        core.deliverForTest(0, TranscriptParser().parse(readyJson)!!)
        return JSONObject(CallScreenState.snapshot(gateOn = true))
    }

    @Test fun headerChipShowsTheConfirmedEngineAndDiagHasIt() {
        val noEcho = screenWith("""{"type":"ready"}""", wantLive = true)
        assertEquals("Realtime", noEcho.getString("engine")); assertEquals(EngineStatus.NOT_AVAILABLE, noEcho.getString("engineLine"))
        assertEquals("REALTIME", LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer").getString("engine_active"))
        CallScreenState.clear(); DiagStore.reset()
        val echo = screenWith("""{"type":"ready","engine":"live-1.1"}""", wantLive = true)
        assertEquals("Live", echo.getString("engine")); assertEquals("", echo.getString("engineLine"))
        assertEquals("LIVE", LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer").getString("engine_active"))
    }

    @Test fun fallbackAndSwitchAreWired() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val svc = File(main, "call/CallWatchService.kt").readText()
        // v0.3.6 (owner's order ACD24339/AC812DF3): every Live state goes to the session (banner + per-side diag); the
        // sides are staggered; a failure is SHOWN and never switches to Realtime by itself; "נתק Live" is wired.
        // v0.3.14 label move: each engine session is built by engineSession() for RolloverSide; its states go to the
        // rollover wrapper (which forwards them to core.liveState), so the session gets `onState`.
        assertTrue(svc.contains("LiveCall(side, host, k, onEvent, onState, onEnd, WebRtcPeer.factory(this),"))
        assertTrue(svc.contains("{ st -> main.post { core.liveState(lt, side, st) } }, onEnd, LiveCall.Timer.DEFAULT,"))
        // v0.3.11 label move: both Live constructions now also pass the person's instructions (same stagger wiring).
        assertEquals(2, Regex(Regex.escape("waitTurn = if (me) lt.liveTurn else null, releaseTurn = if (me) null else lt.liveTurn,\n")).findAll(svc).count())
        assertEquals(2, Regex(Regex.escape("instructions = LiveInstructions.get(this))")).findAll(svc).count())
        // v0.3.7: the Mac (Codex) route is the default Live route; APIPlan (ישיר) is kept.
        assertTrue(svc.contains("if (lt.wantLive && LiveRoute.get(this, side) == LiveRoute.MAC) {"))   // v0.3.9: per side
        assertTrue(svc.contains("ENGINE_CHANGED -> { if (inCall) core.engineChanged(); return START_STICKY }"))
        assertTrue(svc.contains("DISCONNECT_LIVE -> { if (inCall) core.disconnectLive(); return START_STICKY }"))
        val core = File(main, "call/CallSessionCore.kt").readText()
        assertTrue(core.contains("val live = wantLive() && !liveCutByUser"))
        assertFalse(core.contains("fallBack")); assertFalse(core.contains("fellBack"))
        // No new host, path or model string in the network code.
        listOf("stt/ApiPlanRoute.kt", "stt/LiveSocket.kt").forEach { assertFalse(it, File(main, it).readText().contains("live-1.1")) }
    }
}
