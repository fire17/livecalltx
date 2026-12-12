package com.fire17.livecalltx.shield

import org.json.JSONArray
import org.json.JSONObject

/**
 * β Shield L1: the wire protocol of the Realtime 2.1 judge. Pure functions only, so the Mac harness
 * (harness/, Python) can mirror them 1:1 and measure exactly what the phone runs.
 *
 * Levels (score bands) come from judge.json; the screen maps them via [hebrew].
 * The judge is a SILENT OBSERVER: a text-only realtime session that is fed the call as labelled user
 * items ("[המתקשר]: …" / "[המשתמש]: …") and answers ONLY through a forced function call
 * (report / summarize). It never produces audio, never replies to the speakers.
 * The prompt, schemas and timings come from assets/shield/judge.json (shared with the harness).
 */
object JudgeProtocol {

    enum class Speaker(val key: String) { CALLER("caller"), USER("user") }

    class Config(
        val model: String,
        val instructions: String,
        val labels: Map<Speaker, String>,
        val contextLabel: String,
        val contextTemplate: String,
        val bands: List<Band>,
        val reportTool: JSONObject,
        val summaryTool: JSONObject,
        val reportInstructions: String,
        val summaryInstructions: String,
        val windowTurns: Int,
        val summaryFirstMs: Long,
        val summaryEveryMs: Long,
    ) {
        val reportName: String get() = reportTool.optString("name", "report")
        val summaryName: String get() = summaryTool.optString("name", "summarize")

        companion object {
            const val MAX_INSTRUCTIONS = 24_000

            /** Accepts the harness layout ("tool", "levels", "context_template") and the phone layout ("report_tool"). */
            fun parse(json: String): Config {
                val j = JSONObject(json)
                val l = j.optJSONObject("speaker_labels") ?: JSONObject()
                val report = j.optJSONObject("report_tool") ?: j.getJSONObject("tool")
                val summary = j.optJSONObject("summary_tool") ?: JSONObject(DEFAULT_SUMMARY_TOOL)
                val bands = j.optJSONArray("levels")?.let { a ->
                    (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { b ->
                        b.optString("id").takeIf { it.isNotBlank() }?.let { Band(it, b.optString("he", it), b.optInt("min", 0)) } } }
                }?.sortedBy { it.min }?.takeIf { it.isNotEmpty() } ?: DEFAULT_BANDS
                require(report.optString("name").isNotBlank() && summary.optString("name").isNotBlank()) { "tool names" }
                return Config(
                    model = j.optString("model", "gpt-realtime-2.1"),
                    instructions = j.getString("instructions").trim().take(MAX_INSTRUCTIONS),
                    labels = mapOf(
                        Speaker.CALLER to l.optString("caller", "[המתקשר]"),
                        Speaker.USER to l.optString("user", "[המשתמש]"),
                    ),
                    contextLabel = l.optString("context", "[פרטי השיחה]"),
                    contextTemplate = j.optString("context_template", "{label}: כיוון={direction}; איש קשר מוכר={known_contact}; סוג מספר={number_kind}"),
                    bands = bands,
                    reportTool = report,
                    summaryTool = summary,
                    reportInstructions = j.optString("report_instructions"),
                    summaryInstructions = j.optString("summary_instructions"),
                    windowTurns = j.optInt("window_turns", 60).coerceIn(8, 400),
                    summaryFirstMs = (j.optDouble("summary_first_s", 20.0) * 1000).toLong().coerceIn(5_000, 120_000),
                    summaryEveryMs = (j.optDouble("summary_every_s", 30.0) * 1000).toLong().coerceIn(10_000, 600_000),
                )
            }
        }
    }

    /** What the judge said about the call so far. level ∈ safe|suspicious|danger (UI maps to Hebrew). */
    data class Verdict(
        val score: Int,
        val level: String,
        val category: String,
        val signals: List<String>,
        val asked: List<String>,
        val given: List<String>,
        val now: String,
    )

    data class Summary(val summary: String, val now: String, val asked: List<String>, val given: List<String>)

    /** A score band: [id] (wire, English) from score >= [min]; [he] is what the screen shows. */
    data class Band(val id: String, val he: String, val min: Int)

    /** Same bands as the harness's judge.json (safe 0-24, suspicious 25-49, danger 50-74, stop 75-100). */
    val DEFAULT_BANDS = listOf(Band("safe", "בטוח", 0), Band("suspicious", "חשוד", 25), Band("danger", "סכנה", 50), Band("stop", "עצור", 75))

    const val DEFAULT_SUMMARY_TOOL = """{"type":"function","name":"summarize","description":"Rolling summary of the whole call so far, in Hebrew. Call exactly once per request; never reply in text.","parameters":{"type":"object","additionalProperties":false,"properties":{"summary":{"type":"string","description":"2-4 short Hebrew sentences: who called, what they want, how it developed."},"now":{"type":"string","description":"One short Hebrew sentence: what is happening right now."},"asked":{"type":"array","items":{"type":"string"},"description":"What the caller asked the user for (Hebrew, short)."},"given":{"type":"array","items":{"type":"string"},"description":"What the user actually handed over (Hebrew, short)."}},"required":["summary","now","asked","given"]}}"""

