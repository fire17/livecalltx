package com.fire17.livecalltx

import android.os.IBinder
import com.fire17.livecalltx.shizu.IRecordingCallback
import com.fire17.livecalltx.shizu.data.recording.CapturePlan
import com.fire17.livecalltx.shizu.data.recording.RecordingFailure
import com.fire17.livecalltx.shizu.data.recording.RecordingPlan
import com.fire17.livecalltx.shizu.services.shell.ShellPolicy
import com.fire17.livecalltx.shizu.services.shell.VoipAudioMode
import com.fire17.livecalltx.shizu.services.shell.recording.ShellRecordingEngine
import com.fire17.livecalltx.shizu.services.shell.recording.capture.IAudioCapture
import com.fire17.livecalltx.shizu.services.shell.recording.capture.PolicyRegistrar
import com.fire17.livecalltx.shizu.services.shell.recording.capture.PolicySession
import com.fire17.livecalltx.shizu.tap.PcmFrames
import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.WritableByteChannel
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * v0.2.1 (all call types): the two plan shapes, the VoIP audio-mode gate, the mid-session watchdog and the AudioPolicy
 * lifecycle, driven through the REAL ShellRecordingEngine and PolicySession with fake mode / registrar / captures.
 */
class ShizuVoipTest {
    // MediaRecorder.AudioSource values
    private val MIC = 1; private val UP = 2; private val DOWN = 3; private val CALL = 4; private val REC = 6; private val COMM = 7; private val SUBMIX = 8

    private val cellular = RecordingPlan(CapturePlan.AudioRecord(UP), CapturePlan.AudioRecord(DOWN))
    private val voip = RecordingPlan(CapturePlan.AudioRecord(COMM), CapturePlan.AudioPlayback)

    // ---------------- fakes ----------------

    /** Counts register / createSink / unregister; can fail createSink. */
    private class FakeRegistrar(val failSink: Boolean = false) : PolicyRegistrar<Any, String> {
        val registered = AtomicInteger(); val unregistered = AtomicInteger(); val live = AtomicInteger()
        override fun register(): Any { registered.incrementAndGet(); live.incrementAndGet(); return Any() }
        override fun createSink(policy: Any): String { if (failSink) throw IllegalStateException("AudioRecord build failed"); return "sink" }
        override fun unregister(policy: Any) { unregistered.incrementAndGet(); live.decrementAndGet() }
    }

    /** An AudioRecord-like capture: 20 ms blocks of a tone; read() can be told to fail. */
    private open class FakeCapture<T : CapturePlan>(override val plan: T) : IAudioCapture<T> {
        val failRead = AtomicBoolean(false); val started = AtomicBoolean(false); val stopped = AtomicBoolean(false)
        override fun start() { started.set(true) }
        override fun read(buffer: ByteBuffer, size: Int): Int {
            Thread.sleep(20)
            if (failRead.get()) return -3 // AudioRecord.ERROR_INVALID_OPERATION
            var i = 0
            while (i + 1 < size) { buffer.putShort(i, 1200); i += 2 }
            return size
        }
        override fun stop() { stopped.set(true) }
        override fun isCaptureSilenced() = false
    }

    /** The playback side: the same AudioPolicy lifecycle as AudioPlaybackCapture (open on start, release on stop). */
    private class FakePlaybackCapture(plan: CapturePlan.AudioPlayback, val session: PolicySession<Any, String>, val failStart: Boolean = false) :
        FakeCapture<CapturePlan.AudioPlayback>(plan) {
        override fun start() { session.open(); if (failStart) throw IllegalStateException("startRecording failed"); started.set(true) }
        override fun stop() { try { super.stop() } finally { session.release() } }
    }

    private class Callback : IRecordingCallback {
        val failures: MutableList<RecordingFailure> = Collections.synchronizedList(ArrayList())
        override fun onRecordingFailure(error: RecordingFailure) { failures += error }
        override fun asBinder(): IBinder? = null
    }

    private class Sink : WritableByteChannel {
        val bytes = AtomicLong(); val open = AtomicBoolean(true)
        override fun write(src: ByteBuffer): Int { val n = src.remaining(); src.position(src.limit()); bytes.addAndGet(n.toLong()); return n }
        override fun isOpen() = open.get()
        override fun close() { open.set(false) }
    }

