package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.ChatFolder
import com.fire17.livecalltx.call.ChatTuning
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** v0.3.3: one bubble per speaker turn, like the demo. */
class ChatFolderTest {
    private var t = 0L
    private val f = ChatFolder { t }
    private val ME = PcmFrames.SIDE_ME; private val FAR = PcmFrames.SIDE_FAR
    private fun delta(side: Int, id: String, text: String) = f.event(side, TranscriptEvent.Turn(id, text, false, 0))
    private fun final(side: Int, id: String, text: String, start: Long = 0, end: Long? = 2_000) = f.event(side, TranscriptEvent.Turn(id, text, true, start, end))

    @After fun clean() { CallScreenState.clock = System::currentTimeMillis; CallScreenState.clear() }

    @Test fun sameSideDeltasAndFinalsMergeIntoOneLiveBubble() {
        delta(ME, "a", "שלום"); t += 300; delta(ME, "a", "שלום מה"); t += 300; final(ME, "a", "שלום מה שלומך")
        t += 500; delta(ME, "b", "אני רוצה"); t += 400; final(ME, "b", "אני רוצה לשאול משהו")
        assertEquals(1, f.all.size)
        assertEquals("שלום מה שלומך אני רוצה לשאול משהו", f.all[0].text); assertTrue(f.all[0].final)
        t += 200; delta(ME, "c", "ועוד")
        assertEquals(1, f.all.size); assertFalse(f.all[0].final) // still growing live
    }

    @Test fun speakerChangeStartsANewBubble() {
        final(ME, "a", "שלום מה שלומך"); t += 200
        final(FAR, "x", "בסדר גמור תודה"); t += 200
        final(ME, "b", "יופי לשמוע את זה")
        assertEquals(listOf(ME, FAR, ME), f.all.map { it.side })
        assertEquals("בסדר גמור תודה", f.all[1].text)
    }

    @Test fun silenceGapStartsANewBubble() {
        final(ME, "a", "משפט ראשון ארוך"); t += ChatTuning.SILENCE_GAP_MS - 1
        final(ME, "b", "עדיין אותו תור")
        assertEquals(1, f.all.size)
        t += ChatTuning.SILENCE_GAP_MS
        final(ME, "c", "תור חדש אחרי שתיקה")
        assertEquals(2, f.all.size); assertEquals("תור חדש אחרי שתיקה", f.all[1].text)
        assertEquals(3_000L, ChatTuning.SILENCE_GAP_MS) // v0.3.4: NewLive's join window
    }

    @Test fun shortFinalsMergeIntoPreviousSameSideBubble() {
        final(ME, "a", "זה משפט מלא וארוך")
        t += 5_000 // past the silence gap: would normally be a new bubble
        final(ME, "b", "כן")                              // 1 word -> merged back
        assertEquals(1, f.all.size); assertEquals("זה משפט מלא וארוך כן", f.all[0].text)
        t += 5_000
        final(ME, "c", "שתי מילים", start = 1_000, end = 1_400) // 400 ms -> merged back
        assertEquals(1, f.all.size)
        // A short final with the other side in between still merges into the previous SAME-side bubble.
        t += 100; final(FAR, "x", "אני שומע אותך טוב"); t += 5_000; final(ME, "d", "אוקיי")
        assertEquals(listOf(ME, FAR), f.all.map { it.side }); assertTrue(f.all[0].text.endsWith("אוקיי"))
        // A first-ever short final with no earlier bubble of that side stays (nothing to merge into).
        val g = ChatFolder { 0 }; g.event(FAR, TranscriptEvent.Turn("y", "כן", true, 0, 100)); assertEquals(1, g.all.size)
    }

