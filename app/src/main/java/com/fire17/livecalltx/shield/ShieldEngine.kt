package com.fire17.livecalltx.shield

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * v0.4.0 Shield L0: the deterministic rule engine. Runs on every finished utterance of either side, well under 10 ms
 * (all regexes are precompiled by [Rules.parse]; a turn costs O(text length x rules)).
 *
 * Evidence accumulates per call with diminishing returns per rule; the score is a stacked sum of the strongest rule
 * contributions plus combo bonuses (e.g. authority + code request + urgency), times a caller-context factor.
 * A critical signal (I read a one-time code aloud, I give my card) forces the score to >= criticalFloor (STOP).
 * See rules.json `_doc` for the full model.
 *
 * Privacy: only rule ids and our own Hebrew labels end up in the [Assessment]; transcript text is never stored.
 */
class ShieldEngine(private val rules: Rules) {

    private val hits = HashMap<String, Int>()              // rule id -> times fired (at most once per turn)
    private val lastKindTurn = HashMap<String, Int>()      // kind -> last turn index it fired
    private val firedRules = LinkedHashMap<String, Rules.Rule>()
    private var turnIndex = 0
    private var criticalAdvice: String? = null
    private var last: Assessment = Assessment.SAFE

    @Synchronized
    fun onTurn(turn: ShieldTurn, ctx: CallContext): Assessment {
        turnIndex++
        val sentences = ShieldText.sentences(turn.text)
        if (sentences.isEmpty()) return last
        val firedNow = ArrayList<Rules.Rule>()
        for (r in rules.rules) {
            if (!r.speaker.matches(turn.speaker)) continue
            val a = r.after
            if (a != null && a.kinds.none { k -> lastKindTurn[k]?.let { turnIndex - it <= a.withinTurns } == true }) continue
            if (sentences.any { r.firesOn(it) }) firedNow += r
        }
        for (r in firedNow) {
            hits[r.id] = (hits[r.id] ?: 0) + 1
            lastKindTurn[r.kind] = turnIndex
            firedRules[r.id] = r
            if (r.critical) criticalAdvice = r.advice ?: rules.criticalAdvice
        }
        if (firedNow.isNotEmpty()) last = assess(ctx)
        else if (firedRules.isNotEmpty()) last = assess(ctx)   // context may have changed (e.g. contact lookup arrived)
        return last
    }

    /**
     * b3 (owner ACC72D2D: "the meter never moved"): score an utterance that is STILL BEING SPOKEN without committing it.
     * Returns what the assessment would be if [turn] were final now; the engine's evidence is left exactly as it was,
     * so re-peeking the growing text every second never stacks repeat hits. The real turn commits via [onTurn].
     */
    @Synchronized
    fun peek(turn: ShieldTurn, ctx: CallContext): Assessment {
        val h = HashMap(hits); val k = HashMap(lastKindTurn); val f = LinkedHashMap(firedRules)
        val ti = turnIndex; val ca = criticalAdvice; val l = last
        return try { onTurn(turn, ctx) } finally {
            hits.clear(); hits.putAll(h); lastKindTurn.clear(); lastKindTurn.putAll(k); firedRules.clear(); firedRules.putAll(f)
            turnIndex = ti; criticalAdvice = ca; last = l
        }
    }

    @Synchronized
    fun current(): Assessment = last

    @Synchronized
    fun reset() {
        hits.clear(); lastKindTurn.clear(); firedRules.clear()
        turnIndex = 0; criticalAdvice = null; last = Assessment.SAFE
    }

    private fun contribution(r: Rules.Rule): Double {
        val n = hits[r.id] ?: 0
        if (n == 0) return 0.0
        val d = rules.repeatDecay
        val geo = if (d == 1.0) n.toDouble() else (1 - d.pow(n)) / (1 - d)
        return r.weight * geo
    }

    private fun assess(ctx: CallContext): Assessment {
        val anyPrimary = firedRules.values.any { !it.booster }
        val active = firedRules.values.filter { anyPrimary || !it.booster }
        if (active.isEmpty()) return Assessment.SAFE
        val contrib = active.associateWith { contribution(it) }

        val sorted = contrib.values.sortedDescending()
        var total = 0.0
        sorted.forEachIndexed { i, c -> total += c * rules.stack[minOf(i, rules.stack.lastIndex)] }

        val kinds = active.map { it.kind }.toSet()
        val combos = rules.combos.filter { kinds.containsAll(it.all) }
        total += minOf(rules.comboCap.toDouble(), combos.sumOf { it.bonus }.toDouble())

        total *= contextFactor(ctx)
        val critical = criticalAdvice != null
        var score = total.roundToInt().coerceIn(0, 100)
        if (critical) score = maxOf(score, rules.criticalFloor)
        var level = rules.levelFor(score)
        if (critical && level.ordinal < Level.DANGER.ordinal) level = Level.DANGER
        if (score == 0 && !critical) return Assessment.SAFE

        // category: highest summed contribution, fallback category only when nothing else fired
        val byCat = HashMap<String, Double>()
        contrib.forEach { (r, c) -> byCat[r.category] = (byCat[r.category] ?: 0.0) + c }
        val category = byCat.entries.filter { it.key != rules.fallbackCategory }.maxByOrNull { it.value }?.key
            ?: byCat.maxByOrNull { it.value }?.key ?: ""
        val info = rules.categories[category]

        val signals = ArrayList<Signal>()
        contrib.forEach { (r, c) -> signals += Signal(r.id, r.category, c.roundToInt(), r.label, r.critical) }
        combos.forEach { signals += Signal(it.id, category, it.bonus, it.label, false) }
        val top = signals.distinctBy { it.id }
            .sortedWith(compareByDescending<Signal> { it.critical }.thenByDescending { it.weight })
            .take(MAX_SIGNALS)

        val advice = when {
            critical -> criticalAdvice!!
            level == Level.SAFE -> ""
            else -> info?.advice ?: ""
        }
        return Assessment(score, level, category, info?.he ?: "", top, critical, advice)
    }

    private fun contextFactor(ctx: CallContext): Double {
        val w = rules.context
        var f = if (ctx.known == true) w.known else w.stranger * when (ctx.kind) {
            CallContext.NumberKind.FOREIGN -> w.foreign
            CallContext.NumberKind.HIDDEN -> w.hidden
            else -> 1.0
        }
        if (ctx.direction == CallContext.Direction.OUTGOING) f *= w.outgoing
        return f
    }

    companion object {
        const val MAX_SIGNALS = 5
    }
}
