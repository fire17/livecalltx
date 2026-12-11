package com.fire17.livecalltx.shield

import org.json.JSONArray
import org.json.JSONObject

/**
 * v0.4.0 Shield L0 rule set, parsed once from assets/shield/rules.json (org.json only, no Android imports).
 * Everything is precompiled here so [ShieldEngine.onTurn] only runs prebuilt regexes. The json's `_doc` block
 * describes the pattern language and the scoring; keys starting with '_' are comments.
 */
class Rules private constructor(
    val version: Int,
    /** Band starts, e.g. {safe=0, suspicious=25, danger=50, stop=75} (same as judge.json and [Level.from]). */
    val bands: Map<String, Int>,
    val repeatDecay: Double,
    val stack: List<Double>,
    val criticalFloor: Int,
    val comboCap: Int,
    val criticalAdvice: String,
    val context: ContextWeights,
    val fallbackCategory: String,
    val categories: Map<String, Category>,
    val rules: List<Rule>,
    val combos: List<Combo>,
) {
    val suspiciousAt: Int get() = bands.getValue("suspicious")
    val dangerAt: Int get() = bands.getValue("danger")
    val stopAt: Int get() = bands.getValue("stop")

    enum class Who { FAR, ME, ANY;
        fun matches(s: Speaker) = this == ANY || (this == FAR && s == Speaker.FAR) || (this == ME && s == Speaker.ME)
    }

    data class Category(val id: String, val he: String, val advice: String)
    data class ContextWeights(val known: Double, val stranger: Double, val foreign: Double, val hidden: Double, val outgoing: Double)
    data class After(val kinds: Set<String>, val withinTurns: Int)
    data class Combo(val id: String, val all: Set<String>, val bonus: Int, val label: String)

    class Rule(
        val id: String,
        val category: String,
        val speaker: Who,
        val kind: String,
        val weight: Int,
        val label: String,
        val critical: Boolean,
        val advice: String?,
        val booster: Boolean,
        val after: After?,
        internal val pattern: Matcher,
        internal val guard: Matcher?,
    ) {
        /** True when this normalised sentence fires the rule (pattern hit and no guard hit). */
        fun firesOn(sentence: String): Boolean = pattern.matches(sentence) && guard?.matches(sentence) != true
    }

    /**
     * Phrase alternatives, each a precompiled regex gated by a literal anchor (its longest word): the regex only
     * runs when the sentence contains the anchor, so a typical turn runs very few regexes.
     */
    class Matcher internal constructor(private val anchors: Array<String?>, private val regexes: Array<Regex>) {
        fun matches(s: String): Boolean {
            for (i in regexes.indices) {
                val a = anchors[i]
                if ((a == null || s.contains(a)) && regexes[i].containsMatchIn(s)) return true
            }
            return false
        }
    }

    /** (Hebrew title, Hebrew advice) for a category id, or null when unknown. */
    fun categoryInfo(id: String): Pair<String, String>? = categories[id]?.let { it.he to it.advice }

    /** Level for a 0..100 score using this file's bands. */
    fun levelFor(score: Int): Level = when {
        score >= stopAt -> Level.STOP
        score >= dangerAt -> Level.DANGER
        score >= suspiciousAt -> Level.SUSPICIOUS
        else -> Level.SAFE
    }

    companion object {
        fun parse(json: String): Rules {
            val o = JSONObject(json)
            val b = o.getJSONObject("bands")
            val bands = linkedMapOf("safe" to b.optInt("safe", 0), "suspicious" to b.getInt("suspicious"),
                "danger" to b.getInt("danger"), "stop" to b.getInt("stop"))
            require(bands.getValue("suspicious") < bands.getValue("danger") && bands.getValue("danger") < bands.getValue("stop")) { "bands out of order" }

            val sc = o.getJSONObject("scoring")
            val stack = sc.getJSONArray("stack").let { a -> List(a.length()) { a.getDouble(it) } }
            require(stack.isNotEmpty()) { "scoring.stack is empty" }
            val c = o.getJSONObject("context")
            val ctx = ContextWeights(c.getDouble("known"), c.getDouble("stranger"), c.getDouble("foreign"), c.getDouble("hidden"), c.optDouble("outgoing", 1.0))

            val cats = linkedMapOf<String, Category>()
            o.getJSONObject("categories").let { co ->
                co.keys().forEach { k -> if (!k.startsWith("_")) co.getJSONObject(k).let { cats[k] = Category(k, it.getString("he"), it.getString("advice")) } }
            }
            val fallback = o.optString("fallbackCategory", "")

            val guards = HashMap<String, List<String>>()
            o.optJSONObject("guards")?.let { g -> g.keys().forEach { k -> if (!k.startsWith("_")) guards[k] = strings(g.getJSONArray(k)) } }

            val rules = ArrayList<Rule>()
            val ra = o.getJSONArray("rules")
            for (i in 0 until ra.length()) {
                val r = ra.getJSONObject(i)
                val id = r.getString("id")
                val cat = r.getString("category")
                require(cat in cats) { "rule $id: unknown category $cat" }
                require(rules.none { it.id == id }) { "duplicate rule id $id" }
                val patterns = strings(r.getJSONArray("patterns"))
                require(patterns.isNotEmpty()) { "rule $id has no patterns" }
                val unless = r.optJSONArray("unless")?.let { strings(it) }.orEmpty().flatMap { u ->
                    if (u.startsWith("@")) guards[u.substring(1)] ?: throw IllegalArgumentException("rule $id: unknown guard $u") else listOf(u)
                }
                val after = r.optJSONObject("after")?.let { a -> After(strings(a.getJSONArray("kinds")).toSet(), a.getInt("withinTurns")) }
                rules += Rule(
                    id = id, category = cat,
                    speaker = when (r.optString("speaker", "far")) { "far" -> Who.FAR; "me" -> Who.ME; "any" -> Who.ANY
                        else -> throw IllegalArgumentException("rule $id: bad speaker") },
                    kind = r.optString("kind", id), weight = r.getInt("weight"), label = r.getString("label"),
                    critical = r.optBoolean("critical", false), advice = r.optString("advice", "").ifEmpty { null },
                    booster = r.optBoolean("booster", false), after = after,
                    pattern = compile(patterns), guard = if (unless.isEmpty()) null else compile(unless),
                )
            }
            val kinds = rules.map { it.kind }.toSet()
            rules.forEach { r -> r.after?.kinds?.forEach { require(it in kinds) { "rule ${r.id}: after.kinds has unknown kind $it" } } }

            val combos = ArrayList<Combo>()
            o.optJSONArray("combos")?.let { ca ->
                for (i in 0 until ca.length()) {
                    val x = ca.getJSONObject(i)
                    val all = strings(x.getJSONArray("all")).toSet()
                    all.forEach { require(it in kinds) { "combo ${x.getString("id")}: unknown kind $it" } }
                    combos += Combo(x.getString("id"), all, x.getInt("bonus"), x.optString("label", ""))
                }
            }

            return Rules(o.optInt("version", 1), bands, sc.getDouble("repeatDecay"), stack, sc.getInt("criticalFloor"), sc.optInt("comboCap", 100),
                sc.getString("criticalAdvice"), ctx, fallback, cats, rules, combos)
        }

        private fun strings(a: JSONArray): List<String> = List(a.length()) { a.getString(it) }

        // ---------------- pattern compiler ----------------

        private const val PREFIX = "[והבלשמכ]{0,3}"
        private const val GAP = "(?: \\S+){0,3}"

        /** One regex for a list of phrase alternatives, matched against [ShieldText.normalise] output. */
        internal fun compile(patterns: List<String>): Matcher =
            Matcher(patterns.map { anchor(it) }.toTypedArray(), patterns.map { Regex(phrase(it)) }.toTypedArray())

        /** Longest literal word of a phrase (null when it has none, e.g. "<code>"). */
        private fun anchor(p: String): String? = p.trim().split(Regex("\\s+"))
            .filter { it != ".." && !(it.startsWith("<") && it.endsWith(">")) }
            .flatMap { ShieldText.chars(it.removeSuffix("*")).split(' ') }
            .filter { it.isNotEmpty() }
            .maxByOrNull { it.length }

        private fun phrase(p: String): String {
            val parts = ArrayList<String>()   // regex pieces; GAP marks a gap
            for (raw in p.trim().split(Regex("\\s+"))) {
                when (raw) {
                    ".." -> parts += GAP
                    "<code>" -> parts += "\\d{4,8}"
                    "<long>" -> parts += "\\d{9,19}"
                    "<num>" -> parts += "\\d+"
                    else -> {
                        val star = raw.endsWith("*")
                        val words = ShieldText.chars(raw.removeSuffix("*")).split(' ').filter { it.isNotEmpty() }
                        words.forEachIndexed { i, w ->
                            val heb = w[0] in 'א'..'ת'
                            val tail = if (star && i == words.lastIndex) "\\p{L}*" else ""
                            parts += (if (heb) PREFIX else "") + w + tail   // w is letters/digits only: no escaping needed
                        }
                    }
                }
            }
            while (parts.firstOrNull() == GAP) parts.removeAt(0)
            while (parts.lastOrNull() == GAP) parts.removeAt(parts.lastIndex)
            require(parts.isNotEmpty()) { "empty pattern '$p'" }
            val sb = StringBuilder("(?<!\\S)")
            var first = true
            for (part in parts) {
                if (part == GAP) { sb.append(GAP); continue }
                if (!first) sb.append(' ')
                sb.append(part); first = false
            }
            return sb.append("(?!\\S)").toString()
        }
    }
}

