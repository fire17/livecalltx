package com.fire17.livecalltx.call

import android.content.Context
import java.security.MessageDigest

/**
 * v0.3.0 auto-start settings and the "never" list rule. Call detection itself is the existing, tested
 * [CallStateMachine] (debounce, cooldown, VoIP relabel), driven by CallWatchService.
 */
object AutoStart {
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("livecalltx.autostart", Context.MODE_PRIVATE)

    /** On by default: the owner asked for capture to start by itself on every call. Only this boolean is stored. */
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("enabled", on).commit() }

    /**
     * "Never auto-start for this number": a salted SHA-256 of the normalized number, never the number itself.
     * NOT WIRED in v0.3.0: without READ_CALL_LOG (not requested, by rule) Android gives this app no number for
     * the current call, so there is nothing to match. Kept as the reviewed rule for when a number source is approved.
     */
    object NeverList {
        /** Digits only, last 9 kept (so +972-54-..., 054-... and 54... are the same number). */
        fun normalize(number: String): String = number.filter { it.isDigit() }.takeLast(9)

        fun hash(number: String, salt: ByteArray): String {
            val n = normalize(number)
            require(n.length >= 6) { "not a phone number" }
            val md = MessageDigest.getInstance("SHA-256"); md.update(salt); md.update(n.toByteArray(Charsets.US_ASCII))
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun contains(number: String?, salt: ByteArray, hashes: Set<String>): Boolean =
            number != null && normalize(number).length >= 6 && hash(number, salt) in hashes
    }
}
