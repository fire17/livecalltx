package com.fire17.livecalltx.call

import android.content.Context
import android.content.SharedPreferences

/**
 * The Live 1.1 route of ONE call side.
 * v0.3.7 (owner ACC4D8B5): "Mac (Codex)" and "APIPlan (ישיר)".
 * v0.3.9 (owner AC56E29E: "two of these in parallel"): each side has its OWN route, so two different accounts serve the
 * two sides at once. Default: "אני" -> APIPlan, "הצד השני" -> Mac (Codex) (preset "מעורב"). Settings -> מתקדם has a
 * picker per side and the presets "שניהם APIPlan" / "שניהם Mac" / "מעורב".
 */
enum class LiveRoute(val label: String, val short: String) {
    MAC("Mac (Codex)", "Mac"),
    APIPLAN("APIPlan (ישיר)", "APIPlan");

    enum class Preset(val label: String, val me: LiveRoute, val far: LiveRoute) {
        MIXED("מעורב (אני: APIPlan, הצד השני: Mac)", APIPLAN, MAC),
        BOTH_APIPLAN("שניהם APIPlan", APIPLAN, APIPLAN),
        BOTH_MAC("שניהם Mac", MAC, MAC),
    }

    companion object {
        private const val PREFS = "livecalltx.liveroute"
        private const val ME = "route_me"
        private const val FAR = "route_far"
        val DEFAULT_ME = APIPLAN
        // v0.4.0-b2 (owner ACBF9DFE, מגן שיחות): both sides on APIPlan by default; the Mac route stays a choice in Settings.
        val DEFAULT_FAR = APIPLAN

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        /** [side]: PcmFrames.SIDE_ME (0) or SIDE_FAR (1). */
        fun get(ctx: Context, side: Int): LiveRoute = get(prefs(ctx), side)
        fun set(ctx: Context, side: Int, r: LiveRoute) = set(prefs(ctx), side, r)
        fun apply(ctx: Context, p: Preset) = apply(prefs(ctx), p)
        fun preset(ctx: Context): Preset? = preset(prefs(ctx))
        /** "אני: APIPlan · הצד השני: Mac" for the call screen chip. */
        fun summary(ctx: Context): String = summary(prefs(ctx))

        internal fun get(p: SharedPreferences, side: Int): LiveRoute {
            val (key, def) = if (side == 0) ME to DEFAULT_ME else FAR to DEFAULT_FAR
            return runCatching { valueOf(p.getString(key, def.name) ?: def.name) }.getOrDefault(def)
        }
        internal fun set(p: SharedPreferences, side: Int, r: LiveRoute) { p.edit().putString(if (side == 0) ME else FAR, r.name).apply() }
        internal fun apply(p: SharedPreferences, preset: Preset) { set(p, 0, preset.me); set(p, 1, preset.far) }
        internal fun preset(p: SharedPreferences): Preset? = Preset.values().firstOrNull { it.me == get(p, 0) && it.far == get(p, 1) }
        internal fun summary(p: SharedPreferences): String = "אני: ${get(p, 0).short} · הצד השני: ${get(p, 1).short}"
    }
}
