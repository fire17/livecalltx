package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallSignals
import com.fire17.livecalltx.call.CallStateMachine
import com.fire17.livecalltx.call.CallAction
import com.fire17.livecalltx.call.CaptureHub
import com.fire17.livecalltx.call.CellState
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.tap.CallAudioTap
import com.fire17.livecalltx.shizu.tap.PcmFrames
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * v0.3.1: ONE capture owner (CaptureHub), the early-stop root cause (CallSignals), and end-reason labels.
 * v0.3.0 field readback: the watcher's session ran, then the visualizer's own CallAudioTap.start() hit the shell's
 * "A recording session is already active" (IllegalStateException) and fell back to the mic (YELLOW).
 */
class CaptureOwnerTest {
    @Before @After fun clean() { CaptureHub.resetForTests(); DiagStore.reset() }

    private val cellularPlan = RecordingPlan(CapturePlan.AudioRecord(2), CapturePlan.AudioRecord(3))

    private class FakeStarter(val plan: RecordingPlan) : CaptureHub.Starter {
        val starts = AtomicInteger(); val stops = AtomicInteger()
        var listener: CallAudioTap.Listener? = null
        override suspend fun choose() = CallAudioTap.Choice(plan, ShellPolicy.shapeOf(plan)!!)
        override suspend fun start(choice: CallAudioTap.Choice, listener: CallAudioTap.Listener): CaptureHub.Handle {
            starts.incrementAndGet(); this.listener = listener
            return CaptureHub.Handle { stops.incrementAndGet(); listener.onEnded("STOPPED") }
        }
        fun frame(side: Int, amp: Short) = listener!!.onFrame(PcmFrames.Frame(side, 0, ShortArray(800) { amp }))
    }

    private class Levels : CaptureHub.Viewer {
        val levels: MutableList<Pair<Int, Double>> = Collections.synchronizedList(ArrayList())
        val ended: MutableList<String> = Collections.synchronizedList(ArrayList())
        override fun onLevel(side: Int, db: Double, silenced: Boolean) { levels += side to db }
        override fun onEnded(reason: String) { ended += reason }
    }

    @Test fun viewerDuringWatcherSessionNeverStartsASecondCapture() = runBlocking {
        val s = FakeStarter(cellularPlan)
        val watcher = Levels(); val viz = Levels()
        assertEquals(CaptureHub.Outcome.STARTED, CaptureHub.startOrAttach(CaptureHub.Owner.WATCHER, "CONNECTED", watcher, s))
        assertEquals(CaptureHub.Outcome.ATTACHED, CaptureHub.startOrAttach(CaptureHub.Owner.VISUALIZER, "CONNECTED", viz, s))
        assertEquals(1, s.starts.get())
        s.frame(PcmFrames.SIDE_FAR, 3000); s.frame(PcmFrames.SIDE_ME, 1000)
        // The viewer shows the session's levels, both sides.
        assertEquals(setOf(PcmFrames.SIDE_FAR, PcmFrames.SIDE_ME), viz.levels.map { it.first }.toSet())
        assertEquals(watcher.levels.size, viz.levels.size)
        // The viewer leaving does not stop the watcher's session.
        CaptureHub.detach(viz); CaptureHub.stop(CaptureHub.Owner.VISUALIZER)
        assertEquals(0, s.stops.get()); assertTrue(CaptureHub.isLive)
        val viz2 = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals("WATCHER", viz2.getString("owner")); assertEquals("VIEWER_ATTACHED", viz2.getString("viewer"))
        assertEquals("CELLULAR", viz2.getString("call_kind")); assertEquals("UPLINK_DOWNLINK", viz2.getString("plan_shape"))
        CaptureHub.stop(null)
        assertEquals(1, s.stops.get()); assertFalse(CaptureHub.isLive); assertEquals(listOf("STOPPED"), watcher.ended.toList())
    }

    @Test fun noSessionMeansExactlyOneStart() = runBlocking {
        val s = FakeStarter(cellularPlan)
        val viz = Levels()
        assertEquals(CaptureHub.Outcome.STARTED, CaptureHub.startOrAttach(CaptureHub.Owner.VISUALIZER, "CONNECTED", viz, s))
        assertEquals(1, s.starts.get())
        // The call watcher arriving later adopts the visualizer's session instead of starting another.
        val watcher = Levels()
        assertEquals(CaptureHub.Outcome.ATTACHED, CaptureHub.startOrAttach(CaptureHub.Owner.WATCHER, "CONNECTED", watcher, s))
        assertEquals(1, s.starts.get()); assertEquals(CaptureHub.Owner.WATCHER, CaptureHub.owner)
        // So the visualizer leaving can no longer stop the call's capture.
        CaptureHub.stop(CaptureHub.Owner.VISUALIZER); assertEquals(0, s.stops.get())
        CaptureHub.stop(CaptureHub.Owner.WATCHER); assertEquals(1, s.stops.get())
        assertEquals(CaptureHub.Outcome.STARTED, CaptureHub.startOrAttach(CaptureHub.Owner.WATCHER, "CONNECTED", Levels(), s))
        assertEquals(2, s.starts.get())
    }

