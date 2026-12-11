package com.fire17.livecalltx.stt

import org.json.JSONArray
import org.json.JSONObject

/** Text is returned to the UI only, never logged. Errors intentionally discard server messages. */
sealed interface TranscriptEvent {
    data object Ready : TranscriptEvent
    /** v0.3.4: `ready` that names the engine/model the server is ACTUALLY running (engine / model / session.model). */
    data class ReadyEngine(val engine: String) : TranscriptEvent
    data class Turn(val itemId: String, val text: String, val final: Boolean, val startMs: Long, val endMs: Long? = null) : TranscriptEvent
    data class Failed(val itemId: String) : TranscriptEvent
    /** v0.3.11: Live's OWN reply (role assistant / output transcript), never a caller's words. Shown only as the separate
     * "Live" speaker when the person turned on "הצג תשובות של Live". */
    data class Reply(val itemId: String, val text: String, val final: Boolean) : TranscriptEvent
    data object Done : TranscriptEvent
    data object Error : TranscriptEvent
    data object HandoffBlocked : TranscriptEvent
}

object HandoffGuard {
    fun forbidden(value: Any?): Boolean = when (value) {
        is JSONObject -> value.keys().asSequence().any { key ->
            val v = value.opt(key)
            key.lowercase().let { it in setOf("tool", "tools", "function", "functions") || it.startsWith("tool_") || it.contains("function_call") || it.contains("handoff") } ||
                (key == "type" && v is String && (v.startsWith("response.") || v.contains("function_call") || v.contains("tool") || v.contains("handoff"))) ||
                forbidden(v)
        }
        is JSONArray -> (0 until value.length()).any { forbidden(value.opt(it)) }
        else -> false // words in a transcript are never treated as protocol
    }
}

class TranscriptParser {
    private data class Fold(val text: String, val final: Boolean)
    private val items = LinkedHashMap<String, Fold>()
    /** v0.3.4: APIPlan ids are "ap-<start_ms>". If the server reuses a start (falls back to lastEnd) after that id was
     * finalized, the NEW utterance gets a fresh sub-id ("ap-<start_ms>-2", -3, ...) instead of being silently dropped. */
    private val alias = HashMap<String, String>()
    fun parse(raw: String): TranscriptEvent? {
        val j = runCatching { JSONObject(raw) }.getOrNull() ?: return TranscriptEvent.Error
        if (HandoffGuard.forbidden(j)) return TranscriptEvent.HandoffBlocked
        val type = j.optString("type")
        val start = j.optLong("start_ms", 0)
        return when (type) {
            "ready" -> (j.optString("engine").ifBlank { j.optString("model") }.ifBlank { j.optJSONObject("session")?.optString("model").orEmpty() })
                .take(64).let { if (it.isBlank()) TranscriptEvent.Ready else TranscriptEvent.ReadyEngine(it) }
            "interim", "final" -> turn(apId("ap-$start"), j.optString("text"), type == "final", start,
                if (type == "final") j.optLong("end_ms", start) else null, false)
            "conversation.item.input_audio_transcription.delta" -> turn(j.optString("item_id"), j.optString("delta"), false, start, null, true)
            "conversation.item.input_audio_transcription.completed" -> turn(j.optString("item_id"), j.optString("transcript"), true, start, null, false)
            "conversation.item.input_audio_transcription.failed" -> TranscriptEvent.Failed(j.optString("item_id"))
            "error" -> TranscriptEvent.Error
            "done" -> TranscriptEvent.Done
            else -> null
        }
    }
    /** The live id for an APIPlan base id: a finalized id is never reused for new words. */
    private fun apId(base: String): String {
        val cur = alias[base] ?: base
        if (items[cur]?.final != true) return cur
        var n = 2
        while (items.containsKey("$base-$n")) n++
        return "$base-$n".also { alias[base] = it }
    }

    private fun turn(id: String, text: String, final: Boolean, start: Long, end: Long?, delta: Boolean): TranscriptEvent? {
        if (id.isBlank()) return TranscriptEvent.Error
        val old = items[id]
        if (old?.final == true) return null
        val merged = ((if (delta) old?.text.orEmpty() else "") + text).take(16000)
        items[id] = Fold(merged, final)
        while (items.size > 200) items.remove(items.keys.first())
        while (alias.size > 200) alias.remove(alias.keys.first())
        return TranscriptEvent.Turn(id, merged, final, start, end)
    }
}
