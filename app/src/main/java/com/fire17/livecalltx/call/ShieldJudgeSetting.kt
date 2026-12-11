package com.fire17.livecalltx.call

import android.content.Context

/**
 * v0.4.0: Settings → "בדיקה חכמה" (the L1 model judge on top of the on-device rules). OFF by default: this build ships
 * with only L0 active. When on, the call's text turns (never audio, never the number) also go to the Realtime 2.1 judge
 * over the same pinned APIPlan proxy as the realtime21 engine.
 */
object ShieldJudgeSetting {
    private const val PREFS = "livecalltx.shield"
    const val CONFIG_ASSET = "shield/judge.json"
    const val LABEL = "בדיקה חכמה (ניסיוני)"
    const val EXPLAIN = "בנוסף לבדיקה במכשיר, הטקסט של השיחה נשלח לבדיקה של מודל. לא נשלח שמע ולא מספר הטלפון."
    /** Shown on the call screen when the toggle is ON but there is no APIPlan key / host (never fail silently). */
    const val NO_KEY = "אין מפתח לבדיקה חכמה"
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun get(ctx: Context): Boolean = prefs(ctx).getBoolean("judge", false)
    fun set(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("judge", on).apply()
}
