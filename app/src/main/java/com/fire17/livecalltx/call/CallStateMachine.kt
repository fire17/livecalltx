package com.fire17.livecalltx.call

/**
 * Pure call-detection logic: no Android types, so every transition is unit-tested on the JVM.
 *
 * Inputs: cellular call state (TelephonyManager), the audio mode (MODE_IN_COMMUNICATION means a
 * VoIP call such as WhatsApp is live), window hints from the accessibility service (which VoIP
 * app is in front), and Ticks that drive the debounce timers.
 * Outputs: Start/Stop recording actions. At most one recording is ever open.
 */
enum class CellState { IDLE, RINGING, OFFHOOK }
enum class SourceKind { CELLULAR, VOIP, MANUAL }

sealed interface CallEvent {
    data class Cellular(val state: CellState, val number: String? = null) : CallEvent
    data class AudioMode(val inCommunication: Boolean) : CallEvent
    data class VoipHint(val pkg: String) : CallEvent
    data object Tick : CallEvent
    data object ManualToggle : CallEvent
}

sealed interface CallAction {
    data class Start(val kind: SourceKind, val label: String) : CallAction
    data class Stop(val kind: SourceKind) : CallAction
    /** The open recording turned out to be a VoIP call (WhatsApp etc. now report through telephony too). */
    data class Relabel(val label: String) : CallAction
}

class CallStateMachine(
    /** VoIP mode must hold this long before we record (absorbs a notification sound or a probe). */
    val startDebounceMs: Long = 1_500,
    /** VoIP mode must stay off this long before we stop (apps flicker the mode on reconnects). */
    val stopDebounceMs: Long = 3_000,
    /** A window hint labels a VoIP call if it was seen this recently. */
    val hintTtlMs: Long = 10 * 60_000,
    /** No automatic recording starts this soon after the previous one ended (the audio mode lingers after a hang-up). */
    val cooldownMs: Long = 5_000,
) {
    var autoRecord: Boolean = true

    var cell: CellState = CellState.IDLE; private set
    private var cellNumber: String? = null
    private var voipActive = false
    private var voipChangedAt = 0L
    private var hintPkg: String? = null
    private var hintAt = Long.MIN_VALUE / 2
    private var lastStopAt = Long.MIN_VALUE / 2
    private var label: String? = null
    /** A recording ended while the VoIP mode was still on: that mode belongs to the finished call. */
    private var voipConsumed = false

    /** Set when the recorder failed to open: no retries until the call (cellular and VoIP) is over. */
    var suppressed = false; private set

    /** The kind of the recording currently open, or null. */
    var recording: SourceKind? = null; private set

    /** True while a debounce timer is pending, so the host keeps ticking. */
    val needsTick: Boolean
        get() = (recording == null && voipActive && autoRecord && !suppressed && !voipConsumed) || (recording == SourceKind.VOIP && !voipActive)

    fun onEvent(e: CallEvent, now: Long): List<CallAction> {
        val out = mutableListOf<CallAction>()
        when (e) {
            is CallEvent.Cellular -> {
                val prev = cell
                cell = e.state
                if (!e.number.isNullOrBlank()) cellNumber = e.number
                when (e.state) {
                    CellState.OFFHOOK -> if (recording == null && autoRecord && !suppressed && now - lastStopAt >= cooldownMs) {
                        start(out, SourceKind.CELLULAR, cellNumber ?: if (prev == CellState.RINGING) "incoming" else "outgoing")
                    }
                    CellState.IDLE -> {
                        if (recording == SourceKind.CELLULAR) stop(out, now)
                        cellNumber = null
                    }
                    CellState.RINGING -> Unit
                }
            }
            is CallEvent.AudioMode -> if (e.inCommunication != voipActive) {
                voipActive = e.inCommunication
                voipChangedAt = now
                if (!voipActive) voipConsumed = false
            }
            is CallEvent.VoipHint -> { hintPkg = e.pkg; hintAt = now }
            CallEvent.ManualToggle -> if (recording == null) start(out, SourceKind.MANUAL, "manual") else stop(out, now)
            CallEvent.Tick -> Unit
        }
        evaluateVoip(out, now)
        // A "cellular" session whose audio is in VoIP mode is a WhatsApp/Telegram/... call: the app label wins.
        if (recording == SourceKind.CELLULAR && voipActive && cellNumber == null) {
            val l = voipLabel(now)
            if (l != label) { label = l; out += CallAction.Relabel(l) }
        }
        if (suppressed && cell == CellState.IDLE && !voipActive) suppressed = false
        return out
    }

    private fun evaluateVoip(out: MutableList<CallAction>, now: Long) {
        val held = now - voipChangedAt
        if (recording == null && voipActive && autoRecord && !suppressed && !voipConsumed && cell == CellState.IDLE &&
            held >= startDebounceMs && now - lastStopAt >= cooldownMs) {
            start(out, SourceKind.VOIP, voipLabel(now))
        } else if (recording == SourceKind.VOIP && !voipActive && held >= stopDebounceMs) {
            stop(out, now)
        }
    }

    private fun voipLabel(now: Long): String {
        val p = hintPkg
        return if (p != null && now - hintAt <= hintTtlMs) VoipApps.label(p) else "voip"
    }

    private fun start(out: MutableList<CallAction>, kind: SourceKind, label: String) {
        recording = kind
        this.label = label
        out += CallAction.Start(kind, label)
    }

    private fun stop(out: MutableList<CallAction>, now: Long) {
        val k = recording ?: return
        recording = null
        label = null
        if (k != SourceKind.MANUAL) { lastStopAt = now; if (voipActive) voipConsumed = true }
        out += CallAction.Stop(k)
    }

    /** The host reports the recorder failed to open: forget it so the next call can try again. */
    fun recorderFailed() { recording = null; suppressed = true }
}

object VoipApps {
    private val known = mapOf(
        "com.whatsapp" to "whatsapp",
        "com.whatsapp.w4b" to "whatsapp-business",
        "org.telegram.messenger" to "telegram",
        "org.thoughtcrime.securesms" to "signal",
        "com.viber.voip" to "viber",
        "com.facebook.orca" to "messenger",
        "com.google.android.apps.tachyon" to "meet",
        "com.skype.raider" to "skype",
        "us.zoom.videomeetings" to "zoom",
        "com.discord" to "discord",
        "com.microsoft.teams" to "teams",
        "com.instagram.android" to "instagram",
    )
    fun isVoip(pkg: String) = pkg in known
    fun label(pkg: String) = known[pkg] ?: pkg.substringAfterLast('.')
    /** Label back to the app's package (for its icon), null for phone/manual/unknown labels. */
    fun pkgOf(label: String) = known.entries.firstOrNull { it.value == label }?.key
    val packages get() = known.keys
}

/** AudioManager.MODE_* -> cellular state, for builds without READ_PHONE_STATE (lite). Literal ints keep this JVM-testable. */
object ModeMap {
    const val NORMAL = 0; const val RINGTONE = 1; const val IN_CALL = 2; const val IN_COMMUNICATION = 3
    const val CALL_SCREENING = 4; const val CALL_REDIRECT = 5; const val COMMUNICATION_REDIRECT = 6
    fun cellOf(mode: Int): CellState = when (mode) {
        RINGTONE -> CellState.RINGING
        IN_CALL, CALL_SCREENING, CALL_REDIRECT -> CellState.OFFHOOK
        else -> CellState.IDLE
    }
    fun isVoip(mode: Int) = mode == IN_COMMUNICATION || mode == COMMUNICATION_REDIRECT
}