    @Test fun captureAudioTapStartIsCalledFromExactlyOneClass() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val callers = main.walkTopDown().filter { it.extension == "kt" && it.readText().contains("CallAudioTap.start(") }.map { it.name }.toList()
        assertEquals(listOf("CaptureHub.kt"), callers)
        listOf("call/CallWatchService.kt", "viz/FarSideVisualizerActivity.kt").forEach {
            assertTrue(it, File(main, it).readText().contains("CaptureHub.startOrAttach("))
        }
        // The yellow app fallback is only for "Shizuku not installed / not running".
        val viz = File(main, "viz/FarSideVisualizerActivity.kt").readText()
        assertEquals(1, Regex("startFallback\\(\\); return@launch").findAll(viz).count())
        assertTrue(viz.contains("state == CallAudioTap.ShizukuState.NOT_INSTALLED || state == CallAudioTap.ShizukuState.NOT_RUNNING"))
    }

    // ---------------- early stop (2.9 s session while still OFFHOOK) ----------------

    @Test fun cellularCallOver10sWithModeFlickerIsNotStopped_noTelephony() {
        val m = CallStateMachine(); val sig = CallSignals(m)
        var t = 0L; val stops = ArrayList<CallAction>()
        fun take(o: CallSignals.Out) { stops += o.actions.filterIsInstance<CallAction.Stop>() }
        sig.mode(1, t)                                         // RINGTONE
        t += 2_000; val start = sig.mode(2, t)                 // IN_CALL -> start
        assertTrue(start.actions.any { it is CallAction.Start })
        // v0.3.0 killer: the mode flickers to NORMAL / IN_COMMUNICATION a few seconds in, while the call goes on.
        t += 2_900; take(sig.mode(0, t)); t += 400; take(sig.tick(t)); t += 200; take(sig.mode(2, t))
        t += 1_000; take(sig.mode(3, t)); t += 500; take(sig.mode(2, t))
        while (t < 15_000) { t += 500; take(sig.tick(t)) }
        assertTrue("no spurious stop in a >10 s call: $stops", stops.isEmpty())
        assertNotNull(m.recording)
        // The real end: out of a call for >= 3 s.
        t += 100; take(sig.mode(0, t)); t += 3_100; val end = sig.tick(t); take(end)
        assertEquals(1, stops.size); assertEquals("CALL_ENDED_MODE", end.stopReason)
    }

    @Test fun cellularCallOver10sWithTelephonyIgnoresTheMode() {
        val m = CallStateMachine(); val sig = CallSignals(m); sig.hasTelephony = true
        var t = 0L
        assertTrue(sig.telephony(CellState.OFFHOOK, t).actions.any { it is CallAction.Start })
        val stops = ArrayList<CallAction>()
        listOf(0, 3, 0, 2, 0).forEach { mode -> t += 700; stops += sig.mode(mode, t).actions.filterIsInstance<CallAction.Stop>() }
        while (t < 12_000) { t += 500; stops += sig.tick(t).actions.filterIsInstance<CallAction.Stop>() }
        assertTrue(stops.isEmpty()); assertNotNull(m.recording)
        val end = sig.telephony(CellState.IDLE, t + 1)
        assertTrue(end.actions.any { it is CallAction.Stop }); assertEquals("CALL_ENDED", end.stopReason)
    }

    @Test fun permissionGrantNeverRestartsTheWatcherDuringACall() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val act = File(main, "ui/MainActivity.kt").readText()
        assertFalse("v0.3.0 restarted the watcher (stopService) on grant", act.substringAfter("override fun onRequestPermissionsResult").substringBefore("companion object").contains("stopService("))
        assertTrue(act.contains("setAction(com.fire17.livecalltx.call.CallWatchService.PHONE_GRANTED)"))
        val svc = File(main, "call/CallWatchService.kt").readText()
        assertTrue(svc.contains("PHONE_GRANTED -> { registerTelephony(); return START_STICKY }"))
        // The visualizer leaving stops only a session it started itself.
        val viz = File(main, "viz/FarSideVisualizerActivity.kt").readText()
        assertTrue(viz.contains("if (ownsSession && CaptureHub.owner == CaptureHub.Owner.VISUALIZER)"))
    }

    @Test fun everySessionEndRecordsAFixedReason() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val svc = File(main, "call/CallWatchService.kt").readText()
        assertTrue(svc.contains("DiagStore.vizEndReason(reason)"))
        listOf("\"STOP_TAP\"", "\"NOT_THIS_CALL\"", "\"SERVICE_DESTROYED\"", "out.stopReason ?: \"CALL_ENDED\"").forEach { assertTrue(it, svc.contains(it)) }
        assertTrue(File(main, "viz/FarSideVisualizerActivity.kt").readText().contains("DiagStore.vizEndReason(\"VIEWER_PAUSE\")"))
        DiagStore.vizBegin(1); DiagStore.vizEndReason("NOT_THIS_CALL")
        assertEquals("NOT_THIS_CALL", LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer").getString("end_reason"))
        DiagStore.vizEndReason("free text +972541234567")
        assertEquals("OTHER", LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer").getString("end_reason"))
    }

    @Test fun mainTitleIsNotLab() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx")
        val act = File(main, "ui/MainActivity.kt").readText()
        // v0.3.4 label move: the app title is the window title constant; no "מעבדה", no debug buttons on the one screen.
        // v0.4.0 requirement change: the app is now "מגן שיחות" (fraud shield), separate applicationId.
        assertTrue(act.contains("val text = \"מגן שיחות\";")); assertFalse(act.contains("מעבדה"))
        listOf("\"Demo\"", "ויזואלייזר", "מסך שיחה חיה", "A11Y:", "UiState.source").forEach { assertFalse(it, act.contains(it)) }
        assertTrue(File(main, "ui/SettingsActivity.kt").readText().contains("ניסויי: סיווג משוער לאחר כיול"))
    }
}
