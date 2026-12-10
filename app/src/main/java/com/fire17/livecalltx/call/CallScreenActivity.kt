package com.fire17.livecalltx.call

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper

/**
 * The live call screen opened from the call notification: the SAME one screen as the launcher (CallScreenView).
 * Local WebView with network blocked, FLAG_SECURE (no screenshots/recents), memory-only state (CallScreenState).
 * The consent chip and a one-tap Stop are always visible during a call.
 */
class CallScreenActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var screen: CallScreenView.Handle
    private val update: () -> Unit = { main.post { screen.render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.fire17.livecalltx.keyoffer.KeyOfferHost.attach(this)
        // The screen's only Intent: a stop action to its own service. Both stop THIS call only; the next call starts by
        // itself. Two actions so the end reason says which button (STOP_TAP / NOT_THIS_CALL).
        val stopThisCall = { action: String -> startService(Intent(this@CallScreenActivity, CallWatchService::class.java).setAction(action)) }
        screen = CallScreenView.build(this,
            onStop = { stopThisCall(CallWatchService.STOP_CALL) },
            onNotThisCall = { stopThisCall(CallWatchService.NOT_THIS_CALL) },
            onSettings = { finish() },
            onFix = { finish() })
    }

    override fun onStart() { super.onStart(); CallScreenState.listen(update); screen.render() }

    companion object {
        /** The ONE reader of the in-memory transcript: the app's call screen (also hosted by the launcher). */
        fun snapshotForScreen(): String = CallScreenState.snapshot()
    }
    override fun onStop() { CallScreenState.unlisten(update); super.onStop() }
    override fun onDestroy() { screen.web.destroy(); super.onDestroy() }
}
