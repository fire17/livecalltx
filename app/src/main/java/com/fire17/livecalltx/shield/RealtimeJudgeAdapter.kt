package com.fire17.livecalltx.shield

import com.fire17.livecalltx.stt.ApiPlanRoute
import com.fire17.livecalltx.stt.LiveCall
import com.fire17.livecalltx.stt.RealtimeTranscriber

/**
 * β Shield: plugs the Realtime 2.1 silent judge ([RealtimeJudge]) into the app's [Judge] contract.
 * FAR → [המתקשר]/CALLER, ME → USER. The call context goes in once (and again only if it changes),
 * without the number. Summaries feed a [RollingSummary] whose view goes to [onSummary] for the screen.
 */
class RealtimeJudgeAdapter(
    url: String,
    key: String,
    private val cfg: JudgeProtocol.Config,
    private val listener: Judge.Listener,
    private val onSummary: (RollingSummary.View) -> Unit = {},
    dialer: RealtimeTranscriber.Dialer = ApiPlanRoute.realtime21,
    onState: (String) -> Unit = {},
    timer: LiveCall.Timer = LiveCall.Timer.DEFAULT,
    clock: () -> Long = System::currentTimeMillis,
) : Judge {

    val rolling = RollingSummary()
    private var lastCtx: Triple<String, Boolean?, String>? = null
    // Keep transport callbacks ordered and outside the transport lock (Shield -> judge is the opposite lock order).
    private val notifications = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "shield-availability").also { it.isDaemon = true }
    }
    @Volatile private var observedEpoch = 0
    @Volatile private var observedHealth = 0L
    private var usable = false
    private fun live(stamp: JudgeStamp) = !ended && stamp.isCurrent() &&
        stamp.session == observedEpoch && stamp.health == observedHealth
    @Volatile private var ended = false
    // Serializes callback entry with close(), but NEVER cache or transport operations. Shield detaches under its
    // call lock and closes outside it; runtime UI notifications are asynchronous, avoiding reverse UI-lock coupling.
    private val deliveryLock = Any()
    private fun deliver(stamp: JudgeStamp, f: () -> Unit): Boolean = synchronized(deliveryLock) {
        if (!live(stamp)) false else { f(); true }
    }
    private fun notifyOrdered(f: () -> Unit) {
        if (!ended) runCatching { notifications.execute { if (!ended) f() } }
    }

    private val judge = RealtimeJudge(url, key, cfg, object : RealtimeJudge.Listener {
        override fun onVerdict(v: JudgeProtocol.Verdict) {} // production uses the evidence-bearing callback below
        override fun onVerdictEvidence(v: JudgeProtocol.Verdict, stamp: JudgeStamp, eligible: Boolean) = notifyOrdered {
            if (!eligible || !live(stamp)) return@notifyOrdered
            rolling.onVerdict(v, replaceNow = true)
            val view = rolling.view() // cache work may block; keep it OUTSIDE the delivery/close lock
            val delivered = deliver(stamp) {
                usable = true
                listener.onVerdict(JudgeVerdict(v.score, v.level, v.category, v.signals, v.asked, v.given, v.now,
                    session = stamp.session, currentSession = true, healthGeneration = stamp.health,
                    deliveryCurrent = { live(stamp) }))
                if (live(stamp)) listener.onSummary(view, stamp)
                if (live(stamp)) onSummary(view) // optional legacy observer; production uses scoped listener
            }
            if (!delivered || !live(stamp)) rolling.clear()
        }
        override fun onSummary(s: JudgeProtocol.Summary) {} // production uses qualified summary evidence
        override fun onSummaryEvidence(s: JudgeProtocol.Summary, stamp: JudgeStamp, eligible: Boolean) = notifyOrdered {
            if (!eligible || !usable || !live(stamp)) return@notifyOrdered
            rolling.onSummary(s)
            val view = rolling.view()
            val delivered = deliver(stamp) {
                listener.onSummary(view, stamp)
                if (live(stamp)) onSummary(view)
            }
            if (!delivered || !live(stamp)) rolling.clear()
        }
        override fun onAvailabilityState(label: String, stamp: JudgeStamp) = notifyOrdered {
            if (stamp.session < observedEpoch || stamp.health < observedHealth) return@notifyOrdered
            observedEpoch = stamp.session; observedHealth = stamp.health; usable = false
            rolling.clear()
            val a = when (label) {
                "JUDGE_CONNECTING", "JUDGE_READY" -> JudgeAvailability.LOADING
                "JUDGE_RECONNECTING" -> JudgeAvailability.RECONNECTING
                "JUDGE_GAVE_UP" -> JudgeAvailability.GAVE_UP
                else -> JudgeAvailability.UNAVAILABLE
            }
            synchronized(deliveryLock) {
                if (!ended) listener.onAvailability(a, stamp)
                if (!ended) onState(label)
            }
        }

    }, dialer, timer, clock).also { it.start() }

    @Synchronized override fun onTurn(turn: ShieldTurn, ctx: CallContext) {
        context(ctx)
        judge.onTurn(speaker(turn), turn.text)
    }

    @Synchronized override fun onPartial(turn: ShieldTurn, ctx: CallContext) {
        context(ctx)
        judge.onPartial(speaker(turn), turn.text)
    }

    override val partialsSent: Int get() = judge.partialsSent
    override val replacements: Int get() = judge.replacements
    override val errors: Int get() = judge.errors
    override val lastError: String get() = judge.lastError
    override val wsReconnects: Int get() = judge.reconnects
    override val watchdogResets: Int get() = judge.watchdogResets
    override val inflightMsMax: Long get() = judge.inflightMsMax
    override val stallLastEvent: String get() = judge.stallLastEvent
    override val stallSilenceMs: Long get() = judge.stallSilenceMs
    override val stallMutations: Int get() = judge.stallMutations
    override val requestPhase: String get() = judge.requestPhase
    override val recoveryAttempts: Int get() = judge.recoveryAttempts
    override val stallRequestPhase: String get() = judge.stallRequestPhase
    override val stallAckSeen: Boolean get() = judge.stallAckSeen

    private fun context(ctx: CallContext) {
        val c = Triple(ctx.direction.id, ctx.known, ctx.kind.id)
        if (c != lastCtx) { lastCtx = c; judge.setContext(c.first, c.second, c.third) }
    }

    private fun speaker(turn: ShieldTurn) = if (turn.speaker == Speaker.FAR) JudgeProtocol.Speaker.CALLER else JudgeProtocol.Speaker.USER

    override fun close() {
        synchronized(deliveryLock) { if (ended) return; ended = true; usable = false }
        judge.close(); notifications.shutdownNow(); rolling.clear()
    }

    override fun toString() = "RealtimeJudgeAdapter([redacted])"
}