    private class Rig(mode: Int?, sdk: Int = 35, val registrar: FakeRegistrar = FakeRegistrar(), failPlaybackStart: Boolean = false, intervalMs: Long = 100) {
        val mode = AtomicInteger(mode ?: -99)
        val factoryCalls = AtomicInteger()
        /** mode value -> how many times the engine read it (the watchdog reads once per interval). */
        val modeReads = java.util.concurrent.ConcurrentHashMap<Int, AtomicInteger>()
        fun reads(m: Int) = modeReads[m]?.get() ?: 0
        val session = PolicySession(registrar)
        val mic = AtomicBoolean(false)
        var record: FakeCapture<CapturePlan.AudioRecord>? = null
        val pipeClosed = AtomicBoolean(false)
        val sink = Sink(); val callback = Callback()
        val engine = ShellRecordingEngine(
            modeSource = { this.mode.get().also { m -> modeReads.computeIfAbsent(m) { AtomicInteger() }.incrementAndGet() }.takeIf { it != -99 } },
            sdkInt = sdk,
            watchdogIntervalMs = intervalMs,
            captureFactory = { plan ->
                factoryCalls.incrementAndGet()
                when (plan) {
                    is CapturePlan.AudioPlayback -> FakePlaybackCapture(plan, session, failPlaybackStart)
                    is CapturePlan.AudioRecord -> FakeCapture(plan).also { record = it }
                }
            },
        )
        fun start(plan: RecordingPlan) = engine.startSession(Closeable { pipeClosed.set(true) }, { sink }, plan, callback)
        fun waitFor(timeoutMs: Long, cond: () -> Boolean): Long {
            val t0 = System.nanoTime()
            while (!cond()) { if ((System.nanoTime() - t0) / 1_000_000 > timeoutMs) fail("condition not met in $timeoutMs ms"); Thread.sleep(5) }
            return (System.nanoTime() - t0) / 1_000_000
        }
    }

    // ---------------- (f) exactly two shapes ----------------

    @Test fun policyAllowsExactlyTheTwoShapes() {
        assertEquals(ShellPolicy.Shape.UPLINK_DOWNLINK, ShellPolicy.shapeOf(cellular))
        assertEquals(ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK, ShellPolicy.shapeOf(voip))
        assertEquals("CELLULAR", ShellPolicy.Shape.UPLINK_DOWNLINK.callKind); assertEquals("VOIP", ShellPolicy.Shape.VOICE_COMMUNICATION_PLAYBACK.callKind)
        val pb = CapturePlan.AudioPlayback
        fun r(s: Int) = CapturePlan.AudioRecord(s)
        val refused = listOf(
            RecordingPlan(r(UP), null), RecordingPlan(r(DOWN), null), RecordingPlan(r(COMM), null), RecordingPlan(pb, null),
            RecordingPlan(r(DOWN), r(UP)), RecordingPlan(r(UP), r(UP)), RecordingPlan(r(DOWN), r(DOWN)),
            RecordingPlan(r(UP), pb), RecordingPlan(r(DOWN), pb), RecordingPlan(pb, r(COMM)), RecordingPlan(pb, pb),
            RecordingPlan(r(COMM), r(DOWN)), RecordingPlan(r(COMM), r(UP)), RecordingPlan(r(COMM), r(COMM)),
            RecordingPlan(r(MIC), r(DOWN)), RecordingPlan(r(REC), r(DOWN)), RecordingPlan(r(REC), pb), RecordingPlan(r(MIC), pb),
            RecordingPlan(r(CALL), null), RecordingPlan(r(SUBMIX), null), RecordingPlan(r(SUBMIX), pb), RecordingPlan(r(UP), r(SUBMIX)),
            RecordingPlan(r(0), r(DOWN)), RecordingPlan(r(-1), pb))
        refused.forEach { assertNull(it.toString(), ShellPolicy.shapeOf(it)); assertFalse(ShellPolicy.allows(it)) }
        assertTrue(ShellPolicy.allows(cellular)); assertTrue(ShellPolicy.allows(voip))
    }

