package com.fire17.livecalltx.shield

import org.json.JSONArray
import org.json.JSONObject

/**
 * v0.4.0: the per-call fraud shield, IN MEMORY ONLY (like CallScreenState: never saved, never logged, never sent).
 *  - L0 = [ShieldEngine] (rules from assets/shield/rules.json), runs on every FINAL turn of either side, in < 10 ms.
 *  - L1 = an optional [Judge] (attached by the app via [attachJudge]); its verdicts are fused in by [Fusion].
 *  - "ביקשו ממך" / "מסרת" chips come from [Chips] (fixed Hebrew labels we write, never the caller's words).
 * Lock order: CallScreenState -> Shield. Shield never calls back into CallScreenState while holding its own lock
 * ([onChange] runs after the lock is released).
 */
object Shield {
    @Volatile private var engine: ShieldEngine? = null
    private var fusion = Fusion()
    private var judgeFactory: ((Judge.Listener) -> Judge?)? = null
    private var initialJudgeState: (() -> JudgeAvailability)? = null
    private val uiNotifications = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "shield-ui-notify").also { it.isDaemon = true }
    }
    private fun signalRuntimeChange() { uiNotifications.execute { onChange?.invoke() } }
    private var judge: Judge? = null
    private var judgeWanted = false
    private var generation = 0
    private val asked = LinkedHashSet<String>()
    private val given = LinkedHashSet<String>()
    private var judgeNow = ""
    private var summaryText = ""
    private var lastAskAt = -1
    private var turnNo = 0
    @Volatile var judgeAvailability = JudgeAvailability.DISABLED; private set
    private var judgeSession = 0
    private var judgeHealth = 0L
    private var judgeTerminal = false
    const val DEGRADED_WARNING = "הבדיקה החכמה לא זמינה. רק כללים קבועים פעילים. ציון נמוך לא אומר שהשיחה בטוחה."
    private fun availabilityWarning(): String = when (judgeAvailability) {
        JudgeAvailability.AVAILABLE -> ""
        JudgeAvailability.DISABLED -> "הבדיקה החכמה כבויה. רק כללים קבועים פעילים. ציון נמוך לא אומר שהשיחה בטוחה."
        JudgeAvailability.LOADING -> "הבדיקה החכמה עדיין נטענת. רק כללים קבועים פעילים. ציון נמוך לא אומר שהשיחה בטוחה."
        JudgeAvailability.RECONNECTING -> "הבדיקה החכמה מתחברת מחדש. רק כללים קבועים פעילים. ציון נמוך לא אומר שהשיחה בטוחה."
        else -> DEGRADED_WARNING
    }

    /** Genie Link counters (numbers only): FINAL turns that reached the engine per side + the highest score this call.
     * Reset when a call begins, kept after it ends so the link can still show where the chain broke. */
    @Volatile var turnsFar = 0; private set
    @Volatile var turnsMe = 0; private set
    @Volatile var scoreMax = 0; private set

    @Volatile var context: CallContext = CallContext.NONE; private set
    @Volatile var assessment: Assessment = Assessment.SAFE; private set
    /** A fixed label when the L1 judge was asked for but can't run this call (e.g. no key). "" = nothing to say. */
    @Volatile var judgeNote: String = ""; private set
    /** The judge factory reports why it returned null (fixed Hebrew text from the app, never call content). */
    fun judgeNote(note: String) { judgeNote = note }
    const val JUDGE_FAILED = "הבדיקה החכמה לא זמינה כרגע"
    /** Called (outside the lock) whenever the shown assessment changes. Set once by CallScreenState. */
    @Volatile var onChange: (() -> Unit)? = null

    val ready: Boolean get() = engine != null

    /** Load the rules (app start; tests pass the file text directly). A bad file leaves the shield off, never crashes. */
    @Synchronized fun install(rulesJson: String): Boolean = runCatching {
        val r = Rules.parse(rulesJson)
        engine = ShieldEngine(r)
        fusion = Fusion(categoryInfo = { r.categoryInfo(it) })
        true
    }.getOrDefault(false)

    /** App/service start: load assets/shield/rules.json once. */
    fun ensure(app: android.content.Context) {
        if (engine != null) return
        runCatching { app.assets.open(RULES_ASSET).bufferedReader(Charsets.UTF_8).use { install(it.readText()) } }
    }
    const val RULES_ASSET = "shield/rules.json"

    /** The app plugs the L1 judge in here (null factory = L0 only). Takes effect from the next call. */
    @Synchronized fun attachJudge(factory: ((Judge.Listener) -> Judge?)?) { judgeFactory = factory; initialJudgeState = null }
    @Synchronized fun attachJudge(initialState: () -> JudgeAvailability, factory: ((Judge.Listener) -> Judge?)?) {
        judgeFactory = factory; initialJudgeState = initialState
    }

    /** A call (or the demo) starts: fresh state + the CallContext priors. */
    fun begin(ctx: CallContext) {
        val old = synchronized(this) {
            val old = resetLocked()
            zeroCounters()
            context = ctx
            judgeNote = ""
            judgeAvailability = if (judgeFactory == null) JudgeAvailability.DISABLED else
                runCatching { initialJudgeState?.invoke() ?: JudgeAvailability.LOADING }.getOrDefault(JudgeAvailability.UNAVAILABLE)
            // Local configuration is resolved BEFORE speech; only an eligible loading call may dial lazily.
            judgeWanted = judgeFactory != null && judgeAvailability == JudgeAvailability.LOADING
            judgeSession = 0; judgeHealth = 0; judgeTerminal = false
            old
        }
        runCatching { old?.close() } // never close/join an adapter worker while holding the Shield lock
        onChange?.invoke()
    }

    /** CallContext learned late (e.g. the number arrived after OFFHOOK). */
    fun context(ctx: CallContext) { synchronized(this) { context = ctx }; onChange?.invoke() }

    /** One FINAL (committed) turn: evidence, chips, judge. Still-spoken text goes through [onPartial]. */
    fun onTurn(turn: ShieldTurn) {
        if (turn.text.isBlank()) return
        val changed = synchronized(this) {
            val e = engine ?: return
            turnNo++
            if (turn.speaker == Speaker.ME) turnsMe++ else turnsFar++
            val before = assessment
            val a = runCatching { e.onTurn(turn, context) }.getOrNull() ?: return
            Chips.read(turn, asked.isNotEmpty() && turnNo - lastAskAt <= 3, a.critical)?.let { (ask, give) ->
                if (ask.isNotEmpty()) { asked.addAll(ask); lastAskAt = turnNo }
                given.addAll(give)
            }
            fusion.committed()
            l0Peak = maxOf(l0Peak, a.score)
            assessment = fusion.l0(a)
            scoreMax = maxOf(scoreMax, assessment.score)
            openJudge()
            runCatching { judge?.onTurn(turn, context) }
            assessment != before
        }
        if (changed) onChange?.invoke()
    }

    /** b3 Genie Link counter: provisional (still-spoken) utterances scored this call. Numbers only. */
    @Volatile var peeks = 0; private set
    /** b3 Genie Link counters: utterances of a final-less engine committed on silence / when the side's next item began. */
    @Volatile var commitsByTimeout = 0; private set
    @Volatile var commitsByNextItem = 0; private set
    /** Called by CallScreenState right before it commits a final-less utterance through [onTurn]. */
    fun countCommit(byTimeout: Boolean) { if (byTimeout) commitsByTimeout++ else commitsByNextItem++ }
    /** b5 Genie Link counters (numbers only): L0's own peak this call, judge verdicts received + the last one's score (-1 = none). */
    @Volatile var l0Peak = 0; private set
    @Volatile var judgeVerdicts = 0; private set
    @Volatile var judgeLastScore = -1; private set
    /** b6 (owner AC7B466E) Genie Link counters: still-spoken texts sent to the judge / older versions it replaced. */
    val judgePartialsSent: Int get() = judge?.partialsSent ?: judgePartialsDone
    val judgeReplacements: Int get() = judge?.replacements ?: judgeReplacementsDone
    private var judgePartialsDone = 0
    private var judgeReplacementsDone = 0
    /** b10 Genie Link diag of the judge transport (numbers + a fixed ASCII label), kept after the call ends. */
    val judgeErrors: Int get() = judge?.errors ?: judgeDone.errors
    val judgeLastError: String get() = judge?.lastError ?: judgeDone.lastError
    val judgeWsReconnects: Int get() = judge?.wsReconnects ?: judgeDone.wsReconnects
    val judgeWatchdogResets: Int get() = judge?.watchdogResets ?: judgeDone.watchdogResets
    val judgeInflightMsMax: Long get() = judge?.inflightMsMax ?: judgeDone.inflightMsMax
    val judgeStallLastEvent: String get() = judge?.stallLastEvent ?: judgeDone.stallLastEvent
    val judgeStallSilenceMs: Long get() = judge?.stallSilenceMs ?: judgeDone.stallSilenceMs
    val judgeStallMutations: Int get() = judge?.stallMutations ?: judgeDone.stallMutations
    val judgeRequestPhase: String get() = judge?.requestPhase ?: "none"
    val judgeRecoveryAttempts: Int get() = judge?.recoveryAttempts ?: judgeDone.recoveryAttempts
    val judgeStallRequestPhase: String get() = judge?.stallRequestPhase ?: judgeDone.stallRequestPhase
    val judgeStallAckSeen: Boolean get() = judge?.stallAckSeen ?: judgeDone.stallAckSeen
    private data class JudgeDiag(val errors: Int = 0, val lastError: String = "none", val wsReconnects: Int = 0,
                                 val watchdogResets: Int = 0, val inflightMsMax: Long = 0L,
                                 val stallLastEvent: String = "none", val stallSilenceMs: Long = -1L, val stallMutations: Int = -1,
                                 val recoveryAttempts: Int = 0, val stallRequestPhase: String = "none", val stallAckSeen: Boolean = false)
    private var judgeDone = JudgeDiag()

    /** b2: the judge opens LAZILY (first committed or still-spoken text), so its socket never races the STT dials. */
    private fun openJudge() {
        if (judge != null || !judgeWanted) return
        judgeWanted = false
        val gen = generation
        judge = runCatching { judgeFactory?.invoke(object : Judge.Listener {
            override fun onVerdict(v: JudgeVerdict) = onVerdict(gen, v)
            override fun onState(state: JudgeAvailability, session: Int) = onJudgeState(gen, state, session, 0L)
            override fun onAvailability(state: JudgeAvailability, stamp: JudgeStamp) = onJudgeState(gen, state, stamp.session, stamp.health)
            override fun onSummary(view: RollingSummary.View, stamp: JudgeStamp) = onScopedSummary(gen, view, stamp)
        }) }.onFailure { judgeNote = JUDGE_FAILED }.getOrNull()
        if (judge == null && judgeAvailability == JudgeAvailability.LOADING) { judgeAvailability = JudgeAvailability.UNAVAILABLE; assessment = fusion.invalidateJudge() }
    }

    private fun zeroCounters() { judgePartialsDone = 0; judgeReplacementsDone = 0; judgeDone = JudgeDiag(); turnsFar = 0; turnsMe = 0; scoreMax = 0; peeks = 0; commitsByTimeout = 0; commitsByNextItem = 0
        l0Peak = 0; judgeVerdicts = 0; judgeLastScore = -1 }

    /**
     * b3 (owner ACC72D2D: threat detection must be continuous, in real time): an utterance STILL BEING SPOKEN. Scored with
     * [ShieldEngine.peek] (no evidence committed, no judge, no chips), so the meter moves while the person talks; the
     * same words are committed later by [onTurn] (its final, or CallScreenState committing a final-less item).
     */
    fun onPartial(turn: ShieldTurn) = onPartial(listOf(turn))

    /** b5: every still-open utterance (both sides), oldest first, so "my digits right after their code ask" fires live. */
    fun onPartial(turns: List<ShieldTurn>) {
        val open = turns.filter { it.text.isNotBlank() }
        if (open.isEmpty()) return
        val changed = synchronized(this) {
            val e = engine ?: return
            peeks++
            // b6 (owner AC7B466E): the judge hears still-spoken text too (one live item per speaker, replaced as it grows;
            // the judge keeps at most one partial per speaker in flight). Same throttle as the peek (CallScreenState.PEEK_MS).
            openJudge()
            judge?.let { j -> for (t in open) runCatching { j.onPartial(t, context) } }
            val before = assessment
            val a = runCatching { e.peek(open, context) }.getOrNull() ?: return
            if (a.score <= e.current().score && !a.critical) return@synchronized false
            l0Peak = maxOf(l0Peak, a.score)
            assessment = fusion.l0(a)
            scoreMax = maxOf(scoreMax, assessment.score)
            assessment != before
        }
        if (changed) onChange?.invoke()
    }

    private fun onJudgeState(gen: Int, state: JudgeAvailability, epoch: Int, health: Long) {
        synchronized(this) {
            if (gen != generation || epoch < judgeSession || health < judgeHealth || judgeTerminal) return
            judgeSession = epoch; judgeHealth = health
            // AVAILABLE is never accepted as a transport event: only a valid current-session report restores it.
            judgeAvailability = if (state == JudgeAvailability.AVAILABLE) JudgeAvailability.LOADING else state
            if (state == JudgeAvailability.GAVE_UP) judgeTerminal = true
            assessment = fusion.invalidateJudge()
            scoreMax = maxOf(scoreMax, assessment.score)
            judgeNow = ""; summaryText = ""
        }
        signalRuntimeChange()
    }

    private fun onVerdict(gen: Int, v: JudgeVerdict) {
        synchronized(this) {
            if (gen != generation || judgeTerminal || !v.currentSession || !v.deliveryCurrent() ||
                v.session != judgeSession || v.healthGeneration != judgeHealth || judgeAvailability == JudgeAvailability.DISABLED) return
            judgeAvailability = JudgeAvailability.AVAILABLE
            judgeVerdicts++; judgeLastScore = v.score.coerceIn(0, 100)
            assessment = fusion.judge(v)
            scoreMax = maxOf(scoreMax, assessment.score)
            asked.addAll(v.asked.filter { it.isNotBlank() }.map { it.take(24) })
            given.addAll(v.given.filter { it.isNotBlank() }.map { it.take(24) })
            judgeNow = v.now.take(120)
        }
        signalRuntimeChange()
    }

    /**
     * The judge's rolling summary (RealtimeJudgeAdapter → RollingSummary.View): "מה קורה עכשיו", a longer summary, and
     * asked/given labels. Model-written short Hebrew; lives in memory only, shown on the local screen only.
     */
    fun onSummary(now: String?, summary: String?, asked: List<String> = emptyList(), given: List<String> = emptyList()) {
        synchronized(this) {
            if (judge == null || judgeAvailability != JudgeAvailability.AVAILABLE) return
            now?.takeIf { it.isNotBlank() }?.let { judgeNow = it.take(120) }
            summary?.let { summaryText = it.take(600) }
            this.asked.addAll(asked.filter { it.isNotBlank() }.map { it.take(24) })
            this.given.addAll(given.filter { it.isNotBlank() }.map { it.take(24) })
        }
        signalRuntimeChange()
    }

    /** Every production summary is fenced at the sink, under the SAME call-state lock as end()/begin(). */
    private fun onScopedSummary(gen: Int, view: RollingSummary.View, stamp: JudgeStamp) {
        synchronized(this) {
            if (gen != generation || judgeTerminal || judgeAvailability != JudgeAvailability.AVAILABLE ||
                stamp.session != judgeSession || stamp.health != judgeHealth || !stamp.isCurrent()) return
            judgeNow = view.now.take(120); summaryText = view.summary.take(600)
            asked.addAll(view.asked.filter { it.isNotBlank() }.map { it.take(24) })
            given.addAll(view.given.filter { it.isNotBlank() }.map { it.take(24) })
        }
        signalRuntimeChange()
    }

    /** Call over: forget everything (and close the judge outside the state lock). */
    fun end() {
        val old = synchronized(this) { val old = resetLocked(); context = CallContext.NONE; judgeNote = ""; old }
        runCatching { old?.close() }; onChange?.invoke()
    }

    private fun resetLocked(): Judge? {
        generation++
        judge?.let { j -> judgePartialsDone = j.partialsSent; judgeReplacementsDone = j.replacements
            judgeDone = JudgeDiag(j.errors, j.lastError, j.wsReconnects, j.watchdogResets, j.inflightMsMax,
                j.stallLastEvent, j.stallSilenceMs, j.stallMutations, j.recoveryAttempts, j.stallRequestPhase, j.stallAckSeen) }
        val old = judge; judge = null; judgeWanted = false
        engine?.reset(); fusion.reset()
        assessment = Assessment.SAFE; asked.clear(); given.clear(); judgeNow = ""; summaryText = ""; lastAskAt = -1; turnNo = 0
        return old
    }

    /** "מה קורה עכשיו": the judge's line when it has one, else built from L0's strongest signals. */
    @Synchronized fun now(): String {
        val a = assessment
        // Critical rule advice wins over any model explanation, including an earlier benign report.
        if (a.critical) return a.advice.ifBlank { Fusion.CRITICAL_ADVICE } +
            if (judgeAvailability != JudgeAvailability.AVAILABLE) " הסבר הבדיקה החכמה אינו זמין." else ""
        if (judgeAvailability != JudgeAvailability.AVAILABLE) {
            val risk = when {
                a.level == Level.STOP || a.score >= Level.STOP.from -> a.advice.ifBlank { Fusion.genericAdvice(Level.STOP) }
                a.level != Level.SAFE -> a.signals.take(2).joinToString(" · ") { it.label }.ifBlank { "הכללים זיהו סימנים חשודים בשיחה." }
                else -> "נבדקים כללים קבועים בלבד; ציון נמוך אינו אישור לבטיחות השיחה."
            }
            return "$risk הסבר הבדיקה החכמה אינו זמין."
        }
        if (judgeNow.isNotBlank() && a.level != Level.SAFE) return judgeNow
        return if (a.signals.isNotEmpty()) a.signals.take(2).joinToString(" · ") { it.label }
        else if (a.level != Level.SAFE || a.score >= Level.SUSPICIOUS.from)
            a.advice.ifBlank { Fusion.genericAdvice(a.level) }
        else if (turnNo == 0) "מקשיב לשיחה…" else "לא זוהה שום דבר חשוד בינתיים."
    }

    /** For the call screen only (local WebView). Score, level, labels, advice: fixed text from rules.json / here. */
    @Synchronized fun json(): JSONObject {
        val a = assessment
        return JSONObject().put("ready", ready).put("score", a.score).put("level", a.level.id).put("levelHe", a.level.he)
            .put("category", a.category).put("categoryHe", a.categoryHe).put("critical", a.critical)
            .put("signals", JSONArray(a.signals.map { it.label })).put("advice", a.advice).put("now", now())
            .put("asked", JSONArray(asked.toList())).put("given", JSONArray(given.toList()))
            .put("summary", if (judgeAvailability == JudgeAvailability.AVAILABLE && !a.critical && a.level != Level.STOP) summaryText else "").put("source", fusion.source()).put("judgeNote", judgeNote)
            .put("judgeAvailability", judgeAvailability.id).put("judgeAvailable", judgeAvailability == JudgeAvailability.AVAILABLE)
            .put("judgeWarning", availabilityWarning()).put("scoreMax", scoreMax).put("l0Peak", l0Peak)
    }

    /** For the Genie Link / diag: numbers and labels only, never words from the call. */
    @Synchronized fun diag(): String = "shield=${assessment.score}/${assessment.level.id}/${assessment.category.ifBlank { "none" }}"

    /** Tests only. */
    fun resetForTests() {
        val old = synchronized(this) {
            val old = resetLocked(); zeroCounters(); context = CallContext.NONE; judgeFactory = null; initialJudgeState = null; engine = null
            judgeAvailability = JudgeAvailability.DISABLED; judgeSession = 0; judgeHealth = 0; judgeTerminal = false; old
        }
        runCatching { old?.close() }
    }
}

