package com.fire17.livecalltx.stt

/**
 * v0.3.4 (MIND c31b7794): the screen shows the engine ACTUALLY running, never just the one chosen.
 * Live counts as running only when the server's `ready` echoes engine "live-1.1" (or a live model id). A `ready` with no
 * echo, an error, or no `ready` at all => Realtime (with one plain line when Live was asked for). Pure JVM, unit-tested.
 */
object EngineStatus {
    const val LIVE_ENGINE = "live-1.1"
    const val NOT_AVAILABLE = "Live עוד לא זמין בשרת – פועל Realtime"
    enum class Engine(val label: String) { REALTIME("Realtime"), LIVE("Live") }

    // v0.3.5: Live 1.1 over WebRTC. The chip says Live ONLY while both sessions are connected AND session.updated came.
    const val LIVE_CHIP = "Live 1.1 (ניסיוני)"
    const val LIVE_CONNECTING = "מתחבר ל-Live 1.1…"
    const val LIVE_SPOKE = "Live נעצר – התחיל לדבר; עברתי ל-Realtime"
    const val LIVE_CAP = "Live נעצר אחרי 5 דקות; עברתי ל-Realtime"
    const val LIVE_UNAVAILABLE = "Live לא זמין כרגע; פועל Realtime"
    /** The one plain line after Live ended by itself (any guard trip or failure). */
    fun liveEndLine(reason: String): String = when (reason) {
        "GUARD_SPOKE" -> LIVE_SPOKE
        "GUARD_CAP" -> LIVE_CAP
        else -> LIVE_UNAVAILABLE
    }

    /** True only for a server echo that names the Live engine. */
    fun confirmsLive(echo: String?): Boolean {
        val e = echo?.trim()?.lowercase() ?: return false
        return e == LIVE_ENGINE || e.startsWith("live-") || e.startsWith("gpt-live") || e.contains("live-1.1")
    }

    /** (engine actually running, the one plain line or null). */
    fun resolve(wantLive: Boolean, readyEcho: String?): Pair<Engine, String?> = when {
        !wantLive -> Engine.REALTIME to null
        confirmsLive(readyEcho) -> Engine.LIVE to null
        else -> Engine.REALTIME to NOT_AVAILABLE
    }
}
