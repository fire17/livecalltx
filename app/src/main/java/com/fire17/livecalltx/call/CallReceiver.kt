package com.fire17.livecalltx.call

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

/** CallREC phone-state adaptation. No phone numbers, no auto-start, no background mic FGS launch. */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> CellState.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> CellState.OFFHOOK
            else -> CellState.IDLE
        }
        CallMonitor.cell(state)
    }
}

object CallMonitor {
    private val machine = CallStateMachine().apply { autoRecord = false }
    @Volatile var onEnd: (() -> Unit)? = null
    private var wasOffhook = false
    @Synchronized fun cell(state: CellState) {
        machine.onEvent(CallEvent.Cellular(state), android.os.SystemClock.elapsedRealtime())
        if (state == CellState.OFFHOOK) wasOffhook = true
        if (state == CellState.IDLE && wasOffhook) { wasOffhook = false; onEnd?.invoke() }
    }
    // No accessibility package/window content is needed for transcription.
}