/**
 * Text normalisation shared by patterns and utterances: lowercase Latin, strip niqqud, drop geresh/quotes, unify
 * Hebrew final letters, everything else that is not a letter or digit becomes a single space, spoken Hebrew digit
 * runs (3+ words) become digits, and adjacent digit groups merge ("4 8 2 9" -> "4829").
 */
object ShieldText {
    private val FINALS = mapOf('ך' to 'כ', 'ם' to 'מ', 'ן' to 'נ', 'ף' to 'פ', 'ץ' to 'צ')
    private val DROP = setOf('׳', '״', '\'', '"', '`', '‘', '’', '“', '”', '´')
    private val DIGIT_WORDS = mapOf(
        "אפס" to '0', "אחת" to '1', "אחד" to '1', "שתיימ" to '2', "שתימ" to '2', "שניימ" to '2', "שנימ" to '2',
        "שלוש" to '3', "שלש" to '3', "ארבע" to '4', "חמש" to '5', "שש" to '6', "שבע" to '7', "שמונה" to '8', "תשע" to '9',
    )
    private val SENTENCE = Regex("[!?;:\\n\\r]+|(?<!\\d)\\.|\\.(?!\\d)")

    /** Character level only: one space between tokens. */
    fun chars(s: String): String {
        val sb = StringBuilder(s.length)
        var space = true
        for (ch0 in s) {
            val ch = ch0.lowercaseChar()
            when {
                ch in '֑'..'ׇ' && ch != '־' -> {}           // niqqud / cantillation (not maqaf)
                ch in DROP -> {}
                ch.isLetterOrDigit() -> { sb.append(FINALS[ch] ?: ch); space = false }
                else -> if (!space) { sb.append(' '); space = true }
            }
        }
        return sb.toString().trimEnd()
    }

