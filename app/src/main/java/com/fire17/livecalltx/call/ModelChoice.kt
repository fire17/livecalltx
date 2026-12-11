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
    /** v0.3.12: APIPlan's /v1/audio/transcriptions/live?model=gpt-4o-transcribe (was "REALTIME" up to v0.3.11). */
    TRANSCRIBE_4O("4o Transcribe", true),
    /** v0.3.12 (owner AC6964BF / AC3CBB3F): gpt-realtime-2.1 through APIPlan's generic /v1/realtime proxy. */
    REALTIME21("Realtime 2.1", true),
    /** v0.3.13 (owner AC86FF06): streaming, self-correcting gpt-4o-transcribe (ticks + sliding windows, Stream4oCall). */
    TRANSCRIBE_4O_STREAM("4o Transcribe זורם", true),
    LIVE("Live 1.1", true);

    companion object {
        private const val PREFS = "livecalltx.model"
        private const val KEY = "choice"
        private const val DISCLOSED = "live_disclosed"
        private const val LEGACY_REALTIME = "REALTIME"
        /** Shown once, on the first pick of Live (owner AC812DF3). */
        const val DISCLOSURE = "ב-Live הקול של השיחה עובר ישר ל-OpenAI ועלול להישמר שם."

        private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun get(ctx: Context): ModelChoice = get(prefs(ctx))
        /** False (nothing saved) for a choice that is not available. */
        fun set(ctx: Context, c: ModelChoice): Boolean = set(prefs(ctx), c)
        fun needsDisclosure(ctx: Context): Boolean = needsDisclosure(prefs(ctx))
        fun disclosed(ctx: Context) = disclosed(prefs(ctx))

        internal fun get(p: SharedPreferences): ModelChoice {
            val stored = p.getString(KEY, TRANSCRIBE_4O.name) ?: TRANSCRIBE_4O.name
            // v0.3.12 migration: the old "REALTIME" pick IS the 4o Transcribe path; it stays remembered.
            if (stored == LEGACY_REALTIME) { p.edit().putString(KEY, TRANSCRIBE_4O.name).apply(); return TRANSCRIBE_4O }
            return runCatching { valueOf(stored) }.getOrDefault(TRANSCRIBE_4O).takeIf { it.available } ?: TRANSCRIBE_4O
        }
        internal fun set(p: SharedPreferences, c: ModelChoice): Boolean {
            if (!c.available) return false
            p.edit().putString(KEY, c.name).apply(); return true
        }
        internal fun needsDisclosure(p: SharedPreferences): Boolean = !p.getBoolean(DISCLOSED, false)
        internal fun disclosed(p: SharedPreferences) { p.edit().putBoolean(DISCLOSED, true).apply() }
    }
}
