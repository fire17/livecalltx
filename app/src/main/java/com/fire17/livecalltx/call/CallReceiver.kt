package com.fire17.livecalltx.call

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.CallContext.Direction
import com.fire17.livecalltx.shield.Shield

/**
 * CallREC phone-state adaptation. No auto-start, no background mic FGS launch.
 * v0.4.0 (CallContext): also reads the other side's number (EXTRA_INCOMING_NUMBER, delivered only with READ_CALL_LOG)
 * and, with READ_CONTACTS, the saved contact name. Kept in memory for the call screen only; never logged, never sent.
 */
class CallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = when (intent.getStringExtra(TelephonyManager.EXTRA_STATE)) {
            TelephonyManager.EXTRA_STATE_RINGING -> CellState.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> CellState.OFFHOOK
            else -> CellState.IDLE
        }
        @Suppress("DEPRECATION")
        val number = if (CallerInfo.granted(context, Manifest.permission.READ_CALL_LOG))
            intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER) else null
        CallMonitor.cell(state)
        CallMonitor.observe(context.applicationContext, state, number)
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

    /** v0.4.0: the current cellular call's context (direction from the state sequence, number, contact). */
    private val tracker = CallContextTracker()
    @Volatile var context: CallContext = CallContext.NONE; private set

    @Synchronized fun observe(app: Context, state: CellState, number: String?) {
        val ctx = tracker.on(state, number) { n -> CallerInfo.lookup(app, n) } ?: return
        context = ctx
        Shield.context(ctx)
    }
}

/**
 * Pure: direction = RINGING before OFFHOOK → incoming; OFFHOOK from IDLE → outgoing. The number may arrive on a second
 * broadcast (Android delivers the state twice: once without, once with the number when READ_CALL_LOG is granted).
 * Returns the new context when it changed, else null. [lookup] returns (displayName, contactsReadable).
 */
class CallContextTracker {
    private var direction = Direction.UNKNOWN
    private var number: String? = null
    private var last: CallContext? = null

    fun on(state: CellState, n: String?, lookup: (String) -> Pair<String?, Boolean>): CallContext? {
        when (state) {
            CellState.RINGING -> if (direction == Direction.UNKNOWN) direction = Direction.INCOMING
            CellState.OFFHOOK -> if (direction == Direction.UNKNOWN) direction = Direction.OUTGOING
            CellState.IDLE -> { direction = Direction.UNKNOWN; number = null; last = null; return CallContext.NONE }
        }
        if (!n.isNullOrBlank()) number = n
        val num = number
        val (name, readable) = if (num != null) runCatching { lookup(num) }.getOrDefault(null to false) else (null to false)
        val ctx = CallContext.of(direction, num, name, readable)
        if (ctx == last) return null
        last = ctx
        return ctx
    }
}

object CallerInfo {
    fun granted(c: Context, perm: String) = c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    /** (contact display name or null, whether contacts were readable at all). */
    fun lookup(c: Context, number: String): Pair<String?, Boolean> {
        if (!granted(c, Manifest.permission.READ_CONTACTS)) return null to false
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            c.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { cur ->
                (if (cur.moveToFirst()) cur.getString(0)?.takeIf { it.isNotBlank() } else null) to true
            } ?: (null to true)
        }.getOrDefault(null to false)
    }
}
