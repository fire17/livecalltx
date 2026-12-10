package com.fire17.livecalltx.call

/**
 * v0.3.1: feeds [CallStateMachine] from the two Android signals WITHOUT spurious call ends, and says why each
 * recording stopped. Pure JVM (unit-tested).
 *
 * v0.3.0 bug (2.9 s session while the call was still OFFHOOK): without the telephony callback, every audio-mode change
 * was fed as Cellular(ModeMap.cellOf(mode)). A brief MODE_NORMAL flicker, or a cellular call switching to
 * MODE_IN_COMMUNICATION (Wi-Fi calling, some OEM call paths), mapped to IDLE and ended the call AT ONCE; the 5 s
 * cooldown then refused the restart and no further mode change came. Now:
 *  - with the telephony callback, ONLY telephony ends a cellular call (the mode is used for VoIP only);
 *  - from the mode alone, IN_CALL and any VoIP mode both count as "in a call", and the call ends only after the mode
 *    has been out of a call for [stopDebounceMs] (checked on [tick]).
 */
class CallSignals(private val machine: CallStateMachine, private val stopDebounceMs: Long = 3_000) {
    /** True once the TelephonyCallback is registered (READ_PHONE_STATE granted). */
    var hasTelephony = false

    private var modeInCall = false
    private var modeLeftCallAt: Long? = null

    /** Why a Stop happened, as a fixed label for DiagStore. */
    class Out(val actions: List<CallAction>, val stopReason: String?)

    fun telephony(state: CellState, now: Long): Out =
        Out(machine.onEvent(CallEvent.Cellular(state), now), "CALL_ENDED")

    fun mode(mode: Int, now: Long): Out {
        val acts = machine.onEvent(CallEvent.AudioMode(ModeMap.isVoip(mode)), now).toMutableList()
        if (!hasTelephony) {
            val inCall = ModeMap.cellOf(mode) == CellState.OFFHOOK || ModeMap.isVoip(mode)
            if (inCall) {
                modeLeftCallAt = null
                if (!modeInCall && ModeMap.cellOf(mode) == CellState.OFFHOOK) {
                    modeInCall = true
                    acts += machine.onEvent(CallEvent.Cellular(CellState.OFFHOOK), now)
                }
            } else if (modeInCall && modeLeftCallAt == null) {
                modeLeftCallAt = now
            }
        }
        return Out(acts, "VOIP_MODE_ENDED")
    }

    fun tick(now: Long): Out {
        val acts = machine.onEvent(CallEvent.Tick, now).toMutableList()
        var reason = "VOIP_MODE_ENDED"
        val left = modeLeftCallAt
        if (!hasTelephony && modeInCall && left != null && now - left >= stopDebounceMs) {
            modeInCall = false; modeLeftCallAt = null
            acts += machine.onEvent(CallEvent.Cellular(CellState.IDLE), now)
            reason = "CALL_ENDED_MODE"
        }
        return Out(acts, reason)
    }

    /** The host keeps ticking while a debounce is pending. */
    val needsTick: Boolean get() = machine.needsTick || modeLeftCallAt != null
}
