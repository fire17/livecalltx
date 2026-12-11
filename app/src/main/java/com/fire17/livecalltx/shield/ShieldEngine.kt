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
    private var prevSentences: List<String> = emptyList()  // b3: previous turn (either speaker) for `unlessNear`

    @Synchronized
    fun onTurn(turn: ShieldTurn, ctx: CallContext): Assessment {
        turnIndex++
        val sentences = ShieldText.sentences(turn.text)
        if (sentences.isEmpty()) return last
        val near = prevSentences + sentences
        prevSentences = sentences
        val firedNow = ArrayList<Rules.Rule>()
        var clauses: List<String>? = null  // b9: split lazily, only when a clause-scoped rule needs it
        for (r in rules.rules) {
            if (!r.speaker.matches(turn.speaker)) continue
            val a = r.after
            if (a != null && a.kinds.none { k -> lastKindTurn[k]?.let { turnIndex - it <= a.withinTurns } == true }) continue
            val hit = sentences.any { r.firesOn(it) } ||
                (r.clause && (clauses ?: ShieldText.clauses(turn.text).also { clauses = it }).any { r.firesOn(it) })
            if (hit && !r.blockedNear(near)) firedNow += r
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
    fun peek(turn: ShieldTurn, ctx: CallContext): Assessment = peek(listOf(turn), ctx)

    /**
     * b5 (owner live miss: the far side's code ask and my digits were BOTH still open utterances, so "digits after a code
     * ask" never fired): peek several open utterances in the order they began (e.g. the far side's ask, then my reply).
     */
    @Synchronized
    fun peek(turns: List<ShieldTurn>, ctx: CallContext): Assessment {
        val h = HashMap(hits); val k = HashMap(lastKindTurn); val f = LinkedHashMap(firedRules)
        val ti = turnIndex; val ca = criticalAdvice; val l = last; val ps = prevSentences
        return try { var a = last; for (t in turns) a = onTurn(t, ctx); a } finally {
            hits.clear(); hits.putAll(h); lastKindTurn.clear(); lastKindTurn.putAll(k); firedRules.clear(); firedRules.putAll(f)
            turnIndex = ti; criticalAdvice = ca; last = l; prevSentences = ps
        }
    }

    @Synchronized
    fun current(): Assessment = last

    @Synchronized
    fun reset() {
        hits.clear(); lastKindTurn.clear(); firedRules.clear()
        turnIndex = 0; criticalAdvice = null; last = Assessment.SAFE; prevSentences = emptyList()
    }

    private fun contribution(r: Rules.Rule): Double {
        val n = hits[r.id] ?: 0
        if (n == 0) return 0.0
        val d = rules.repeatDecay
        val geo = if (d == 1.0) n.toDouble() else (1 - d.pow(n)) / (1 - d)
        return r.weight * geo
    }

    private fun assess(ctx: CallContext): Assessment {
        // b3: outgoing call to a saved contact (the user dialled their own bank / family) -> optional policy
        val ok = rules.outgoingKnown?.takeIf { ctx.direction == CallContext.Direction.OUTGOING && ctx.known == true }
        val fired = firedRules.values.filter { ok == null || it.kind !in ok.ignoreKinds }
        val anyPrimary = fired.any { !it.booster }
        val active = fired.filter { anyPrimary || !it.booster }
        if (active.isEmpty()) return Assessment.SAFE
        val contrib = active.associateWith { contribution(it) }

        val sorted = contrib.values.sortedDescending()
        var total = 0.0
        sorted.forEachIndexed { i, c -> total += c * rules.stack[minOf(i, rules.stack.lastIndex)] }

        val kinds = active.map { it.kind }.toSet()
        val combos = rules.combos.filter { kinds.containsAll(it.all) }
        total += minOf(rules.comboCap.toDouble(), combos.sumOf { it.bonus }.toDouble())

        total *= contextFactor(ctx)
        var critical = criticalAdvice != null
        if (ok != null) critical = critical && ok.criticalFloor && active.any { it.critical }
        var score = total.roundToInt().coerceIn(0, 100)
        if (critical) score = maxOf(score, rules.criticalFloor)
        else {
            for (cap in rules.caps) if (kinds.containsAll(cap.kinds) && cap.unless.none { it in kinds }) score = minOf(score, cap.max)
            if (ok?.max != null) score = minOf(score, ok.max)
        }
        var level = rules.levelFor(score)
        if (critical && level.ordinal < Level.DANGER.ordinal) level = Level.DANGER
        if (score == 0 && !critical) return Assessment.SAFE

        // category: highest summed contribution, fallback category only when nothing else fired
        val byCat = HashMap<String, Double>()
        contrib.forEach { (r, c) -> if (r.weight > 0) byCat[r.category] = (byCat[r.category] ?: 0.0) + c }  // b3: weight-0 markers never pick it
        val category = byCat.entries.filter { it.key != rules.fallbackCategory }.maxByOrNull { it.value }?.key
            ?: byCat.maxByOrNull { it.value }?.key ?: ""
        val info = rules.categories[category]

        val signals = ArrayList<Signal>()
        contrib.forEach { (r, c) -> if (r.weight > 0) signals += Signal(r.id, r.category, c.roundToInt(), r.label, r.critical && critical) }
        combos.forEach { signals += Signal(it.id, category, it.bonus, it.label, false) }
        val top = signals.distinctBy { it.id }
            .sortedWith(compareByDescending<Signal> { it.critical }.thenByDescending { it.weight })
            .take(MAX_SIGNALS)

        val advice = when {
            critical -> criticalAdvice ?: rules.criticalAdvice
            level == Level.SAFE -> ""
            else -> info?.advice ?: ""
        }
        return Assessment(score, level, category, info?.he ?: "", top, critical, advice, kinds)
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
