package com.fire17.livecalltx.calibration

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** Pure JVM. One 100 ms block holds energy numbers only, never samples.
 * step: 0 = outside a scripted step, 1 = only me, 2 = only them, 3 = both. */
data class Block(val step: Int, val rmsR: Double, val rmsN: Double, val peakR: Int, val silencedR: Boolean, val silencedN: Boolean)

enum class Verdict { GOOD, WEAK, NONE, NO_VERDICT }

data class Summary(
    val blocks: Int, val voicedThreshold: Double, val silencedR: Int, val silencedN: Int,
    val voiced1: Int, val voiced2: Int, val voiced3: Int,
    val median1Db: Double?, val median2Db: Double?, val thresholdDb: Double?,
    val acc1: Double?, val acc2: Double?, val combined: Double?, val step3Me: Double?,
    val verdict: Verdict,
) {
    val clientSilenced: Boolean get() = silencedR > 0 || silencedN > 0
    val medianGapDb: Double? get() = if (median1Db != null && median2Db != null) abs(median1Db - median2Db) else null
}

/** Energy of one block. Callers pass a reused buffer and wipe it right after. */
object Energy {
    fun rms(buf: ShortArray, n: Int): Double {
        val count = n.coerceAtMost(buf.size); if (count <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until count) { val v = buf[i].toDouble(); sum += v * v }
        return sqrt(sum / count)
    }
    fun peak(buf: ShortArray, n: Int): Int {
        val count = n.coerceAtMost(buf.size); var m = 0
        for (i in 0 until count) { val v = abs(buf[i].toInt()); if (v > m) m = v }
        return m
    }
}

/** FIXED before the owner test; never tuned on his data. */
object Scoring {
    const val BLOCK_MS = 100
    const val STEP_SECONDS = 20
    const val VOICED_PERCENTILE = 0.20
    const val VOICED_MULTIPLIER = 3.0
    const val VOICED_FLOOR_RMS = 150.0
    const val GOOD_ACCURACY = 0.90
    const val WEAK_ACCURACY = 0.70
    const val GOOD_GAP_DB = 6.0
    const val MIN_VOICED_PER_STEP = 10
    private const val N_FLOOR_RMS = 1.0

    /** 20*log10(RMS(N)/RMS(R)). Only called on voiced blocks, so RMS(R) > floor > 0. */
    fun ratioDb(b: Block): Double = 20.0 * log10(max(b.rmsN, N_FLOOR_RMS) / b.rmsR)

    fun percentile(values: List<Double>, p: Double): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        return s[floor(p * (s.size - 1)).toInt().coerceIn(0, s.size - 1)]
    }

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted(); val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
    }

    fun verdict(acc1: Double, acc2: Double, gapDb: Double): Verdict = when {
        acc1 >= GOOD_ACCURACY && acc2 >= GOOD_ACCURACY && gapDb >= GOOD_GAP_DB -> Verdict.GOOD
        acc1 >= WEAK_ACCURACY && acc2 >= WEAK_ACCURACY -> Verdict.WEAK
        else -> Verdict.NONE
    }

    fun score(blocks: List<Block>): Summary {
        val inSteps = blocks.filter { it.step in 1..3 }
        val silencedR = inSteps.count { it.silencedR }
        val silencedN = inSteps.count { it.silencedN }
        // A silenced client delivers zeros; those blocks never count as evidence either way.
        val usable = inSteps.filter { !it.silencedR && !it.silencedN }
        val thr = max(VOICED_MULTIPLIER * percentile(usable.map { it.rmsR }, VOICED_PERCENTILE), VOICED_FLOOR_RMS)
        val voiced = usable.filter { it.rmsR > thr }
        val r1 = voiced.filter { it.step == 1 }.map { ratioDb(it) }
        val r2 = voiced.filter { it.step == 2 }.map { ratioDb(it) }
        val r3 = voiced.filter { it.step == 3 }.map { ratioDb(it) }
        val m1 = median(r1); val m2 = median(r2)
        if (r1.size < MIN_VOICED_PER_STEP || r2.size < MIN_VOICED_PER_STEP || m1 == null || m2 == null) {
            return Summary(blocks.size, thr, silencedR, silencedN, r1.size, r2.size, r3.size,
                m1, m2, null, null, null, null, null, Verdict.NO_VERDICT)
        }
        val t = (m1 + m2) / 2.0
        val meHigh = m1 >= m2 // which side of the threshold is "me" comes from step 1, not from tuning
        fun isMe(r: Double) = if (meHigh) r >= t else r < t
        val c1 = r1.count { isMe(it) }; val c2 = r2.count { !isMe(it) }
        val acc1 = c1.toDouble() / r1.size; val acc2 = c2.toDouble() / r2.size
        val combined = (c1 + c2).toDouble() / (r1.size + r2.size)
        val step3 = if (r3.isEmpty()) null else r3.count { isMe(it) }.toDouble() / r3.size
        return Summary(blocks.size, thr, silencedR, silencedN, r1.size, r2.size, r3.size,
            m1, m2, t, acc1, acc2, combined, step3, verdict(acc1, acc2, abs(m1 - m2)))
    }
}

enum class ProbeOutcome { BLOCKED, OPEN_SILENT, OPEN_AUDIO }

