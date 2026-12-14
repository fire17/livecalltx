package com.fire17.livecalltx.shield

/**
 * v0.4.0 L1 judge plug point (Realtime 2.1 judge plugs in via RealtimeJudgeAdapter, owned by the lead).
 * Fusion on screen: shown score = max(L0, smoothed judge score), with hysteresis (see [Fusion]).
 */

/** L1 judge output (mirrors the forced `report` tool of judge.json). */
data class JudgeVerdict(
    val score: Int,
    val level: String,
    val category: String,
    val signals: List<String>,
    val asked: List<String>,
    val given: List<String>,
    val now: String,
    val session: Int = 0,
    val currentSession: Boolean = true,
    val healthGeneration: Long = 0,
    val deliveryCurrent: () -> Boolean = { true },
)

/** The L1 judge plug point. Implementations must be non-blocking; verdicts arrive on any thread. */
interface Judge {
    fun interface Listener {
        fun onVerdict(v: JudgeVerdict)
        /** Runtime availability, fixed labels only; a socket opening is NOT a valid AI assessment. */
        fun onState(state: JudgeAvailability, session: Int) {}
        fun onAvailability(state: JudgeAvailability, stamp: JudgeStamp) { onState(state, stamp.session) }
        fun onSummary(view: RollingSummary.View, stamp: JudgeStamp) {}
    }
    fun onTurn(turn: ShieldTurn, ctx: CallContext)
    /** b6: an utterance still being spoken (replaced as it grows; its committed [onTurn] supersedes it). */
    fun onPartial(turn: ShieldTurn, ctx: CallContext) {}
    /** b6 diag counts (numbers only): partial texts sent, older versions replaced. */
    val partialsSent: Int get() = 0
    val replacements: Int get() = 0
    /** b10 diag (numbers and fixed ASCII labels only). */
    val errors: Int get() = 0
    val lastError: String get() = "none"
    val wsReconnects: Int get() = 0
    val watchdogResets: Int get() = 0
    val inflightMsMax: Long get() = 0L
    /** b11 stall diag at the last watchdog trip ("none" / -1 = no stall). */
    val stallLastEvent: String get() = "none"
    val stallSilenceMs: Long get() = -1L
    val stallMutations: Int get() = -1
    val requestPhase: String get() = "none"
    val recoveryAttempts: Int get() = 0
    val stallRequestPhase: String get() = "none"
    val stallAckSeen: Boolean get() = false
    fun close()
}

/** Health of L1, independent from the risk score and L0 readiness. */
enum class JudgeAvailability(val id: String) {
    DISABLED("disabled"), LOADING("loading"), AVAILABLE("available"), RECONNECTING("reconnecting"),
    UNAVAILABLE("unavailable"), NO_KEY("no_key"), GAVE_UP("gave_up");
    companion object {
        fun configured(enabled: Boolean, hasKey: Boolean, endpointAllowed: Boolean) = when {
            !enabled -> DISABLED
            !hasKey -> NO_KEY
            !endpointAllowed -> UNAVAILABLE
            else -> LOADING
        }
    }
}

/** In-memory delivery provenance; IDs and callback contents are never exported to Genie. */
data class JudgeStamp(val session: Int, val health: Long, private val live: () -> Boolean) {
    fun isCurrent(): Boolean = live()
}
