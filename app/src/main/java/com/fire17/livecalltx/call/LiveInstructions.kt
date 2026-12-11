package com.fire17.livecalltx.call

import android.content.Context
import android.content.SharedPreferences

/**
 * v0.3.11 (owner AC7F4C41): the person's own instructions for Live, given before the call (e.g. "listen and describe
 * what happens"). Stored on the device (his own text, never call content). Sent as `instructions` in the APIPlan
 * x-apiplan-live-session header (protocol §1: at most 24,000 characters) and as the prompt/instructions of
 * thread/realtime/start on the Mac route. NEVER on the Genie Link or in the diag: only [length] and a fixed [preset].
 *
 * Also the "הצג תשובות של Live" switch (default OFF), remembered here.
 */
object LiveInstructions {
    const val MAX = 24_000

    enum class Preset(val label: String, val text: String) {
        TRANSCRIBE("תמלול בלבד", "אתה מתמלל בלבד. הקשב לשיחה ותמלל בעברית את מה שנאמר. לעולם אל תדבר, אל תענה ואל תגיב בשום צורה."),
        DESCRIBE("תאר מה קורה בשיחה", "אתה מקשיב לשיחת טלפון בין שני אנשים. תאר בקצרה ובעברית מה קורה בשיחה, מי אומר מה ומה הנושא. אל תפנה לדוברים ואל תשאל שאלות."),
        SUMMARIZE("סכם בסוף", "אתה מקשיב לשיחת טלפון בשקט. אל תדבר במהלך השיחה. כשהשיחה מסתיימת, סכם אותה בעברית בכמה נקודות קצרות."),
    }
    val DEFAULT = Preset.TRANSCRIBE

    private const val PREFS = "livecalltx.liveinstructions"
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(ctx: Context): String = get(prefs(ctx))
    fun set(ctx: Context, text: String) = set(prefs(ctx), text)
    fun showReplies(ctx: Context): Boolean = prefs(ctx).getBoolean("show_replies", false)
    fun setShowReplies(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("show_replies", on).apply()

    internal fun get(p: SharedPreferences): String = clean(p.getString("text", null)) ?: DEFAULT.text
    internal fun set(p: SharedPreferences, text: String) { p.edit().putString("text", clean(text) ?: DEFAULT.text).apply() }

    /** Trimmed, control characters (except newlines) removed, at most [MAX] chars; null when empty. */
    fun clean(raw: String?): String? {
        val t = raw.orEmpty().filter { it == '\n' || it >= ' ' }.trim().take(MAX)
        return t.ifEmpty { null }
    }

    /** A fixed label for the diag: the preset the text equals, or CUSTOM. Never the text. */
    fun preset(text: String): String = Preset.values().firstOrNull { it.text == text }?.name ?: "CUSTOM"

    /** The call-screen chip: "הוראות: <first 30 chars>…". */
    fun chip(text: String): String = "הוראות: " + text.replace('\n', ' ').let { if (it.length > 30) it.take(30) + "…" else it }
}