/** One call-audio source attempt. Errors are exception class names only. */
data class ProbeResult(
    val source: Int, val name: String, val buildError: String?, val initialized: Boolean,
    val startError: String?, val recording: Boolean, val silenced: Boolean, val maxAbs: Int,
) {
    val key: String get() = name.removePrefix("VOICE_").lowercase(Locale.US)
    val outcome: ProbeOutcome get() = when {
        buildError != null || !initialized || startError != null || !recording -> ProbeOutcome.BLOCKED
        silenced || maxAbs <= Probes.SILENT_MAX_ABS -> ProbeOutcome.OPEN_SILENT
        else -> ProbeOutcome.OPEN_AUDIO
    }
}

object Probes {
    const val SILENT_MAX_ABS = 30
    /** MediaRecorder.AudioSource values, inlined so this file stays Android-free. */
    val SOURCES = listOf(3 to "VOICE_DOWNLINK", 2 to "VOICE_UPLINK", 4 to "VOICE_CALL")
}

/** The only text that can leave the phone: key=value lines of numbers and fixed labels. */
object Report {
    const val VERDICT_GOOD = "הפרדה טובה"
    const val VERDICT_WEAK = "הפרדה חלשה"
    const val VERDICT_NONE = "אין הפרדה"
    const val VERDICT_NO_DATA = "אין מספיק דיבור כדי לקבוע תוצאה"
    const val PROBE_BLOCKED = "נחסם"
    const val PROBE_SILENT = "נפתח אבל שקט"
    const val PROBE_AUDIO = "נפתח עם שמע"

    private fun f1(d: Double?) = d?.let { String.format(Locale.US, "%.1f", it) } ?: "NA"
    private fun pct(d: Double?) = d?.let { f1(it * 100.0) } ?: "NA"
    private fun b(v: Boolean) = if (v) "1" else "0"
    private fun clean(v: String) = v.filter { (it.code < 128 && it.isLetterOrDigit()) || it == '_' || it == '.' || it == '-' }
        .take(64).ifEmpty { "NA" }

    fun shareText(s: Summary, probes: List<ProbeResult>, speakerOn: Boolean): String {
        val out = ArrayList<Pair<String, String>>()
        fun put(k: String, v: String) { out += k to clean(v) }
        put("format", "livecalltx_calibration_v1")
        put("blocks", s.blocks.toString()); put("voiced_rms_threshold", f1(s.voicedThreshold))
        put("speaker_on", b(speakerOn)); put("silenced_r", s.silencedR.toString()); put("silenced_n", s.silencedN.toString())
        put("step1_voiced", s.voiced1.toString()); put("step2_voiced", s.voiced2.toString()); put("step3_voiced", s.voiced3.toString())
        put("step1_median_db", f1(s.median1Db)); put("step2_median_db", f1(s.median2Db))
        put("median_gap_db", f1(s.medianGapDb)); put("threshold_db", f1(s.thresholdDb))
        put("step1_me_pct", pct(s.acc1)); put("step2_them_pct", pct(s.acc2)); put("combined_pct", pct(s.combined))
        put("step3_me_pct", pct(s.step3Me)); put("verdict", s.verdict.name)
        probes.forEach { p ->
            val k = p.key
            put("${k}_build", p.buildError ?: "OK"); put("${k}_initialized", b(p.initialized))
            put("${k}_start", p.startError ?: if (p.recording) "OK" else "NA"); put("${k}_recording", b(p.recording))
            put("${k}_silenced", b(p.silenced)); put("${k}_max_abs", p.maxAbs.toString()); put("${k}_result", p.outcome.name)
        }
        return out.joinToString("\n") { "${it.first}=${it.second}" }
    }

    fun parse(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val i = line.indexOf('='); if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
    }.toMap()

    fun screenLines(m: Map<String, String>): List<String> {
        fun has(k: String) = m[k] != null && m[k] != "NA"
        val lines = ArrayList<String>()
        lines += when (m["verdict"]) {
            Verdict.GOOD.name -> VERDICT_GOOD; Verdict.WEAK.name -> VERDICT_WEAK
            Verdict.NONE.name -> VERDICT_NONE; else -> VERDICT_NO_DATA
        }
        lines += if (has("step1_me_pct") && has("step2_them_pct") && has("combined_pct"))
            "דיוק: שלב 1 — ${m["step1_me_pct"]}%, שלב 2 — ${m["step2_them_pct"]}%, משולב — ${m["combined_pct"]}%"
        else "דיוק: אין מספיק דיבור בשלב 1 או בשלב 2."
        if (has("median_gap_db")) lines += "פער בין הקולות: ${m["median_gap_db"]} dB"
        if (has("step3_me_pct")) lines += "שלב 3 (שניכם יחד): ${m["step3_me_pct"]}% סווגו כקול שלך."
        val silenced = (m["silenced_r"]?.toIntOrNull() ?: 0) + (m["silenced_n"]?.toIntOrNull() ?: 0)
        if (silenced > 0) lines += "אזהרה: המערכת השתיקה את הקליטה ב-$silenced קטעים של 100ms."
        if (m["speaker_on"] == "0") lines += "הרמקול לא זוהה כפעיל בזמן הבדיקה."
        Probes.SOURCES.forEach { (_, name) ->
            val key = name.removePrefix("VOICE_").lowercase(Locale.US)
            val word = when (m["${key}_result"]) {
                ProbeOutcome.OPEN_AUDIO.name -> PROBE_AUDIO; ProbeOutcome.OPEN_SILENT.name -> PROBE_SILENT; else -> PROBE_BLOCKED
            }
            lines += "$name: $word"
        }
        return lines
    }
}
