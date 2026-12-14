package com.fire17.livecalltx.shield

/**
 * β Shield: what the screen shows under the score — the rolling summary of the whole call, "what is happening
 * now", and what was requested vs. what was actually handed over. Fed by both judge outputs (report + summarize);
 * the newest non-empty value wins, asked/given accumulate (deduplicated, capped) so nothing requested is forgotten
 * when the window slides. In-memory only, cleared per call.
 */
class RollingSummary(private val clock: () -> Long = System::currentTimeMillis) {

    data class View(val summary: String, val now: String, val asked: List<String>, val given: List<String>, val updatedAt: Long)

    private var summary = ""
    private var now = ""
    private val asked = LinkedHashSet<String>()
    private val given = LinkedHashSet<String>()
    private var updatedAt = 0L

    @Synchronized fun onSummary(s: JudgeProtocol.Summary) {
        summary = s.summary.trim()
        if (s.now.isNotBlank()) now = s.now.trim()
        add(asked, s.asked); add(given, s.given)
        updatedAt = clock()
    }

    @Synchronized fun onVerdict(v: JudgeProtocol.Verdict, replaceNow: Boolean = false) {
        if (replaceNow || v.now.isNotBlank()) now = v.now.trim()
        add(asked, v.asked); add(given, v.given)
        updatedAt = clock()
    }

    @Synchronized fun view(): View = View(summary, now, asked.toList(), given.toList(), updatedAt)

    @Synchronized fun clear() { summary = ""; now = ""; asked.clear(); given.clear(); updatedAt = 0L }

    private fun add(set: LinkedHashSet<String>, items: List<String>) {
        for (i in items) {
            val k = i.trim()
            if (k.isEmpty() || set.any { it.equals(k, ignoreCase = true) }) continue
            set.add(k)
            while (set.size > MAX_ITEMS) set.remove(set.first())
        }
    }

    companion object { const val MAX_ITEMS = 12 }
}
