package com.fire17.livecalltx.call

import android.content.Context

/**
 * v0.3.0 auto-start: the global on/off switch. Per call, "לא בשיחה הזו" on the call screen stops THIS call only
 * (CallWatchService.STOP_CALL); the next call starts again by itself. Call detection itself is the existing, tested
 * [CallStateMachine] (debounce, cooldown, VoIP relabel), driven by CallWatchService.
 */
object AutoStart {
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("livecalltx.autostart", Context.MODE_PRIVATE)

    /** On by default: the owner asked for capture to start by itself on every call. Only this boolean is stored. */
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("enabled", on).commit() }
}
