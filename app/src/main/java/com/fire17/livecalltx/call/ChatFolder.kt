package com.fire17.livecalltx.call

import com.fire17.livecalltx.stt.TranscriptEvent

/**
 * v0.3.3 tuning: ONE place for the conversational call screen (and, later, server-side VAD) numbers.
 */
object ChatTuning {
    /** Same side, no new words for this long => the next words start a NEW bubble. */
    const val SILENCE_GAP_MS = 1_500L
    /** A final with fewer words than this is merged into the previous same-side bubble. */
    const val MIN_FINAL_WORDS = 2
    /** A final shorter than this (end_ms - start_ms) is merged into the previous same-side bubble. */
    const val MIN_FINAL_MS = 600L
    /** Memory cap: the oldest bubbles are dropped beyond this. */
    const val MAX_BUBBLES = 200

    // Server-side VAD (APIPlan session). NOT sent yet: placeholders for the research brief, so tuning stays in one block.
    /** server_vad silence_duration_ms, or null = APIPlan default. */
    val SERVER_VAD_SILENCE_MS: Int? = null
    /** server_vad threshold (0..1), or null = APIPlan default. */
    val SERVER_VAD_THRESHOLD: Double? = null
    /** server_vad prefix_padding_ms, or null = APIPlan default. */
    val SERVER_VAD_PREFIX_PADDING_MS: Int? = null
}

/**
 * v0.3.3: folds both sides' transcript events into ONE conversation, "like the demo": one bubble per speaker turn.
 * While a side keeps talking, its deltas/finals keep appending into the same live bubble. A new bubble starts when the
 * OTHER side speaks, or after [ChatTuning.SILENCE_GAP_MS] of silence on the same side. Short finals (fewer than
 * [ChatTuning.MIN_FINAL_WORDS] words, or under [ChatTuning.MIN_FINAL_MS]) merge into the previous same-side bubble;
 * empty or punctuation-only finals are dropped. Memory only (owned by CallScreenState). Pure JVM, unit-tested.
 */
class ChatFolder(private val now: () -> Long = System::currentTimeMillis) {
    class Bubble(val id: String, val side: Int) {
        val items = ArrayList<String>()            // item ids, in order
        val texts = HashMap<String, String>()      // item id -> its (cumulative) text
        val finals = HashSet<String>()
        var lastAt = 0L
        val text: String get() = items.mapNotNull { texts[it]?.trim()?.takeIf(String::isNotEmpty) }.joinToString(" ")
        /** Final once every item in it is final. */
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
        b.texts[key] = text
        b.lastAt = t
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
