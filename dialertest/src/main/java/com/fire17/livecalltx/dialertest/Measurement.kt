package com.fire17.livecalltx.dialertest

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The far-side capture experiment. One run at a time; results live in memory only (numbers + labels).
 * PCM is read into one reused buffer, reduced to one RMS dB number per 100 ms block, and the buffer is
 * zeroed right after. Nothing is written to files, logged or sent.
 */
object Measurement {
    /** UI text for the current phase (Hebrew), read on the main thread. */
    @Volatile var phaseText: String = ""
    @Volatile var running: Boolean = false
    @Volatile var secondsLeft: Int = 0
    @Volatile private var abort: Boolean = false

    var runs: List<SourceRun> = emptyList(); private set
    var meta: Meta? = null; private set
    var shareText: String? = null; private set

    const val TEXT_PROBE = "בודק מקורות שמע… (15 שניות, אפשר לדבר כרגיל)"
    const val TEXT_A = "שקט — אף אחד לא מדבר"
    const val TEXT_B = "רק הצד השני מדבר. אתה על מיוט."
    const val TEXT_C = "רק אתה מדבר"
    const val TEXT_DONE = "המדידה הסתיימה"
    const val TEXT_ABORTED = "המדידה הופסקה (השיחה הסתיימה)"

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var step: Int = Step.PROBE
    @Volatile private var stepStart: Long = 0L

    fun clear() { runs = emptyList(); meta = null; shareText = null }

    fun abortNow() { abort = true }

    /**
     * Starts the measurement on a worker thread. [ctxInfo] supplies role/accessibility/permission flags
     * on the main thread; [onUpdate] and [onDone] are posted to the main thread.
     */
    fun start(roleHeld: Boolean, a11yBound: Boolean, recordAudio: Boolean, onUpdate: () -> Unit, onDone: () -> Unit) {
        if (running) return
        running = true; abort = false; clear()
        val wasMuted = CallState.muted
        val wasSpeaker = CallState.speakerOn
        val speakerPerStep = intArrayOf(-1, -1, -1)
        var mutedB = -1
        var speakerRequest = "NA"

        // H3: ask for the speaker through the role's route control, before anything is measured.
        val latch = CountDownLatch(1)
        main.post { speakerRequest = CallState.setSpeaker(true) { r -> speakerRequest = r; latch.countDown() }
            if (speakerRequest != "REQUESTED") latch.countDown() }

        Thread({
            val all = ArrayList<SourceRun>()
            try {
                latch.await(3, TimeUnit.SECONDS)
                // 1) Probe each source alone, 3 s each (call sources first).
                for (src in Sources.PROBE) {
                    if (abort) break
                    phase(TEXT_PROBE, Step.PROBE, onUpdate)
                    val r = SourceRun(src); all.add(r)
                    capture(listOf(r), Scoring.PROBE_MS, onUpdate)
                }
                // 2) The 30 s script with VOICE_RECOGNITION + VOICE_COMMUNICATION together.
                //    A call source that actually opened in the probe joins the script too.
                val scriptRuns = Sources.SCRIPT.map { SourceRun(it) }.toMutableList()
                all.filter { it.source in Sources.CALL && Scoring.verdict(it) != Verdict.BLOCKED }
                    .forEach { scriptRuns.add(SourceRun(it.source + 100)) }   // +100 marks "call source, script pass"
                if (!abort) {
                    all.addAll(scriptRuns)
                    val opened = open(scriptRuns)
                    try {
                        val steps = listOf(Step.A to TEXT_A, Step.B to TEXT_B, Step.C to TEXT_C)
                        for ((i, pair) in steps.withIndex()) {
                            if (abort) break
                            val (s, text) = pair
                            if (s == Step.B) onMain { CallState.applyMute(true) }
                            phase(text, s, onUpdate)
                            readFor(opened, Scoring.STEP_MS, onUpdate) {
                                // mid-step snapshot of route and mute (what the platform says is active)
                                onMain {
                                    speakerPerStep[i] = if (!CallState.speakerKnown) -1 else if (CallState.speakerOn) 1 else 0
                                    if (s == Step.B) mutedB = if (CallState.muted) 1 else 0
                                }
                            }
                            if (s == Step.B) onMain { CallState.applyMute(wasMuted) }
                        }
                    } finally { release(opened) }
                }
            } catch (_: Throwable) {
                abort = true
            } finally {
                val complete = !abort
                main.post {
                    CallState.applyMute(wasMuted)
                    if (CallState.speakerOn != wasSpeaker && CallState.calls.isNotEmpty()) CallState.setSpeaker(wasSpeaker)
                    runs = all
                    meta = Meta(Build.VERSION.SDK_INT, roleHeld, a11yBound, recordAudio, speakerRequest,
                        speakerPerStep, mutedB, complete)
                    shareText = ShareText.build(meta!!, all)
                    phaseText = if (complete) TEXT_DONE else TEXT_ABORTED
                    running = false; secondsLeft = 0
                    onDone(); onUpdate()   // result screen first, even when the call ended mid-run
                }
            }
        }, "dialertest-measure").start()
    }

