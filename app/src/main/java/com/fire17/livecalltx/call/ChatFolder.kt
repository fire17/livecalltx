package com.fire17.livecalltx.call

import com.fire17.livecalltx.stt.TranscriptEvent

/**
 * ONE place for the conversational call screen (and, later, server-side VAD) numbers.
 * v0.3.4: NewLive's bubble rules, reimplemented here (NewLive's app has no licence file, so nothing is copied).
 */
object ChatTuning {
    /** Same side, no new words for this long => the next words start a NEW bubble (NewLive SAME_SPEAKER_JOIN_MS). */
    const val SILENCE_GAP_MS = 3_000L
    /** A final with fewer words than this is merged into the previous same-side bubble. */
    const val MIN_FINAL_WORDS = 2
    /** A final shorter than this (end_ms - start_ms) is merged into the previous same-side bubble. */
    const val MIN_FINAL_MS = 600L
    /** Memory caps (NewLive MAX_ROWS / MAX_TEXT). */
    const val MAX_BUBBLES = 200
    const val MAX_TEXT = 4_000

    // Server-side VAD (APIPlan session). NOT sent yet: placeholders for the research brief, so tuning stays in one block.
    /** server_vad silence_duration_ms, or null = APIPlan default. */
    val SERVER_VAD_SILENCE_MS: Int? = null
    /** server_vad threshold (0..1), or null = APIPlan default. */
    val SERVER_VAD_THRESHOLD: Double? = null
    /** server_vad prefix_padding_ms, or null = APIPlan default. */
    val SERVER_VAD_PREFIX_PADDING_MS: Int? = null
}

/**
 * Folds both sides' transcript events into ONE conversation, "like the demo": one bubble per speaker turn.
 *  - Each event is bound to its OWN segment by (side, itemId). A late interim/final updates that segment wherever its
 *    bubble sits (never "the newest bubble"), and its text REPLACES the segment's text (the parser already folds deltas).
 *  - A new segment joins the newest bubble only if that bubble is the same side and the side spoke within
 *    [ChatTuning.SILENCE_GAP_MS]; otherwise it opens a new bubble (a speaker change always does).
 *  - Short finals (fewer than [ChatTuning.MIN_FINAL_WORDS] words, or under [ChatTuning.MIN_FINAL_MS]) that would stand
 *    alone merge into the previous same-side bubble; empty / punctuation-only finals are dropped.
 *  - Caps: [ChatTuning.MAX_TEXT] characters per bubble, [ChatTuning.MAX_BUBBLES] bubbles.
 * Memory only (owned by CallScreenState). Pure JVM, unit-tested.
 */
class ChatFolder(private val now: () -> Long = System::currentTimeMillis) {
    class Bubble(val id: String, val side: Int) {
        val items = ArrayList<String>()            // segment keys, in order
        val texts = HashMap<String, String>()      // segment key -> its current text (replaced, not appended)
        val finals = HashSet<String>()
        var lastAt = 0L
        val text: String get() = items.mapNotNull { texts[it]?.trim()?.takeIf(String::isNotEmpty) }.joinToString(" ")
            .let { if (it.length > ChatTuning.MAX_TEXT) it.takeLast(ChatTuning.MAX_TEXT) else it }
        /** Final once every segment in it is final. */
        val final: Boolean get() = items.isNotEmpty() && items.all { it in finals }
    }

    private val bubbles = ArrayList<Bubble>()
    private val byItem = HashMap<String, Bubble>()   // "side:itemId" -> bubble
    private var seq = 0

    val all: List<Bubble> get() = bubbles

    fun clear() { bubbles.clear(); byItem.clear(); seq = 0 }

    fun event(side: Int, e: TranscriptEvent.Turn) {
        val key = "$side:${e.itemId}"
        val t = now()
        val text = e.text
        var b = byItem[key]
        if (b == null) {
            if (!hasWords(text)) return // nothing to show yet
            val last = bubbles.lastOrNull()
            b = if (last != null && last.side == side && t - last.lastAt < ChatTuning.SILENCE_GAP_MS) last
                else Bubble("b${++seq}", side).also { bubbles += it }
            b.items += key; byItem[key] = b
        }
        b.texts[key] = text.takeLast(ChatTuning.MAX_TEXT)   // replace this segment's text, wherever its bubble is
        b.lastAt = maxOf(b.lastAt, t)
        if (e.final) {
            b.finals += key
            if (!hasWords(text)) { removeItem(b, key); return }
            if (b.items.size == 1 && isShort(text, e)) mergeIntoPrevious(b, key)
        }
        trim()
    }

    private fun mergeIntoPrevious(b: Bubble, key: String) {
        val idx = bubbles.indexOf(b)
        val prev = (idx - 1 downTo 0).map { bubbles[it] }.firstOrNull { it.side == b.side } ?: return
        prev.items += key; prev.texts[key] = b.texts.getValue(key); prev.finals += key
        prev.lastAt = maxOf(prev.lastAt, b.lastAt)
        byItem[key] = prev
        bubbles.removeAt(idx)
    }

    private fun removeItem(b: Bubble, key: String) {
        b.items.remove(key); b.texts.remove(key); b.finals.remove(key); byItem.remove(key)
        if (b.items.isEmpty()) bubbles.remove(b)
    }

    private fun trim() {
        while (bubbles.size > ChatTuning.MAX_BUBBLES) {
            val gone = bubbles.removeAt(0)
            gone.items.forEach { byItem.remove(it) }
        }
    }

    companion object {
        /** At least one letter or digit (punctuation-only text has no words). */
        fun hasWords(s: String) = s.any { it.isLetterOrDigit() }
        fun words(s: String) = s.split(Regex("\\s+")).count { hasWords(it) }
        fun isShort(text: String, e: TranscriptEvent.Turn): Boolean {
            if (words(text) < ChatTuning.MIN_FINAL_WORDS) return true
            val end = e.endMs ?: return false
            return end > e.startMs && end - e.startMs < ChatTuning.MIN_FINAL_MS
        }
    }
}