/**
 * The chips: what the other side ASKED for, and what I GAVE. Fixed Hebrew labels, matched on simple stems.
 * Far side → asked; me → given (digits count as "given" only right after a code ask, or when L0 flagged it critical).
 */
object Chips {
    private val ASKS = listOf(
        "קוד אימות" to Regex("קוד|סיסמה חד|OTP|SMS|הודעה עם מספר", RegexOption.IGNORE_CASE),
        "פרטי כרטיס" to Regex("כרטיס|אשראי|CVV|תוקף|שלוש הספרות", RegexOption.IGNORE_CASE),
        "תעודת זהות" to Regex("תעודת זהות|ת\\.ז|תז\\b|מספר זהות"),
        "סיסמה" to Regex("סיסמ"),
        "כסף" to Regex("להעביר|העברה|ביט|פייבוקס|bit|paybox|גיפט|כרטיס מתנה|קריפטו|ביטקוין|מזומן", RegexOption.IGNORE_CASE),
        "התקנת אפליקציה" to Regex("anydesk|teamviewer|אני דסק|טים ויואר|תתקין|להתקין|תוריד", RegexOption.IGNORE_CASE),
    )
    private val DIGITS = Regex("(\\d[\\s-]?){4,}")

    /** Returns (asked labels, given labels) for one turn, or null when nothing matched. */
    fun read(turn: ShieldTurn, recentAsk: Boolean, critical: Boolean): Pair<List<String>, List<String>>? {
        val t = turn.text
        return when (turn.speaker) {
            Speaker.FAR -> ASKS.filter { it.second.containsMatchIn(t) && looksLikeAsk(t) }.map { it.first }
                .takeIf { it.isNotEmpty() }?.let { it to emptyList() }
            Speaker.ME -> {
                val give = ArrayList<String>()
                if (DIGITS.containsMatchIn(t) && (recentAsk || critical)) give.add("קוד / ספרות")
                if (Regex("כרטיס|אשראי").containsMatchIn(t) && DIGITS.containsMatchIn(t)) give.add("פרטי כרטיס")
                if (Regex("העברתי|שלחתי כסף|התקנתי").containsMatchIn(t)) give.add(if (t.contains("התקנתי")) "התקנתי אפליקציה" else "כסף")
                give.takeIf { it.isNotEmpty() }?.let { emptyList<String>() to it }
            }
        }
    }

    /** A request, not a warning ("הבנק לעולם לא יבקש קוד" is not an ask). */
    private fun looksLikeAsk(t: String) = !Regex("לעולם|אף פעם|לא יבקש|אל תמסור|אל תמסרי").containsMatchIn(t)
}