    @Test fun refusedShapeNeverCreatesACapture() {
        val rig = Rig(VoipAudioMode.MODE_IN_COMMUNICATION)
        rig.start(RecordingPlan(CapturePlan.AudioRecord(SUBMIX), CapturePlan.AudioPlayback))
        assertEquals(listOf(RecordingFailure.CAPTURE_START_FAILED), rig.callback.failures.toList())
        assertEquals(0, rig.factoryCalls.get()); assertEquals(0, rig.registrar.registered.get()); assertTrue(rig.pipeClosed.get())
    }

    // ---------------- (a) VoIP refused outside a VoIP call ----------------

    @Test fun voipShapeRefusedWhenModeIsNormal() {
        listOf(VoipAudioMode.MODE_NORMAL, VoipAudioMode.MODE_IN_CALL, 1 /* RINGTONE */).forEach { mode ->
            val rig = Rig(mode)
            rig.start(voip)
            assertEquals(listOf(RecordingFailure.NOT_IN_VOIP_CALL), rig.callback.failures.toList())
            assertEquals("no capture built", 0, rig.factoryCalls.get())
            assertEquals("no policy registered", 0, rig.registrar.registered.get())
            assertTrue(rig.pipeClosed.get()); assertEquals(0L, rig.sink.bytes.get())
        }
        val unreadable = Rig(null); unreadable.start(voip)
        assertEquals(listOf(RecordingFailure.AUDIO_MODE_UNREADABLE), unreadable.callback.failures.toList())
        assertEquals(0, unreadable.registrar.registered.get())
        val old = Rig(VoipAudioMode.MODE_IN_COMMUNICATION, sdk = 33); old.start(voip) // playback capture needs Android 14
        assertEquals(listOf(RecordingFailure.CAPTURE_START_FAILED), old.callback.failures.toList())
        assertEquals(0, old.registrar.registered.get())
    }

    @Test fun voipModeRuleMatchesUpstream() {
        assertTrue(VoipAudioMode.isVoip(3, 35)); assertTrue(VoipAudioMode.isVoip(6, 33)); assertFalse(VoipAudioMode.isVoip(6, 32))
        listOf(null, 0, 1, 2, 4, 5, -1, -2).forEach { assertFalse("$it", VoipAudioMode.isVoip(it, 35)) }
    }

    @Test fun cellularShapeIgnoresTheAudioModeAndHasNoPolicy() {
        val rig = Rig(VoipAudioMode.MODE_NORMAL)
        rig.start(cellular)
        rig.waitFor(2000) { rig.sink.bytes.get() > 0 }
        rig.engine.stop()
        assertTrue(rig.callback.failures.isEmpty()); assertEquals(0, rig.registrar.registered.get()); assertTrue(rig.pipeClosed.get())
    }

    // ---------------- (b) unregistered after a normal stop ----------------

    @Test fun policyUnregisteredAfterNormalStop() {
        val rig = Rig(VoipAudioMode.MODE_IN_COMMUNICATION)
        rig.start(voip)
        rig.waitFor(2000) { rig.sink.bytes.get() >= 2L * (PcmFrames.HEADER_BYTES + 640) }
        assertEquals(1, rig.registrar.registered.get()); assertTrue(rig.session.isRegistered)
        rig.engine.stop()
        assertEquals(1, rig.registrar.unregistered.get()); assertEquals(0, rig.registrar.live.get()); assertFalse(rig.session.isRegistered)
        rig.engine.stop() // idempotent
        assertEquals(1, rig.registrar.unregistered.get())
        assertTrue(rig.callback.failures.isEmpty()); assertTrue(rig.pipeClosed.get())
    }

    // ---------------- (c) unregistered after a crash in the capture loop ----------------

    @Test fun policyUnregisteredAfterCaptureLoopCrash() {
        val rig = Rig(VoipAudioMode.MODE_IN_COMMUNICATION)
        rig.start(voip)
        rig.waitFor(2000) { rig.sink.bytes.get() > 0 }
        rig.record!!.failRead.set(true) // primary read() now returns an AudioRecord error -> the loop throws
        rig.waitFor(3000) { rig.registrar.unregistered.get() == 1 }
        assertEquals(0, rig.registrar.live.get())
        assertEquals(RecordingFailure.CAPTURE_READ_FAILED, rig.callback.failures.first())
        rig.waitFor(3000) { rig.pipeClosed.get() }
    }

    // ---------------- (d) unregistered after a failed start ----------------

