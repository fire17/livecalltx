package com.fire17.livecalltx.call

import android.content.Context
import android.content.SharedPreferences

/**
 * The transcription model picked in the top bar ("Realtime | Live").
 *
 * v0.3.6 (owner's order, voices ACD24339 + AC812DF3; the MIND lifted its v0.3.5 conditions in e6bf66db): the pick is
 * REMEMBERED across calls and app restarts (REALTIME or LIVE). If it is LIVE, every call starts in Live 1.1. The first
 * time Live is picked, a one-line disclosure is shown once ([needsDisclosure] / [disclosed]). A Live failure never
 * switches the pick back: the person decides with the toggle.
 */
enum class ModelChoice(val label: String, val available: Boolean) {
    REALTIME("Realtime", true),
    LIVE("Live", true);

    companion object {
        private const val PREFS = "livecalltx.model"
        private const val KEY = "choice"
        private const val DISCLOSED = "live_disclosed"
        /** Shown once, on the first pick of Live (owner AC812DF3). */
        const val DISCLOSURE = "ב-Live הקול של השיחה עובר ישר ל-OpenAI ועלול להישמר שם."

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun get(ctx: Context): ModelChoice = get(prefs(ctx))
        /** False (nothing saved) for a choice that is not available. */
        fun set(ctx: Context, c: ModelChoice): Boolean = set(prefs(ctx), c)
        fun needsDisclosure(ctx: Context): Boolean = needsDisclosure(prefs(ctx))
        fun disclosed(ctx: Context) = disclosed(prefs(ctx))

        internal fun get(p: SharedPreferences): ModelChoice =
            runCatching { valueOf(p.getString(KEY, REALTIME.name) ?: REALTIME.name) }.getOrDefault(REALTIME).takeIf { it.available } ?: REALTIME
        internal fun set(p: SharedPreferences, c: ModelChoice): Boolean {
            if (!c.available) return false
            p.edit().putString(KEY, c.name).apply(); return true
        }
        internal fun needsDisclosure(p: SharedPreferences): Boolean = !p.getBoolean(DISCLOSED, false)
        internal fun disclosed(p: SharedPreferences) { p.edit().putBoolean(DISCLOSED, true).apply() }
    }
}