    /** Call metadata as the first observed item (direction / saved contact / number kind; never the number itself). */
    fun contextItem(c: Config, id: String, direction: String, knownContact: Boolean?, numberKind: String): JSONObject =
        textItem(id, c.contextTemplate.replace("{label}", c.contextLabel).replace("{direction}", direction)
            .replace("{known_contact}", when (knownContact) { true -> "כן"; false -> "לא"; null -> "לא ידוע" })
            .replace("{number_kind}", numberKind))

    /** The session: text in, text/function out, NO audio and no server VAD (we decide when to respond). */
    fun sessionUpdate(c: Config): JSONObject = JSONObject().put("type", "session.update").put("session", JSONObject()
        .put("type", "realtime")
        .put("output_modalities", JSONArray().put("text"))
        .put("instructions", c.instructions)
        .put("audio", JSONObject().put("input", JSONObject().put("turn_detection", JSONObject.NULL)))
        .put("tools", JSONArray().put(c.reportTool).put(c.summaryTool))
        .put("tool_choice", "auto")
        .put("reasoning", JSONObject().put("effort", "minimal")))

    /** One finished turn of the call as an observed user item (our own id, so the window can delete it). */
    fun turnItem(c: Config, id: String, speaker: Speaker, text: String): JSONObject =
        textItem(id, "${c.labels.getValue(speaker)}: ${text.trim().take(4_000)}")

    /** The rolling summary, re-inserted at the start of the window once old turns were dropped. */
    fun summaryItem(id: String, summary: String): JSONObject = textItem(id, "[סיכום עד כה]: ${summary.trim().take(6_000)}")

    private fun textItem(id: String, text: String): JSONObject = JSONObject().put("type", "conversation.item.create")
        .put("item", JSONObject().put("id", id).put("type", "message").put("role", "user")
            .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", text))))

    /** Forced function response. response.instructions REPLACES the session's, so the base prompt is repeated. */
    fun responseCreate(c: Config, tool: String): JSONObject {
        val nudge = if (tool == c.summaryName) c.summaryInstructions else c.reportInstructions
        return JSONObject().put("type", "response.create").put("response", JSONObject()
            .put("output_modalities", JSONArray().put("text"))
            .put("tool_choice", JSONObject().put("type", "function").put("name", tool))
            .put("instructions", (c.instructions + if (nudge.isBlank()) "" else "\n\n$nudge").take(Config.MAX_INSTRUCTIONS))
            .put("metadata", JSONObject().put("shield", tool)))
    }

    fun deleteItem(id: String): JSONObject = JSONObject().put("type", "conversation.item.delete").put("item_id", id)

    /** Closes a forced call so the conversation stays well-formed; no response.create follows it. */
    fun functionOutput(callId: String): JSONObject = JSONObject().put("type", "conversation.item.create")
        .put("item", JSONObject().put("type", "function_call_output").put("call_id", callId).put("output", "{\"ok\":true}"))

    /** The level ALWAYS follows the score band (a model's mismatched level never wins over its own number). */
    fun parseVerdict(arguments: String, bands: List<Band> = DEFAULT_BANDS): Verdict? {
        val j = runCatching { JSONObject(arguments) }.getOrNull() ?: return null
        if (!j.has("score")) return null
        val score = j.optDouble("score", Double.NaN).takeIf { !it.isNaN() }?.toInt()?.coerceIn(0, 100) ?: return null
        val level = levelFor(score, bands)
        return Verdict(score, level, j.optString("category").take(60), strings(j, "signals"), strings(j, "asked"),
            strings(j, "given"), j.optString("now").take(400))
    }

    fun parseSummary(arguments: String): Summary? {
        val j = runCatching { JSONObject(arguments) }.getOrNull() ?: return null
        val s = j.optString("summary").trim()
        if (s.isEmpty()) return null
        return Summary(s.take(6_000), j.optString("now").take(400), strings(j, "asked"), strings(j, "given"))
    }

    fun levelFor(score: Int, bands: List<Band> = DEFAULT_BANDS): String = bands.lastOrNull { score >= it.min }?.id ?: bands.first().id

    fun hebrew(level: String, bands: List<Band> = DEFAULT_BANDS): String = bands.firstOrNull { it.id == level }?.he ?: level

    private fun strings(j: JSONObject, k: String): List<String> {
        val a = j.optJSONArray(k) ?: return emptyList()
        return (0 until minOf(a.length(), 12)).mapNotNull { a.optString(it).trim().take(120).ifEmpty { null } }
    }

    /** A provider event type as a fixed diag label (never free text). */
    fun label(type: String): String = when (type) {
        "session.created", "session.updated", "error", "response.created", "response.done",
        "response.function_call_arguments.done", "conversation.item.added", "conversation.item.created",
        "conversation.item.deleted",
        // b11 stall diag: where in a response the server went quiet
        "response.output_item.added", "response.output_item.done", "response.content_part.added",
        "response.content_part.done", "response.function_call_arguments.delta", "response.output_text.delta",
        "response.output_text.done", "rate_limits.updated", "conversation.item.done" -> type.replace('.', '_')
        else -> "other"
    }
}