    @Test fun policyUnregisteredWhenSinkCreationFails() {
        // register OK, then the AudioRecord sink build throws: PolicySession unregisters before rethrowing.
        val registrar = FakeRegistrar(failSink = true)
        val rig = Rig(VoipAudioMode.MODE_IN_COMMUNICATION, registrar = registrar)
        rig.start(voip)
        assertEquals(1, registrar.registered.get()); assertEquals(1, registrar.unregistered.get()); assertEquals(0, registrar.live.get())
        assertEquals(listOf(RecordingFailure.CAPTURE_START_FAILED), rig.callback.failures.toList())
        assertTrue(rig.pipeClosed.get())
    }

    @Test fun policyUnregisteredWhenStartFailsAfterRegistering() {
        // the sink is created, then startRecording() throws: the engine's start-failure stop() releases the policy.
        val rig = Rig(VoipAudioMode.MODE_IN_COMMUNICATION, failPlaybackStart = true)
        rig.start(voip)
        assertEquals(1, rig.registrar.registered.get()); assertEquals(1, rig.registrar.unregistered.get()); assertEquals(0, rig.registrar.live.get())
        assertEquals(listOf(RecordingFailure.CAPTURE_START_FAILED), rig.callback.failures.toList())
    }

    @Test fun policySessionDirect() {
        val ok = FakeRegistrar(); val s = PolicySession(ok)
        assertEquals("sink", s.open()); assertTrue(s.isRegistered)
        assertThrows(IllegalStateException::class.java) { s.open() } // never two policies at once
        assertEquals(1, ok.registered.get())
        s.release(); s.release()
        assertEquals(1, ok.unregistered.get()); assertFalse(s.isRegistered)
        val bad = FakeRegistrar(failSink = true); val b = PolicySession(bad)
        assertThrows(IllegalStateException::class.java) { b.open() }
        assertEquals(1, bad.unregistered.get()); assertFalse(b.isRegistered)
        val failingReg = object : PolicyRegistrar<Any, String> {
            override fun register(): Any = throw IllegalStateException("register failed")
            override fun createSink(policy: Any) = "x"
            override fun unregister(policy: Any) = fail("nothing was registered")
        }
        assertThrows(IllegalStateException::class.java) { PolicySession(failingReg).open() }
    }

    // ---------------- (e) mid-session watchdog ----------------

    @Test fun voipCallEndingStopsCaptureWithinOneInterval() {
        val interval = 100L
        val rig = Rig(VoipAudioMode.MODE_IN_COMMUNICATION, intervalMs = interval)
        rig.start(voip)
        rig.waitFor(2000) { rig.sink.bytes.get() > 0 }
        Thread.sleep(3 * interval) // still in the call: keeps running
        assertTrue(rig.session.isRegistered); assertTrue(rig.callback.failures.isEmpty())
        rig.mode.set(VoipAudioMode.MODE_NORMAL) // the WhatsApp call ends; media may now play
        // b6 de-flake (was a wall-clock bound, "unregistered after 285 ms" on a loaded CI box): "within one interval"
        // == the FIRST watchdog check that sees the call over ends the session; no second tick ever runs. Counted, not timed.
        rig.waitFor(5000) { !rig.session.isRegistered }
        assertEquals("watchdog checks that saw the call over before capture stopped", 1, rig.reads(VoipAudioMode.MODE_NORMAL))
        assertEquals(listOf(RecordingFailure.VOIP_CALL_ENDED), rig.callback.failures.toList())
        assertEquals(0, rig.registrar.live.get())
        rig.waitFor(3000) { rig.pipeClosed.get() }
        val after = rig.sink.bytes.get(); Thread.sleep(2 * interval)
        assertEquals("nothing captured after the call", after, rig.sink.bytes.get())
    }

    @Test fun redirectModeCountsAsACallAndUnreadableModeStops() {
        val rig = Rig(VoipAudioMode.MODE_COMMUNICATION_REDIRECT, intervalMs = 50)
        rig.start(voip)
        rig.waitFor(2000) { rig.sink.bytes.get() > 0 }
        rig.mode.set(-99) // unreadable -> fail closed
        rig.waitFor(1000) { !rig.session.isRegistered }
        assertEquals(listOf(RecordingFailure.AUDIO_MODE_UNREADABLE), rig.callback.failures.toList())
    }

