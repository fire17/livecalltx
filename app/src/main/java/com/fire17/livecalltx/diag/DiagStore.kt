package com.fire17.livecalltx.diag

import com.fire17.livecalltx.calibration.ProbeResult
import com.fire17.livecalltx.calibration.Summary
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * In-memory, numbers-only record of the LAST visualizer run and the LAST calibration + source probe,
 * read by the Genie Link's `recent` verb. Pure JVM (no Android types) so it is unit-tested.
 *
 * Holds ONLY: fixed source labels (mapped from MediaRecorder.AudioSource ints, never free text),
 * exception CLASS names (shape-checked), booleans, counts, timestamps and dB levels. Never samples,
 * never strings from the call, the transcript, settings or the key store. Nothing is written to disk.
 */
object DiagStore {
    const val MAX_LEVELS = 600
    private const val FLOOR_DB = -90.0

    /** MediaRecorder.AudioSource values -> fixed labels. Anything else is "OTHER". */
    private val SOURCE_LABELS = mapOf(0 to "DEFAULT", 1 to "MIC", 2 to "VOICE_UPLINK", 3 to "VOICE_DOWNLINK",
        4 to "VOICE_CALL", 5 to "CAMCORDER", 6 to "VOICE_RECOGNITION", 7 to "VOICE_COMMUNICATION", 9 to "UNPROCESSED")
    fun sourceLabel(source: Int): String = SOURCE_LABELS[source] ?: "OTHER"

    private val CLASS_NAME = Regex("""^[A-Z][A-Za-z0-9]{0,62}(Exception|Error)$""")
    /** Only a plain Java-style exception class name passes; anything else becomes a fixed label. */
    fun errorClass(name: String?): String? = when {
        name == null -> null
        CLASS_NAME.matches(name) -> name
        else -> "OTHER_ERROR"
    }

    fun db(rms: Double): Double = if (!(rms > 0.0) || !rms.isFinite()) FLOOR_DB else (20 * log10(rms / 32768.0)).coerceIn(FLOOR_DB, 0.0)
    private fun round1(d: Double): Double = Math.round(d * 10.0) / 10.0

    // ---------------- visualizer ----------------
    data class VizAttempt(val source: String, val error: String?, val opened: Boolean)
    data class VizRun(
        val startedAtMs: Long, val endedAtMs: Long?, val attempts: List<VizAttempt>, val chosen: String?, val farSide: Boolean,
        val blocks: Long, val silencedBlocks: Long, val maxDb: Double?, val avgDb: Double?, val levelStride: Int, val levelsDb: List<Double>,
    )

    private var vizStarted = 0L
    private var vizEnded: Long? = null
    private val vizTried = ArrayList<Pair<Int, String?>>()
    private var vizChosenSource: Int? = null
    private var vizFar = false
    private var vizBlocks = 0L
    private var vizSilenced = 0L
    private var vizMax = Double.NEGATIVE_INFINITY
    private var vizDbSum = 0.0
    private val levels = ArrayList<Double>()
    private var stride = 1
    private var bucketSum = 0.0
    private var bucketN = 0
    private var hasViz = false

    @Synchronized fun vizBegin(now: Long = System.currentTimeMillis()) {
        hasViz = true; vizStarted = now; vizEnded = null; vizTried.clear(); vizChosenSource = null; vizFar = false
        vizBlocks = 0; vizSilenced = 0; vizMax = Double.NEGATIVE_INFINITY; vizDbSum = 0.0
        levels.clear(); stride = 1; bucketSum = 0.0; bucketN = 0
    }
    @Synchronized fun vizTry(source: Int) { if (vizTried.size < 16) vizTried += source to null }
    @Synchronized fun vizError(source: Int, exceptionClass: String?) {
        val i = vizTried.indexOfLast { it.first == source }
        if (i >= 0) vizTried[i] = source to errorClass(exceptionClass)
    }
    @Synchronized fun vizChosen(source: Int, farSide: Boolean) { vizChosenSource = source; vizFar = farSide }
    /** One 50 ms block level. History is downsampled (bucket means, stride doubles) to at most [MAX_LEVELS] numbers. */
    @Synchronized fun vizLevel(levelDb: Double, silenced: Boolean) {
        val d = if (levelDb.isFinite()) levelDb.coerceIn(FLOOR_DB, 0.0) else FLOOR_DB
        vizBlocks++; if (silenced) vizSilenced++
        if (d > vizMax) vizMax = d
        vizDbSum += d
        bucketSum += d; bucketN++
        if (bucketN >= stride) {
            levels += round1(bucketSum / bucketN); bucketSum = 0.0; bucketN = 0
            if (levels.size >= MAX_LEVELS) {
                val merged = levels.chunked(2).map { round1(it.average()) }
                levels.clear(); levels.addAll(merged); stride *= 2
            }
        }
    }
    @Synchronized fun vizEnd(now: Long = System.currentTimeMillis()) { if (hasViz) vizEnded = now }

    // ---------------- calibration + source probe ----------------
    data class ProbeSource(
        val source: String, val buildError: String?, val initialized: Boolean, val startError: String?, val recording: Boolean,
        val clientSilenced: Boolean, val outcome: String, val maxDb: Double, val avgDb: Double?, val blocks: Int,
    )
    data class CalibrationRun(val atMs: Long, val summary: Summary?, val probes: List<ProbeSource>)

    private val probeSq = HashMap<Int, Double>()
    private val probeN = HashMap<Int, Int>()
    private var lastCalibration: CalibrationRun? = null

    @Synchronized fun probeBegin() { probeSq.clear(); probeN.clear() }
    /** RMS of one probe block (a number; the caller wipes its buffer right after). */
    @Synchronized fun probeLevel(source: Int, rms: Double) {
        if (!rms.isFinite()) return
        probeSq[source] = (probeSq[source] ?: 0.0) + rms * rms; probeN[source] = (probeN[source] ?: 0) + 1
    }
    @Synchronized fun calibrationDone(summary: Summary?, results: List<ProbeResult>, now: Long = System.currentTimeMillis()) {
        val probes = results.take(8).map { r ->
            val n = probeN[r.source] ?: 0
            ProbeSource(sourceLabel(r.source), errorClass(r.buildError), r.initialized, errorClass(r.startError), r.recording,
                r.silenced, r.outcome.name, round1(db(r.maxAbs.toDouble())), if (n > 0) round1(db(sqrt((probeSq[r.source] ?: 0.0) / n))) else null, n)
        }
        lastCalibration = CalibrationRun(now, summary, probes)
        probeBegin()
    }

    data class Snapshot(val viz: VizRun?, val calibration: CalibrationRun?)

    @Synchronized fun snapshot(): Snapshot {
        val viz = if (!hasViz) null else {
            val attempts = vizTried.map { (src, err) -> VizAttempt(sourceLabel(src), err, err == null && src == vizChosenSource) }
            val partial = if (bucketN > 0) listOf(round1(bucketSum / bucketN)) else emptyList()
            VizRun(vizStarted, vizEnded, attempts, vizChosenSource?.let { sourceLabel(it) }, vizFar, vizBlocks, vizSilenced,
                if (vizBlocks > 0) round1(vizMax) else null, if (vizBlocks > 0) round1(vizDbSum / vizBlocks) else null,
                stride, (levels + partial).takeLast(MAX_LEVELS))
        }
        return Snapshot(viz, lastCalibration)
    }

    /** Tests only. */
    @Synchronized fun reset() { hasViz = false; vizBegin(0); hasViz = false; lastCalibration = null; probeBegin() }
}
