package com.fire17.livecalltx.call

import android.content.Context

/**
 * v0.3.4: the transcription model the person picked in the top bar. A SETTING (persisted), never a transcript.
 * Both are the SAME pinned APIPlan route; Live only adds engine=live-1.1 (owner AC4DBEB3). The screen shows the engine the
 * server CONFIRMS (EngineStatus), never just this choice.
 */
enum class ModelChoice(val label: String, val available: Boolean) {
    REALTIME("Realtime", true),
    LIVE("Live", true);

    companion object {
        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("livecalltx.model", Context.MODE_PRIVATE)
        fun get(ctx: Context): ModelChoice =
            runCatching { valueOf(prefs(ctx).getString("choice", REALTIME.name)!!) }.getOrDefault(REALTIME).takeIf { it.available } ?: REALTIME
        /** False (nothing saved) for a choice that is not available yet. */
        fun set(ctx: Context, c: ModelChoice): Boolean {
            if (!c.available) return false
            prefs(ctx).edit().putString("choice", c.name).apply(); return true
        }
    }
}
