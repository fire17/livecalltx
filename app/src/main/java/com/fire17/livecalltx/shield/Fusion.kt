package com.fire17.livecalltx.shield

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * v0.4.0: shown risk = max(L0, smoothed L1) with hysteresis, so the meter never flickers down mid-call.
 *  - L0 (rules) is already cumulative per call; it is taken as-is.
 *  - L1 (judge) scores are smoothed with an EMA so one odd verdict doesn't swing the screen.
 *  - Level goes UP immediately; it comes DOWN only when the fused score drops [margin] points below the current band.
 *  - Four bands (Level.from): בטוח 0 · חשוד 25 · סכנה 50 · עצור 75, same as judge.json.
 *  - A critical L0 signal (I am reading a code aloud) pins STOP (עצור) for the rest of the call.
 * Pure JVM; not thread-safe on its own (Shield serialises access).
 */
class Fusion(
    private val alpha: Double = 0.5,
    private val margin: Int = 8,
    /** category id -> (Hebrew title, advice), from rules.json; null when unknown. */
    private val categoryInfo: (String) -> Pair<String, String>? = { null },
) {
    private var l0 = Assessment.SAFE
    private var ema: Double? = null
    private var verdict: JudgeVerdict? = null
    private var shown = Level.SAFE
    private var critical = false

    fun reset() { l0 = Assessment.SAFE; ema = null; verdict = null; shown = Level.SAFE; critical = false }

    fun l0(a: Assessment): Assessment { l0 = a; if (a.critical) critical = true; return fuse() }

    fun judge(v: JudgeVerdict): Assessment {
        val s = v.score.coerceIn(0, 100).toDouble()
        ema = ema?.let { it + alpha * (s - it) } ?: s
        verdict = v
        return fuse()
    }

    fun levelFor(score: Int): Level = Level.forScore(score)

    private fun floorOf(level: Level) = level.from

    /** Which layer is driving the shown score: "rules", "judge" or "both" (UI hint only). */
    fun source(): String {
        val js = ema?.roundToInt() ?: return "rules"
        return when { critical || l0.score > js -> "rules"; js > l0.score -> "judge"; else -> "both" }
    }

    fun fuse(): Assessment {
        val js = ema?.roundToInt() ?: 0
        val score = if (critical) max(100, l0.score).coerceAtMost(100) else max(l0.score, js).coerceIn(0, 100)
        val raw = if (critical) Level.STOP else levelFor(score)
        shown = when {
            raw.ordinal > shown.ordinal -> raw
            raw.ordinal < shown.ordinal && score < floorOf(shown) - margin -> raw
            else -> shown
        }
        val v = verdict
        val judgeLeads = !critical && v != null && js > l0.score && v.category.isNotBlank() && v.category != "none"
        val category = if (judgeLeads) v!!.category else l0.category
        val info = if (judgeLeads) categoryInfo(category) else null
        val categoryHe = if (judgeLeads) info?.first ?: "" else l0.categoryHe
        val judgeSignals = if (v != null && js >= Level.SUSPICIOUS.from)
            v.signals.filter { it.isNotBlank() }.take(3).mapIndexed { i, s -> Signal("l1_$i", category, 0, s.take(40)) } else emptyList()
        val signals = (l0.signals + judgeSignals).distinctBy { it.label }.take(5)
        val advice = when {
            critical -> l0.advice.ifBlank { CRITICAL_ADVICE }
            shown == Level.SAFE -> ""
            judgeLeads -> info?.second ?: genericAdvice(shown)
            else -> l0.advice.ifBlank { genericAdvice(shown) }
        }
        return Assessment(score, shown, category, categoryHe, signals, critical, advice)
    }

    companion object {
        const val CRITICAL_ADVICE = "עצור! אל תמסור את הקוד"
        fun genericAdvice(level: Level) = when (level) {
            Level.STOP -> "עצור! זו כנראה הונאה. אל תמסור שום פרט – נתק עכשיו ותתקשר בעצמך למספר הרשמי."
            Level.DANGER -> "נראה כמו ניסיון הונאה. אל תמסור שום פרט – נתק ותתקשר בעצמך למספר הרשמי."
            Level.SUSPICIOUS -> "היזהר: אל תמסור קודים, סיסמאות או פרטי כרטיס."
            Level.SAFE -> ""
        }
    }
}
