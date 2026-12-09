package com.fire17.livecalltx.dialertest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.VideoProfile
import android.annotation.TargetApi

/**
 * Process-wide call state, shared by the in-call service and the screens (main thread only).
 * Holds Call objects and audio-route flags; never reads or exposes the call's address.
 */
object CallState {
    val calls = ArrayList<Call>()
    var service: DialerInCallService? = null
    var muted: Boolean = false
    var speakerOn: Boolean = false
    var speakerKnown: Boolean = false
    var endpoints: List<CallEndpoint> = emptyList()        // API 34+ only (erased to List on older devices)
    var lastRouteResult: String = "NA"
    private val listeners = LinkedHashSet<() -> Unit>()

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    fun changed() { listeners.toList().forEach { it() } }

    fun stateOf(call: Call): Int =
        if (Build.VERSION.SDK_INT >= 31) call.details.state else @Suppress("DEPRECATION") call.state

    /** The call the screen acts on: a ringing call first, otherwise the first live one. */
    fun primary(): Call? = calls.firstOrNull { stateOf(it) == Call.STATE_RINGING } ?: calls.firstOrNull()

    fun primaryState(): Int = primary()?.let { stateOf(it) } ?: Call.STATE_DISCONNECTED

    fun answer() { primary()?.answer(VideoProfile.STATE_AUDIO_ONLY) }
    fun reject() { primary()?.reject(false, null) }
    fun hangUp() { primary()?.disconnect() }

    /** Named applyMute: a `setMuted` fun would clash with the setter generated for `var muted`. */
    fun applyMute(on: Boolean) { service?.setMuted(on) }

    /** Speaker on/off through the sanctioned route control. Returns "REQUESTED", "OK" or a reason label. */
    fun setSpeaker(on: Boolean, done: ((String) -> Unit)? = null): String {
        val svc = service ?: return "NO_SERVICE"
        return try {
            if (Build.VERSION.SDK_INT >= 34) Endpoints.request(svc, on, done)
            else {
                @Suppress("DEPRECATION")
                svc.setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE)
                done?.invoke("OK"); "OK"
            }
        } catch (t: Throwable) { val n = t.javaClass.simpleName; done?.invoke(n); n }
    }
}

@TargetApi(34)
private object Endpoints {
    fun request(svc: InCallService, on: Boolean, done: ((String) -> Unit)?): String {
        val wanted = if (on) listOf(CallEndpoint.TYPE_SPEAKER)
        else listOf(CallEndpoint.TYPE_WIRED_HEADSET, CallEndpoint.TYPE_BLUETOOTH, CallEndpoint.TYPE_EARPIECE)
        val target = wanted.firstNotNullOfOrNull { t -> CallState.endpoints.firstOrNull { it.endpointType == t } }
            ?: return (if (on) "NO_SPEAKER_ENDPOINT" else "NO_EARPIECE_ENDPOINT").also { done?.invoke(it) }
        svc.requestCallEndpointChange(target, svc.mainExecutor, object : OutcomeReceiver<Void?, CallEndpointException> {
            override fun onResult(result: Void?) { CallState.lastRouteResult = "OK"; done?.invoke("OK"); CallState.changed() }
            override fun onError(error: CallEndpointException) {
                val n = when (error.code) {
                    CallEndpointException.ERROR_ENDPOINT_DOES_NOT_EXIST -> "ENDPOINT_DOES_NOT_EXIST"
                    CallEndpointException.ERROR_REQUEST_TIME_OUT -> "REQUEST_TIME_OUT"
                    CallEndpointException.ERROR_ANOTHER_REQUEST -> "ANOTHER_REQUEST"
                    else -> "UNSPECIFIED"
                }
                CallState.lastRouteResult = n; done?.invoke(n); CallState.changed()
            }
        })
        return "REQUESTED"
    }
}

/**
 * Full in-call UI replacement (held only while the owner keeps ROLE_DIALER).
 * Ringing stays with the system (no IN_CALL_SERVICE_RINGING), so incoming calls always ring.
 */
class DialerInCallService : InCallService() {

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            if (state == Call.STATE_DISCONNECTED) remove(call)
            notifyFor(); CallState.changed()
        }
    }

    override fun onCreate() { super.onCreate(); CallState.service = this }

    override fun onDestroy() {
        if (CallState.service === this) CallState.service = null
        CallState.calls.clear(); CallState.changed()
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        CallState.service = this
        CallState.calls.add(call); call.registerCallback(callback)
        notifyFor()
        // InCallService is on the system's background-activity-start exemption list.
        startActivity(Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        CallState.changed()
    }

    override fun onCallRemoved(call: Call) { remove(call); notifyFor(); CallState.changed() }

    private fun remove(call: Call) {
        call.unregisterCallback(callback)
        CallState.calls.remove(call)
    }

    @Deprecated("Below API 34 this is the only route/mute signal")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        if (audioState == null) return
        CallState.muted = audioState.isMuted
        if (Build.VERSION.SDK_INT < 34) {
            CallState.speakerOn = audioState.route == CallAudioState.ROUTE_SPEAKER
            CallState.speakerKnown = true
        }
        CallState.changed()
    }

    override fun onMuteStateChanged(isMuted: Boolean) { CallState.muted = isMuted; CallState.changed() }

    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        CallState.speakerOn = callEndpoint.endpointType == CallEndpoint.TYPE_SPEAKER
        CallState.speakerKnown = true
        CallState.changed()
    }

    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        CallState.endpoints = ArrayList(availableEndpoints); CallState.changed()
    }

    /** Ongoing/incoming notification. Text is generic ("שיחה"): never the number or a contact name. */
    private fun notifyFor() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val primary = CallState.primary()
        if (primary == null) { nm.cancel(NOTE_ID); return }
        val ringing = CallState.stateOf(primary) == Call.STATE_RINGING
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "שיחות", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)   // the system rings; this channel stays silent
        })
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, InCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(if (ringing) "שיחה נכנסת" else "שיחה")
            .setContentIntent(open)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
        if (ringing) b.setFullScreenIntent(open, true)
        try { nm.notify(NOTE_ID, b.build()) } catch (_: SecurityException) { /* notifications denied: the activity still opens */ }
    }

    companion object {
        private const val CHANNEL = "calls"
        private const val NOTE_ID = 17
    }
}
