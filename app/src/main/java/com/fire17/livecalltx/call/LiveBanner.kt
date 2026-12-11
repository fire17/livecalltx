package com.fire17.livecalltx.call

/**
 * v0.3.6: the Live 1.1 status the person SEES, per call side, in plain Hebrew (owner ACD24339: "if there are issues I
 * need to see them"). Built only from fixed labels and numbers (step, HTTP status, end reason, warnings), never from
 * server text. Pure JVM, unit-tested. Shown by the call screen as a persistent banner until dismissed or the call ends.
 */
object LiveBanner {
    const val ME = "אני"
    const val FAR = "הצד השני"
    const val CONNECTING = "Live מתחבר…"
    const val CONNECTED = "Live מחובר"
    const val CAPPED = "Live נותק אחרי 5 דקות"
    const val SPOKE = "Live מדבר"
    const val NO_TEXT_ONLY = "Live לא אישר מצב טקסט בלבד"
    const val ONE_SIDE = "Live פתוח רק לצד אחד"
    const val NO_TRANSCRIPT = "Live מחובר אבל לא מגיע תמלול מהשרת"
    /** v0.3.14: the side's session dropped and is reconnecting (same engine, backoff); cleared when it is back. */
    const val RECONNECTING = "מתחבר מחדש…"
    const val NONE_OPEN = "Live לא פועל בשיחה הזו. אפשר לבחור Realtime במתג למעלה."
    const val BY_YOU = "Live נותק לבקשתך. אפשר לבחור Realtime או Live במתג למעלה."

    /** One side's Live status (memory only). */
    class Side {
        @Volatile var step: String? = null
        @Volatile var http: Int? = null
        @Volatile var end: String? = null
        @Volatile var ok = false
        @Volatile var updated = false
        @Volatile var reconnecting = false
        val warns = LinkedHashSet<String>()
        val alive: Boolean get() = end == null
        fun reset() { step = null; http = null; end = null; ok = false; updated = false; reconnecting = false; synchronized(warns) { warns.clear() } }
    }

    class View(val lines: List<String>, val canDisconnect: Boolean, val problem: Boolean)

    /** [meRoute]/[farRoute]: the side's route short label ("APIPlan" / "Mac"), shown per side when given (v0.3.9). */
    fun view(me: Side, far: Side, byUser: Boolean, meRoute: String = "", farRoute: String = ""): View {
        if (byUser) return View(listOf(BY_YOU), canDisconnect = false, problem = false)
        val lines = ArrayList<String>()
        for ((name, s) in listOf((if (meRoute.isBlank()) ME else "$ME · $meRoute") to me, (if (farRoute.isBlank()) FAR else "$FAR · $farRoute") to far)) {
            lines += "$name: ${line(s)}"
            if (s.alive) synchronized(s.warns) { s.warns.toList() }.forEach { w -> lines += "$name: ${warn(w)}" }
        }
        val working = listOf(me, far).count { it.alive && it.ok }
        val failed = listOf(me, far).count { !it.alive }
        if (working == 1 && failed == 1) lines += ONE_SIDE
        if (failed == 2) lines += NONE_OPEN
        val warned = listOf(me, far).any { it.alive && synchronized(it.warns) { it.warns.isNotEmpty() } }
        return View(lines, canDisconnect = me.alive || far.alive, problem = failed > 0 || warned)
    }

    fun line(s: Side): String {
        val e = s.end
        return when {
            e == "GUARD_CAP" -> CAPPED
            e == null && s.reconnecting -> RECONNECTING
            e != null -> (if (s.ok) "Live נותק – " else "Live לא עלה – ") + reason(e, s.step)
            s.ok -> CONNECTED
            else -> CONNECTING
        }
    }

    fun warn(w: String): String = when (w) {
        "SPOKE" -> SPOKE
        "NO_UPDATE" -> NO_TEXT_ONLY
        "NO_TRANSCRIPT" -> NO_TRANSCRIPT
        else -> "אזהרה ($w)"
    }

    /** The end reason in plain Hebrew; [step] says where (POST = opening the call, SIDEBAND = the control channel). */
    private val KNOWN = setOf("MAC_OFFLINE", "MAC_TIMEOUT", "NOT_LOGGED_IN", "NO_ANSWER", "REALTIME_ERROR", "REALTIME_CLOSED",
        "REMOTE_CLOSED", "START_FAILED", "IO_ERROR", "ICE_FAILED", "RTC_FAILED", "GUARD_CAP", "NO_APIPLAN_KEY")

    fun reason(end: String, step: String?): String {
        val http = Regex("^HTTP_(\\d{3})$").find(end)?.groupValues?.get(1)
        return when {
            http != null -> "שגיאת שרת $http " + if (step == "SIDEBAND") "בחיבור ערוץ הבקרה" else "בפתיחת השיחה"
            step == "MAC" && Regex("^[A-Z_]{1,32}$").matches(end) && end !in KNOWN -> "המק החזיר שגיאה ($end)"
            end == "SIDEBAND_TIMEOUT" -> "ערוץ הבקרה לא נפתח"
            end == "SIDEBAND_CLOSED" -> "השרת סגר את ערוץ הבקרה"
            end == "ICE_FAILED" -> "חיבור השמע (WebRTC) נכשל"
            end == "RTC_FAILED" -> "WebRTC לא עלה במכשיר"
            end == "CONNECT_FAILED" -> "אין חיבור לשרת"
            end == "BAD_ANSWER" -> "תשובה לא תקינה מהשרת"
            end == "ROUTE_REFUSED" -> "כתובת השרת לא מאושרת"
            end == "IO_ERROR" -> "שגיאת תקשורת"
            end == "NO_APIPLAN_KEY" -> "אין מפתח APIPlan במכשיר"
            end.startsWith("END_") -> "השרת סיים את השיחה (${end.removePrefix("END_")})"
            end == "MAC_OFFLINE" -> "המק לא זמין (live-host לא מחובר)"
            end == "MAC_TIMEOUT" -> "המק לא ענה בזמן"
            end == "NOT_LOGGED_IN" -> "Codex במק לא מחובר לחשבון"
            end == "NO_ANSWER" -> "Codex לא החזיר תשובה"
            end == "REALTIME_ERROR" || end == "REALTIME_CLOSED" || end == "REMOTE_CLOSED" -> "Codex סגר את השיחה"
            end == "START_FAILED" -> "Codex לא הצליח לפתוח את Live"
            else -> "שגיאה ($end)"
        }
    }
}
