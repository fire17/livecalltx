package com.fire17.livecalltx.call

import android.content.Context
import android.content.SharedPreferences

/**
 * v0.3.7 (owner ACC4D8B5): two Live 1.1 routes. "Mac (Codex)" is the DEFAULT until APIPlan confirms its own Live
 * route works; "APIPlan (ישיר)" is kept and chosen in Settings -> מתקדם. The call screen shows which one is in use.
 */
enum class LiveRoute(val label: String) {
    MAC("Mac (Codex)"),
    APIPLAN("APIPlan (ישיר)");

    companion object {
        private const val PREFS = "livecalltx.liveroute"
        private const val KEY = "route"
        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun get(ctx: Context): LiveRoute = get(prefs(ctx))
        fun set(ctx: Context, r: LiveRoute) = set(prefs(ctx), r)
        internal fun get(p: SharedPreferences): LiveRoute =
            runCatching { valueOf(p.getString(KEY, MAC.name) ?: MAC.name) }.getOrDefault(MAC)
        internal fun set(p: SharedPreferences, r: LiveRoute) { p.edit().putString(KEY, r.name).apply() }
    }
}
