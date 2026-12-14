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
    private var observedEpoch = 0
    private var usable = false
    @Volatile private var ended = false
    private fun notifyOrdered(f: () -> Unit) {
        if (!ended) runCatching { notifications.execute { if (!ended) f() } }
    }

    private val judge = RealtimeJudge(url, key, cfg, object : RealtimeJudge.Listener {
        override fun onVerdict(v: JudgeProtocol.Verdict) {} // production uses the evidence-bearing callback below
        override fun onObservedVerdict(v: JudgeProtocol.Verdict, epoch: Int, eligible: Boolean) = notifyOrdered {
            if (eligible && epoch == observedEpoch) {
                usable = true
                rolling.onVerdict(v)
                listener.onVerdict(JudgeVerdict(v.score, v.level, v.category, v.signals, v.asked, v.given, v.now,
                    session = epoch, currentSession = true))
                onSummary(rolling.view())
            }
        }
        override fun onSummary(s: JudgeProtocol.Summary) = notifyOrdered {
            if (usable) { rolling.onSummary(s); onSummary(rolling.view()) }
        }
        override fun onRuntimeState(label: String, epoch: Int) = notifyOrdered {
            if (epoch < observedEpoch) return@notifyOrdered
            observedEpoch = epoch; usable = false
            val a = when (label) {
                "JUDGE_CONNECTING", "JUDGE_READY" -> JudgeAvailability.LOADING
                "JUDGE_RECONNECTING" -> JudgeAvailability.RECONNECTING
                "JUDGE_GAVE_UP" -> JudgeAvailability.GAVE_UP
                else -> JudgeAvailability.UNAVAILABLE
            }
            listener.onState(a, epoch)
            onState(label)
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

    private fun context(ctx: CallContext) {
        val c = Triple(ctx.direction.id, ctx.known, ctx.kind.id)
        if (c != lastCtx) { lastCtx = c; judge.setContext(c.first, c.second, c.third) }
    }

    private fun speaker(turn: ShieldTurn) = if (turn.speaker == Speaker.FAR) JudgeProtocol.Speaker.CALLER else JudgeProtocol.Speaker.USER

    override fun close() {
        ended = true; judge.close(); notifications.shutdownNow(); rolling.clear()
    }

    override fun toString() = "RealtimeJudgeAdapter([redacted])"
}
