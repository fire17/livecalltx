package com.fire17.livecalltx.dialertest

import java.util.Locale
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Pure scoring for the far-side capture experiment (no Android imports: JVM-testable).
 * PCM never leaves [Scoring.rmsDb]; a run keeps only one dB number per 100 ms block.
 */
object Sources {
    const val MIC = 1
    const val VOICE_UPLINK = 2
    const val VOICE_DOWNLINK = 3
    const val VOICE_CALL = 4
    const val VOICE_RECOGNITION = 6
    const val VOICE_COMMUNICATION = 7
    const val UNPROCESSED = 9

    /** Every source in the experiment, in the order the owner asked for. */
    val ALL = listOf(VOICE_DOWNLINK, VOICE_UPLINK, VOICE_CALL, VOICE_RECOGNITION, UNPROCESSED, VOICE_COMMUNICATION, MIC)
    /** The three call sources: probed first, 3 s each (H1). */
    val CALL = listOf(VOICE_DOWNLINK, VOICE_UPLINK, VOICE_CALL)
    /** Probed alone (3 s each) before the script: the call sources plus the mic sources not in the script. */
    val PROBE = CALL + listOf(UNPROCESSED, MIC)
    /** Opened together for the whole 30 s script (H2/H3). */
    val SCRIPT = listOf(VOICE_RECOGNITION, VOICE_COMMUNICATION)

    /** Sources >= 100 are a call source re-opened for the script pass (only when its probe was not BLOCKED). */
    fun name(source: Int): String = if (source >= 100) "SCRIPT_" + name(source - 100) else when (source) {
        MIC -> "MIC"; VOICE_UPLINK -> "VOICE_UPLINK"; VOICE_DOWNLINK -> "VOICE_DOWNLINK"; VOICE_CALL -> "VOICE_CALL"
        VOICE_RECOGNITION -> "VOICE_RECOGNITION"; VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"; UNPROCESSED -> "UNPROCESSED"
        else -> "OTHER"
    }
}

enum class Verdict { BLOCKED, OPEN_SILENT, OPEN_AUDIO }
enum class CaptureClass { CAPTURE, WEAK, NONE, NA }

/** Step tags carried by each 100 ms block. */
object Step {
    const val PROBE = 9
    const val SETTLE = -1   // first [Scoring.SETTLE_MS] of every script step: excluded from medians
    const val A = 0         // silence
    const val B = 1         // far side only, own mic muted (the decisive control)
    const val C = 2         // owner only
}

/** Outcome of one AudioRecord for one source. Holds labels and dB numbers only. */
class SourceRun(val source: Int) {
    var build: String = "NA"        // "OK" or the exception's simple class name
    var initialized: Boolean = false
    var start: String = "NA"        // "OK" or the exception's simple class name
    var recording: Boolean = false
    var silencedChecks: Int = 0
    var silencedTrue: Int = 0
    var readErrors: Int = 0
    val steps = ArrayList<Int>()
    val dbs = ArrayList<Double>()

    @Synchronized fun add(step: Int, db: Double) { steps.add(step); dbs.add(db) }
    @Synchronized fun dbFor(step: Int): List<Double> = dbs.filterIndexed { i, _ -> steps[i] == step }
    @Synchronized fun allDb(): List<Double> = ArrayList(dbs)
}

object Scoring {
    const val SAMPLE_RATE = 16_000
    const val BLOCK_SAMPLES = 1_600          // 100 ms at 16 kHz
    const val FLOOR_DB = -120.0              // digital silence
    const val SILENT_DB = -90.0              // a source whose every block is below this is OPEN_SILENT
    const val CAPTURE_DB = 10.0              // PLAN.md success threshold
    const val NO_CAPTURE_DB = 3.0            // PLAN.md: below 3 dB = no capture
    const val SETTLE_MS = 500L
    const val PROBE_MS = 3_000L
    const val STEP_MS = 10_000L