    @Test fun diagStoreReportsCallKindAndPlanShapeAsFixedLabels() {
        try {
            com.fire17.livecalltx.diag.DiagStore.vizBegin(1)
            com.fire17.livecalltx.diag.DiagStore.vizCall("VOIP", "VOICE_COMMUNICATION_PLAYBACK")
            com.fire17.livecalltx.diag.DiagStore.vizSourceLevel(com.fire17.livecalltx.diag.DiagStore.SOURCE_PLAYBACK, -25.0, false)
            var viz = com.fire17.livecalltx.link.LinkStatus.recent(com.fire17.livecalltx.diag.DiagStore.snapshot()).getJSONObject("visualizer")
            assertEquals("VOIP", viz.getString("call_kind")); assertEquals("VOICE_COMMUNICATION_PLAYBACK", viz.getString("plan_shape"))
            assertEquals("PLAYBACK_CAPTURE", viz.getJSONArray("per_source").getJSONObject(0).getString("source"))
            com.fire17.livecalltx.diag.DiagStore.vizCall("whatsapp +972541234567", "x y")
            viz = com.fire17.livecalltx.link.LinkStatus.recent(com.fire17.livecalltx.diag.DiagStore.snapshot()).getJSONObject("visualizer")
            assertEquals("OTHER", viz.getString("call_kind")); assertEquals("OTHER", viz.getString("plan_shape"))
        } finally { com.fire17.livecalltx.diag.DiagStore.reset() }
    }

    // ---------------- source scans: wiring that the JVM cannot execute ----------------

    @Test fun playbackCaptureWiringAndUpstreamMixRules() {
        val main = File(System.getProperty("lctx.project"), "src/main/java/com/fire17/livecalltx/shizu")
        val pb = File(main, "services/shell/recording/capture/AudioPlaybackCapture.kt").readText()
        assertTrue(pb.contains("recorder = policySession.open()"))
        assertTrue(pb.substringAfter("override fun stop()").substringBefore("override fun isCaptureSilenced").contains("} finally {\n            rec?.release()\n            policySession.release()"))
        listOf("AudioAttributes.USAGE_VOICE_COMMUNICATION", "AudioAttributes.USAGE_MEDIA", "voiceCommunicationCaptureAllowedMethod.invoke(audioMixingRuleBuilder, true)",
            "allowPrivilegedPlaybackCaptureMethod.invoke(audioMixingRuleBuilder, true)", "\"ROUTE_FLAG_LOOP_BACK_RENDER\"", "\"registerAudioPolicyStatic\"",
            "\"unregisterAudioPolicyAsyncStatic\"", "\"createAudioRecordSink\"").forEach { assertTrue(it, pb.contains(it)) }
        assertEquals(2, Regex("""addMixRuleMethod\.invoke\(""").findAll(pb).count()) // exactly the two upstream usages
        val engine = File(main, "services/shell/recording/ShellRecordingEngine.kt").readText()
        assertTrue(engine.contains("ShellPolicy.shapeOf(plan)")); assertTrue(engine.contains("const val WATCHDOG_INTERVAL_MS = 250L"))
        val tap = File(main, "tap/CallAudioTap.kt").readText()
        assertTrue(tap.contains("AudioModeResolver(ctx.applicationContext).isVoipAudioModeWithRetry()"))
        assertTrue(tap.contains("RecordingPlanResolver.resolve(RecordingSource.UPLINK_DOWNLINK, isVoip, CapturePlan.AudioPlayback.isSupportedForAndroidVersion())"))
        val resolver = File(main, "services/recording/RecordingPlanResolver.kt").readText()
        val voipUpDown = resolver.substringAfter("private fun resolveVoIpPlan(").substringAfter("RecordingSource.UPLINK_DOWNLINK -> RecordingPlan(").substringBefore("\n            )")
        assertTrue(voipUpDown.contains("MediaRecorder.AudioSource.VOICE_COMMUNICATION")); assertTrue(voipUpDown.contains("secondary = CapturePlan.AudioPlayback"))
        val mode = File(main, "system/audio/AudioModeResolver.kt").readText()
        assertTrue(mode.contains("maxTimeoutMs: Duration = 700.milliseconds"))
    }
}
