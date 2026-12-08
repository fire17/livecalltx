package com.fire17.livecalltx

import com.fire17.livecalltx.stt.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TranscriptParserTest {
    private fun wire(type: String, id: String, field: String, text: String) = JSONObject()
        .put("type", "conversation.item.input_audio_transcription.$type").put("item_id", id).put(field, text).toString()
    @Test fun deltasFoldByItem_notNewestBubble() {
        val p = TranscriptParser()
        p.parse(wire("delta", "a", "delta", "one")); p.parse(wire("delta", "b", "delta", "other"))
        val a = p.parse(wire("delta", "a", "delta", " two")) as TranscriptEvent.Turn
        assertEquals("a", a.itemId); assertEquals("one two", a.text); assertFalse(a.final)
        val final = p.parse(wire("completed", "a", "transcript", "One, two.")) as TranscriptEvent.Turn
        assertEquals("One, two.", final.text); assertTrue(final.final)
        assertNull(p.parse(wire("delta", "a", "delta", "duplicate")))
    }
    @Test fun apiPlanInterimReplacesWholeUtterance() {
        val p = TranscriptParser()
        p.parse("""{"type":"interim","start_ms":100,"text":"one"}""")
        val t = p.parse("""{"type":"interim","start_ms":100,"text":"one two"}""") as TranscriptEvent.Turn
        assertEquals("one two", t.text); assertEquals("ap-100", t.itemId)
        val f = p.parse("""{"type":"final","start_ms":100,"end_ms":500,"text":"One two."}""") as TranscriptEvent.Turn
        assertTrue(f.final); assertEquals(500L, f.endMs)
    }
    @Test fun handoffGuardClosesProtocol_notTranscriptWords() {
        val p = TranscriptParser()
        listOf("""{"type":"response.created"}""", """{"type":"function_call"}""",
            """{"type":"conversation.item.created","item":{"type":"function_call"}}""",
            """{"type":"tool.result"}""").forEach { assertEquals(TranscriptEvent.HandoffBlocked, p.parse(it)) }
        assertTrue(p.parse(wire("delta", "ok", "delta", "response.created tool function_call")) is TranscriptEvent.Turn)
    }
    @Test fun failedEventsAreKeyedAndServerMessagesAreNotExposed() {
        val p = TranscriptParser()
        assertEquals(TranscriptEvent.Failed("a"), p.parse(wire("failed", "a", "error", "discard")))
        assertEquals(TranscriptEvent.Error, p.parse("""{"type":"error","message":"never expose"}"""))
        assertEquals(TranscriptEvent.Ready, p.parse("""{"type":"ready"}"""))
    }
}