    /** RMS of the first [n] samples in dBFS (full scale = 32768), floored at [FLOOR_DB]. */
    fun rmsDb(buf: ShortArray, n: Int): Double {
        if (n <= 0) return FLOOR_DB
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i].toDouble(); sum += v * v }
        val rms = sqrt(sum / n)
        if (rms <= 0.0) return FLOOR_DB
        return maxOf(FLOOR_DB, 20.0 * log10(rms / 32768.0))
    }

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted(); val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2.0
    }

    fun medianFor(run: SourceRun, step: Int): Double? = median(run.dbFor(step))

    /** PRIMARY metric: median(step b) − median(step a). Null when either step has no blocks. */
    fun delta(run: SourceRun): Double? {
        val a = medianFor(run, Step.A) ?: return null
        val b = medianFor(run, Step.B) ?: return null
        return b - a
    }

    fun verdict(run: SourceRun): Verdict {
        if (run.build != "OK" || !run.initialized || run.start != "OK" || !run.recording) return Verdict.BLOCKED
        val all = run.allDb()
        if (all.isEmpty() || all.max() < SILENT_DB) return Verdict.OPEN_SILENT
        return Verdict.OPEN_AUDIO
    }

    fun captureClass(delta: Double?): CaptureClass = when {
        delta == null -> CaptureClass.NA
        delta >= CAPTURE_DB -> CaptureClass.CAPTURE
        delta >= NO_CAPTURE_DB -> CaptureClass.WEAK
        else -> CaptureClass.NONE
    }

    /** Block tag for a script reader: SETTLE during the first [SETTLE_MS] of a step. */
    fun tag(step: Int, msIntoStep: Long): Int = if (step == Step.PROBE) Step.PROBE else if (msIntoStep < SETTLE_MS) Step.SETTLE else step

    /** Labels in the share text: ASCII letters/underscore only, at most 40 chars. */
    fun label(raw: String?): String {
        val s = (raw ?: "NA").filter { it in 'A'..'Z' || it in 'a'..'z' || it == '_' }.take(40)
        return s.ifEmpty { "NA" }
    }

    fun num(d: Double?): String = if (d == null) "NA" else String.format(Locale.US, "%.1f", d)
}

/** Context of one measurement, numbers and labels only. */
class Meta(
    val sdk: Int,
    val roleHeld: Boolean,
    val a11yBound: Boolean,
    val recordAudio: Boolean,
    val speakerRequest: String,          // OK / REQUESTED / NO_SPEAKER_ENDPOINT / ERR_<code> / exception name
    val speakerPerStep: IntArray,        // a, b, c: 1 speaker active, 0 not, -1 unknown
    val mutedB: Int,                     // 1 when the platform reported mute on during step b
    val complete: Boolean,
)

object ShareText {
    fun build(meta: Meta, runs: List<SourceRun>): String {
        val out = ArrayList<String>()
        fun kv(k: String, v: String) { out.add("$k=$v") }
        fun b(x: Boolean) = if (x) "1" else "0"
        kv("dialertest", "v1")
        kv("sdk", meta.sdk.toString())
        kv("complete", b(meta.complete))
        kv("role_dialer", b(meta.roleHeld))
        kv("a11y_bound", b(meta.a11yBound))
        kv("record_audio", b(meta.recordAudio))
        kv("speaker_request", Scoring.label(meta.speakerRequest))
        kv("speaker_a", meta.speakerPerStep.getOrElse(0) { -1 }.toString())
        kv("speaker_b", meta.speakerPerStep.getOrElse(1) { -1 }.toString())
        kv("speaker_c", meta.speakerPerStep.getOrElse(2) { -1 }.toString())
        kv("muted_b", meta.mutedB.toString())
        for (r in runs) {
            val p = "s${r.source}"
            kv("${p}_name", Sources.name(r.source))
            kv("${p}_build", Scoring.label(r.build))
            kv("${p}_init", b(r.initialized))
            kv("${p}_start", Scoring.label(r.start))
            kv("${p}_recording", b(r.recording))
            kv("${p}_silenced", "${r.silencedTrue}of${r.silencedChecks}")
            kv("${p}_read_errors", r.readErrors.toString())
            kv("${p}_verdict", Scoring.verdict(r).name)
            kv("${p}_probe_db", Scoring.num(Scoring.medianFor(r, Step.PROBE)))
            kv("${p}_a_db", Scoring.num(Scoring.medianFor(r, Step.A)))
            kv("${p}_b_db", Scoring.num(Scoring.medianFor(r, Step.B)))
            kv("${p}_c_db", Scoring.num(Scoring.medianFor(r, Step.C)))
            val d = Scoring.delta(r)
            kv("${p}_delta_db", Scoring.num(d))
            kv("${p}_class", Scoring.captureClass(d).name)
        }
        return out.joinToString("\n")
    }

    /** Best PRIMARY delta across sources, for the headline. */
    fun best(runs: List<SourceRun>): Pair<Int, Double>? =
        runs.mapNotNull { r -> Scoring.delta(r)?.let { r.source to it } }.maxByOrNull { it.second }
}
