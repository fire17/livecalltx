package com.fire17.livecalltx.shield

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * v0.4.0: shown risk = L0 alone, or 0.3·L0 + 0.7·smoothed L1 when a judge runs (b2), with hysteresis, so the meter never flickers down mid-call.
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
    private var turns = 0          // committed turns this call
    private var verdictTurn = 0    // [turns] when the last verdict arrived

    fun reset() { l0 = Assessment.SAFE; ema = null; verdict = null; shown = Level.SAFE; critical = false; turns = 0; verdictTurn = 0 }

    /** b5 F1: one more COMMITTED turn (peeks don't count): ages the judge's last verdict. */
    fun committed() { turns++ }

    /** b12 availability only: discard L1 immediately without touching L0, critical, history or shown protective band. */
    fun invalidateJudge(): Assessment { ema = null; verdict = null; return fuse() }


    /** The judge counts only while it has answered within the last [STALE_TURNS] committed turns. */
    private fun judgeLive() = ema != null && turns - verdictTurn <= STALE_TURNS

    /**
     * b5 (owner live miss): L0 is the call's PEAK. A provisional (still-spoken) 97 used to be overwritten by the next
     * committed turn of either side that had not seen those words, so the meter fell back to 0. Evidence never un-happens.
     */
    fun l0(a: Assessment): Assessment {
        if (a.critical) critical = true
        if (a.critical || a.score >= l0.score) l0 = a
        return fuse()
    }

    fun judge(v: JudgeVerdict): Assessment {
        val s = v.score.coerceIn(0, 100).toDouble()
        ema = ema?.let { it + alpha * (s - it) } ?: s
        verdict = v
        verdictTurn = turns
        return fuse()
    }

    fun levelFor(score: Int): Level = Level.forScore(score)

    private fun floorAllowed(kind: String) = when (kind) {
        "remote_access" -> l0.score >= Level.DANGER.from + REMOTE_FLOOR_MARGIN
        else -> true
    }

    private fun floorOf(level: Level) = level.from

    /** Which layer is driving the shown score: "rules", "judge" or "both" (UI hint only). */
    fun source(): String {
        val js = ema?.takeIf { judgeLive() }?.roundToInt() ?: return "rules"
        return when { critical || l0.score > js -> "rules"; js > l0.score -> "judge"; else -> "both" }
    }

    fun fuse(): Assessment {
        val live = judgeLive()
        val js = if (live) ema!!.roundToInt() else 0
        // v0.4.0-b2 (shield-lab dev-v1: max-fusion took FP 3 -> 10, the blend kept 3): with a judge running, the meter is
        // L0_WEIGHT·L0 + (1-L0_WEIGHT)·judge; without one, L0 alone. A critical L0 hit always pins עצור.
        // b5 F1 (owner live miss: L0 said 97, a judge at 0 dragged the blend to 7; shield-lab gate_f1 REQ_CORE): while
        // L0 holds a CORE request (code/password, card, remote access, payment, money) the judge may only LIFT the
        // score: max(blend, L0). A judge that hasn't answered, or is more than STALE_TURNS committed turns behind,
        // doesn't count at all.
        val blended = when {
            critical -> 100
            !live -> l0.score.coerceIn(0, 100)
            else -> (L0_WEIGHT * l0.score + (1 - L0_WEIGHT) * js).roundToInt().coerceIn(0, 100)
        }
        // b6 (shield-lab gate_f1 b6a, remote part only): a remote-access ask floors only at L0 >= danger + REMOTE_FLOOR_MARGIN.
        // The card-after-warning part is HELD by the lead (scammers recite the warning before asking; red-team pending).
        val floors = l0.kinds.any { it in CORE_REQUESTS && floorAllowed(it) }
        val score = if (!critical && floors) max(blended, l0.score.coerceIn(0, 100)) else blended
        val raw = if (critical) Level.STOP else levelFor(score)
        shown = when {
            raw.ordinal > shown.ordinal -> raw
            raw.ordinal < shown.ordinal && score < floorOf(shown) - margin -> raw
            else -> shown
        }
        val v = verdict
        val judgeLeads = !critical && live && v != null && js > l0.score && v.category.isNotBlank() && v.category != "none"
        val category = if (judgeLeads) v!!.category else l0.category
        val info = if (judgeLeads) categoryInfo(category) else null
        val categoryHe = if (judgeLeads) info?.first ?: "" else l0.categoryHe
        val judgeSignals = if (live && v != null && js >= Level.SUSPICIOUS.from)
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
        /** b2: the rules' share of the blended score when a judge runs (0.3·L0 + 0.7·judge). */
        const val L0_WEIGHT = 0.3
        /** b5 F1: a verdict older than this many committed turns is ignored. */
        const val STALE_TURNS = 3
        /** b5 F1: request kinds the judge can never pull below L0 (shield-lab gate_f1 REQ_CORE; NOT id_request/install). */
        val CORE_REQUESTS = setOf("code_request", "card_request", "remote_access", "payment", "money_request")
        /** b6: remote_access floors only at L0 >= danger (50) + this (= 55; screen-share alone scores 46). */
        const val REMOTE_FLOOR_MARGIN = 5
        const val CRITICAL_ADVICE = "עצור! אל תמסור את הקוד"
        fun genericAdvice(level: Level) = when (level) {
            Level.STOP -> "עצור! זו כנראה הונאה. אל תמסור שום פרט – נתק עכשיו ותתקשר בעצמך למספר הרשמי."
            Level.DANGER -> "נראה כמו ניסיון הונאה. אל תמסור שום פרט – נתק ותתקשר בעצמך למספר הרשמי."
            Level.SUSPICIOUS -> "היזהר: אל תמסור קודים, סיסמאות או פרטי כרטיס."
            Level.SAFE -> ""
        }
    }
}
