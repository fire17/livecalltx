package com.fire17.livecalltx.call

import android.content.Context
import android.content.SharedPreferences

/**
 * The transcription model picked in the top bar ("Realtime | Live"). The screen shows the engine the server CONFIRMS
 * (EngineStatus), never just this choice.
 *
 * v0.3.5 (MIND b4a82c36 / f4fe4b79): Live is OFF by default, every call. The choice is MEMORY ONLY and is NEVER
 * persisted, so a Live pick can never carry into a later call or across an app restart:
 *  - every call starts Realtime, unless Live was tapped in the call screen right before it ([PRE_CALL_WINDOW_MS]);
 *  - tapping Live during a call switches only that call;
 *  - the end of every call resets the choice to Realtime.
 * The old v0.3.4 pref ("livecalltx.model") is deleted on first use (it could hold LIVE) and never read again.
 */
enum class ModelChoice(val label: String, val available: Boolean) {
    REALTIME("Realtime", true),
    LIVE("Live", true);

    companion object {
        /** A Live tap this close before a call starts counts for that call; an older one does not. */
        const val PRE_CALL_WINDOW_MS = 60_000L
        private const val OLD_PREFS = "livecalltx.model"

        @Volatile private var current = REALTIME
        @Volatile private var pickedAt = Long.MIN_VALUE / 2
        @Volatile private var migrated = false
        internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

        /** The choice in effect now (memory only). */
        fun current(): ModelChoice = current

        fun get(ctx: Context): ModelChoice { migrate(ctx); return current }

        /** The person's tap. False for a choice that is not available. Nothing is written to disk. */
        fun set(ctx: Context, c: ModelChoice): Boolean { migrate(ctx); return pick(c) }

        internal fun pick(c: ModelChoice): Boolean {
            if (!c.available) return false
            current = c; pickedAt = clock(); return true
        }

        /** A call starts: Realtime, unless Live was tapped within [PRE_CALL_WINDOW_MS] before it. */
        fun callStarted(): ModelChoice {
            if (current == LIVE && clock() - pickedAt > PRE_CALL_WINDOW_MS) current = REALTIME
            return current
        }

        /** Every end of a call (hang-up, Stop, "לא בשיחה הזו", crash, service stop): back to Realtime. */
        fun callEnded() { current = REALTIME }

        /** v0.3.5: Live ended by itself (guard trip / failure): this call runs Realtime, and the toggle shows it. */
        fun fellBack() { current = REALTIME }

        /** First run after v0.3.4: delete the persisted choice (it may say LIVE). */
        fun migrate(ctx: Context) {
            if (migrated) return
            runCatching { migrate(ctx.applicationContext.getSharedPreferences(OLD_PREFS, Context.MODE_PRIVATE)) }
        }

        internal fun migrate(p: SharedPreferences) {
            migrated = true
            if (p.all.isNotEmpty()) p.edit().clear().apply()
        }

        internal fun resetForTests() { current = REALTIME; pickedAt = Long.MIN_VALUE / 2; migrated = false; clock = { System.nanoTime() / 1_000_000 } }
    }
}