    @Test fun lateFinalUpdatesItsOwnBubbleNotTheNewest() {
        delta(ME, "a", "אני רוצה")               // my bubble opens
        t += 100; final(FAR, "x", "רגע רגע אני כאן")  // the other side's bubble is now the newest
        t += 100; final(ME, "a", "אני רוצה לשאול משהו") // MY late final arrives
        assertEquals(listOf(ME, FAR), f.all.map { it.side })
        assertEquals("אני רוצה לשאול משהו", f.all[0].text)   // replaced in place, in MY bubble
        assertEquals("רגע רגע אני כאן", f.all[1].text)       // the newest bubble is untouched
        // An interim REPLACES its segment's text (no duplicated words).
        delta(FAR, "y", "ומה"); delta(FAR, "y", "ומה איתך")
        assertEquals("רגע רגע אני כאן ומה איתך", f.all[1].text)
    }

    @Test fun capsAt4000CharsAnd200Bubbles() {
        final(ME, "a", "א".repeat(5_000) + " סוף")
        assertTrue(f.all[0].text.length <= ChatTuning.MAX_TEXT); assertTrue(f.all[0].text.endsWith("סוף"))
        repeat(250) { i -> t += 100; final(if (i % 2 == 0) FAR else ME, "k$i", "משפט מספר $i ארוך") }
        assertEquals(ChatTuning.MAX_BUBBLES, f.all.size)
    }

    @Test fun emptyAndPunctuationOnlyFinalsAreDropped() {
        final(ME, "a", "   "); final(ME, "b", "…?!."); final(FAR, "c", "")
        assertTrue(f.all.isEmpty())
        delta(ME, "d", "רגע"); final(ME, "d", "...")
        assertTrue(f.all.isEmpty())
    }

    @Test fun callScreenSnapshotIsOneOrderedConversationAndIsWiped() {
        CallScreenState.clock = { t }
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        CallScreenState.turn(ME, TranscriptEvent.Turn("a", "שלום מה שלומך", true, 0, 1_000)); t += 100
        CallScreenState.turn(FAR, TranscriptEvent.Turn("x", "בסדר תודה רבה", true, 0, 1_000)); t += 100
        CallScreenState.turn(FAR, TranscriptEvent.Turn("y", "ומה איתך", false, 0))
        val chat = JSONObject(CallScreenState.snapshot(gateOn = true)).getJSONArray("chat")
        assertEquals(2, chat.length())
        assertEquals("me", chat.getJSONObject(0).getString("speaker")); assertEquals("אני", chat.getJSONObject(0).getString("label"))
        assertEquals("them", chat.getJSONObject(1).getString("speaker")); assertEquals("הצד השני", chat.getJSONObject(1).getString("label"))
        assertEquals("בסדר תודה רבה ומה איתך", chat.getJSONObject(1).getString("text")); assertFalse(chat.getJSONObject(1).getBoolean("final"))
        CallScreenState.clear()
        assertEquals(0, JSONObject(CallScreenState.snapshot()).getJSONArray("chat").length())
    }

    @Test fun clientRendersOneChatWithSidesAndAutoScroll() {
        val assets = java.io.File(System.getProperty("lctx.project"), "src/main/assets/call")
        val js = java.io.File(assets, "client.js").readText(); val html = java.io.File(assets, "index.html").readText()
        assertTrue(js.contains("state.chat")); assertTrue(js.contains("const side = t.speaker === 'me' ? 'me' : (t.speaker === 'live' ? 'live' : 'them')")) // v0.3.11 label move: + the separate Live speaker; assertTrue(js.contains("e.row.className = 'bubble ' + side"))
        assertTrue(js.contains("if (stick) follow(); else jump.hidden = false"))
        assertTrue(html.contains("הודעות חדשות ↓"))
        assertTrue(js.contains("e.who.textContent = first ? t.label : ''")) // label only on the first bubble of a run
        assertTrue(html.contains(".bubble.first { margin-top:10px; }"))   // extra gap at a speaker change
        assertTrue(html.contains(".bubble.me { align-self:flex-end;")); assertTrue(html.contains(".bubble.them { align-self:flex-start;"))
        listOf("fetch", "XMLHttpRequest", "WebSocket", "localStorage", "sessionStorage", "indexedDB", "innerHTML").forEach { assertFalse(it, js.contains(it)) }
    }
}
