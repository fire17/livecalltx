package com.fire17.livecalltx.call

import android.content.Context

/**
 * v0.4.0-b2 (owner, via lead 2026-12-11): Settings → "בדיקה עצמית". While ON, what *I* say is JUDGED as if the other
 * side said it, so the owner can test the shield by saying scam lines himself. Judging only: the transcript still
 * labels him "אני". OFF by default, remembered across calls (several tests in a row), and the call screen shows the
 * [CHIP] whenever it is on so it is never forgotten. Never applies to the demo (its script has both sides).
 */
object SelfTestSetting {
    private const val PREFS = "livecalltx.shield"
    private const val KEY = "self_test"
    const val LABEL = "בדיקה עצמית: מה שאני אומר נשפט כאילו הצד השני אמר"
    const val CHIP = "מצב בדיקה עצמית"
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun get(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY, false)
    fun set(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean(KEY, on).apply(); CallScreenState.selfTest = on }
}