    /** Called by the in-call screen on every call-state change: a call that is no longer ACTIVE aborts the run. */
    fun onCallState() {
        if (running && CallState.primaryState() != Call.STATE_ACTIVE) abort = true
    }

    private fun onMain(block: () -> Unit) { main.post(block) }

    private fun phase(text: String, s: Int, onUpdate: () -> Unit) {
        phaseText = text; step = s; stepStart = SystemClock.elapsedRealtime()
        main.post(onUpdate)
    }

    private class Open(val run: SourceRun, val rec: AudioRecord)

    private fun capture(runList: List<SourceRun>, ms: Long, onUpdate: () -> Unit) {
        val opened = open(runList)
        try { readFor(opened, ms, onUpdate, null) } finally { release(opened) }
    }

    @SuppressLint("MissingPermission")
    private fun open(runList: List<SourceRun>): List<Open> {
        val out = ArrayList<Open>()
        for (r in runList) {
            val src = r.source % 100
            val rec: AudioRecord = try {
                val min = AudioRecord.getMinBufferSize(Scoring.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(Scoring.SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(maxOf(min, Scoring.BLOCK_SAMPLES * 2 * 4))
                    .build()
            } catch (t: Throwable) { r.build = t.javaClass.simpleName; continue }
            r.build = "OK"
            r.initialized = rec.state == AudioRecord.STATE_INITIALIZED
            if (!r.initialized) { rec.release(); r.start = "NOT_INITIALIZED"; continue }
            try { rec.startRecording(); r.start = "OK" } catch (t: Throwable) { r.start = t.javaClass.simpleName; rec.release(); continue }
            r.recording = rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
            if (!r.recording) { rec.stop(); rec.release(); continue }
            out.add(Open(r, rec))
        }
        return out
    }

    private fun release(opened: List<Open>) {
        for (o in opened) { try { o.rec.stop() } catch (_: Throwable) {}; o.rec.release() }
    }

    /** Reads every open source on its own thread for [ms]; [mid] runs once halfway through. */
    private fun readFor(opened: List<Open>, ms: Long, onUpdate: () -> Unit, mid: (() -> Unit)?) {
        val end = SystemClock.elapsedRealtime() + ms
        val threads = opened.map { o -> Thread({ readLoop(o, end) }, "dialertest-read").apply { start() } }
        var midDone = mid == null
        while (!abort) {
            val now = SystemClock.elapsedRealtime()
            if (now >= end) break
            secondsLeft = ((end - now + 999) / 1000).toInt(); main.post(onUpdate)
            if (!midDone && now >= end - ms / 2) { mid?.invoke(); midDone = true }
            Thread.sleep(250)
        }
        if (!midDone) mid?.invoke()
        threads.forEach { it.join(2_000) }   // with nothing open the loop above still holds the step for its full time
    }

    private fun readLoop(o: Open, end: Long) {
        val buf = ShortArray(Scoring.BLOCK_SAMPLES)
        var lastSilenceCheck = 0L
        while (!abort && SystemClock.elapsedRealtime() < end) {
            val n = o.rec.read(buf, 0, buf.size)
            val now = SystemClock.elapsedRealtime()
            if (n < 0) { o.run.readErrors++; Thread.sleep(100); continue }
            val db = Scoring.rmsDb(buf, n)
            buf.fill(0)   // PCM wiped immediately: only the dB number survives
            o.run.add(Scoring.tag(step, now - stepStart), db)
            if (now - lastSilenceCheck >= 500) {
                lastSilenceCheck = now
                val cfg = try { o.rec.activeRecordingConfiguration } catch (_: Throwable) { null }
                if (cfg != null) { o.run.silencedChecks++; if (cfg.isClientSilenced) o.run.silencedTrue++ }
            }
        }
        buf.fill(0)
    }
}