    /** Full normalisation of one sentence. */
    fun normalise(s: String): String {
        val toks = chars(s).split(' ').filter { it.isNotEmpty() }
        if (toks.isEmpty()) return ""
        // spoken digit words -> digits, only for runs of 3+ (so "שש" alone stays a word)
        val dig = toks.map { t -> DIGIT_WORDS[t] ?: if (t.length > 2 && t[0] == 'ו') DIGIT_WORDS[t.substring(1)] else null }
        val out = ArrayList<String>(toks.size)
        var i = 0
        while (i < toks.size) {
            if (dig[i] != null) {
                var j = i
                while (j < toks.size && (dig[j] != null || toks[j].all { it.isDigit() })) j++
                val words = (i until j).count { dig[it] != null }
                if (words >= 3) { out += (i until j).joinToString("") { dig[it]?.toString() ?: toks[it] }; i = j; continue }
            }
            out += toks[i]; i++
        }
        // merge adjacent digit groups
        val merged = ArrayList<String>(out.size)
        for (t in out) {
            if (t.all { it.isDigit() } && merged.isNotEmpty() && merged.last().all { it.isDigit() }) merged[merged.lastIndex] = merged.last() + t
            else merged += t
        }
        return merged.joinToString(" ")
    }

    /** Split an utterance into normalised sentences (guards apply per sentence). */
    fun sentences(text: String): List<String> = text.split(SENTENCE).map { normalise(it) }.filter { it.isNotEmpty() }
}
