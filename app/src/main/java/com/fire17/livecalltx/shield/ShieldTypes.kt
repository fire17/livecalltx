package com.fire17.livecalltx.shield

/**
 * v0.4.0 Shield contracts (shared by L0 rules, the L1 judge, fusion, the call screen and the demo).
 * Pure JVM, no Android imports, so everything here is unit-tested.
 *
 * Privacy: the transcript text in [ShieldTurn] lives in memory only (same rule as CallScreenState). Anything that may
 * leave the screen (diag / Genie Link) is limited to [Assessment.score], [Level.id] and category ids, never signal text.
 */

/** Who spoke. ME = the phone's owner (uplink), FAR = the other side (downlink). */
enum class Speaker { ME, FAR }

/** One finished utterance. [id] is unique per call (the transcript item id). */
data class ShieldTurn(val id: String, val speaker: Speaker, val text: String, val atMs: Long)

/**
 * Shown risk level. Four bands everywhere (same as judge.json / JudgeProtocol.DEFAULT_BANDS):
 * בטוח 0–24 · חשוד 25–49 · סכנה 50–74 · עצור 75–100.
 */
enum class Level(val id: String, val he: String, val from: Int) {
    SAFE("safe", "בטוח", 0), SUSPICIOUS("suspicious", "חשוד", 25), DANGER("danger", "סכנה", 50), STOP("stop", "עצור", 75);

    companion object {
        fun of(id: String): Level = entries.firstOrNull { it.id == id } ?: SAFE
        fun forScore(score: Int): Level = entries.last { score >= it.from }
    }
}

/** One rule that fired. [label] is a short Hebrew phrase written by us (rules.json), never transcript text. */
data class Signal(val id: String, val category: String, val weight: Int, val label: String, val critical: Boolean = false)

/** The current verdict for the call (from L0 alone or fused with L1). */
data class Assessment(
    val score: Int,                 // 0..100
    val level: Level,
    val category: String,           // category id, e.g. "bank_impersonation"; "" when none
    val categoryHe: String,         // Hebrew title for the category, "" when none
    val signals: List<Signal>,      // strongest first
    val critical: Boolean,          // e.g. I am reading a one-time code aloud
    val advice: String,             // one short Hebrew instruction for the user, "" when safe
    val kinds: Set<String> = emptySet(), // b5: rule kinds behind the score (rules.json "kind"), for the F1 floor
) {
    companion object {
        val SAFE = Assessment(0, Level.SAFE, "", "", emptyList(), false, "")
    }
}
