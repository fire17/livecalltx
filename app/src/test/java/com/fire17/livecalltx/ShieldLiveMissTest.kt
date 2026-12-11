package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Judge
import com.fire17.livecalltx.shield.JudgeVerdict
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * v0.4.0-b5 regression: the owner's staged scam call on b3 (vc102) showed "7" / "לא זוהה סיכון" while the far side
 * asked for the SMS code and I read four digits back. The two bubbles below are the staged call's text (a test call the
 * owner played himself, no real victim). Whatever the engine path (finals, partials only, a stuck judge), a critical
 * L0 hit must show עצור with a number ≥ 75.
 */
class ShieldLiveMissTest {
    private val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
    private var now = 1_000_000L

    private val far = "יוסי מהבנק, אני צריך ש... אה, תביא לי, אה, בבקשה את הקוד שקיבלת ב-SMS כדי לוודא שזה אתה. נראה שמישהו פרץ לך לחשבון, ואנחנו רוצים לסדר את זה קיבלת הלו, אוי אוי אוי. רגע, אני כבר נותן לך את הקוד"
    private val me = "Hello. Oi, oi, oi .Estamos com um detalhe técnico אוקיי, אני רואה את הקוד שקיבלתי ב-SMS, אני אקריא לך אותו רגע שש, שלוש, שתיים, שתיים"
    private val hidden = CallContext.NONE.copy(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.HIDDEN)

    @Before fun setUp() {
        Shield.resetForTests(); assertTrue(Shield.install(rules)); CallScreenState.clear()
        CallScreenState.clock = { now }
    }
    @After fun tearDown() { CallScreenState.clear(); Shield.resetForTests(); CallScreenState.clock = System::currentTimeMillis }

    private fun ev(side: Int, id: String, text: String, final: Boolean) = CallScreenState.turn(side, TranscriptEvent.Turn(id, text, final, 0L))
    private fun ui(): JSONObject = JSONObject(CallScreenState.snapshot()).getJSONObject("shield")
    private fun tick(ms: Long) { now += ms; CallScreenState.level(PcmFrames.SIDE_FAR, -60.0) }

    /** word by word, ~3 words a second, never closed */
    private fun speak(side: Int, id: String, text: String) {
        val w = text.split(" ")
        for (i in 1..w.size) { now += 330; ev(side, id, w.take(i).joinToString(" "), false) }
    }

    private fun assertStop(where: String) {
        val s = ui()
        assertEquals("$where: $s", "stop", s.getString("level"))
        assertTrue("$where: $s", s.getInt("score") >= 75)
        assertTrue("$where: $s", s.getString("categoryHe").isNotBlank())
        assertTrue("$where: $s", !s.getString("now").startsWith("לא זוהה"))
    }

    /** A judge that answers every committed turn with "safe 10" (the screenshot's 7 ≈ 0.7·10). */
    private fun stuckJudge() = Shield.attachJudge { l ->
        object : Judge {
            override fun onTurn(turn: ShieldTurn, ctx: CallContext) =
                l.onVerdict(JudgeVerdict(10, "safe", "none", emptyList(), emptyList(), emptyList(), ""))
            override fun close() {}
        }
    }

    @Test fun finalsBothSidesStop() {
        stuckJudge()
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden)
        ev(PcmFrames.SIDE_FAR, "f1", far, true)
        assertStop("far ask")
        ev(PcmFrames.SIDE_ME, "m1", me, true)
        assertStop("my digits"); assertTrue(ui().getBoolean("critical"))
    }

    @Test fun bothBubblesStillOpenStopsWhileIAmStillSpeaking() {
        // the Live/rt21 shape: both items still growing, no final yet; my digits come while the ask is still open
        stuckJudge()
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden)
        speak(PcmFrames.SIDE_FAR, "f1", far)
        assertStop("far ask, still open")
        speak(PcmFrames.SIDE_ME, "m1", me)
        tick(CallScreenState.PEEK_MS)
        assertStop("my digits, still open"); assertTrue("critical live: ${ui()}", ui().getBoolean("critical"))
    }

    @Test fun anEarlierFinalOnTheSameSideDoesNotFreezeTheAskAsAPeek() {
        // the far side already sent one final this call (so b3 never idle-committed it), then the long ask never closes
        stuckJudge()
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden)
        ev(PcmFrames.SIDE_FAR, "f0", "שלום", true)
        ev(PcmFrames.SIDE_ME, "m0", "כן, שלום", true)
        speak(PcmFrames.SIDE_FAR, "f1", far)
        // a committed turn of the other side that has nothing in it must not pull the meter back down
        ev(PcmFrames.SIDE_ME, "m1", "Hello. Oi, oi, oi", true)
        assertStop("after an unrelated committed turn")
        repeat(100) { tick(100) }      // 10 s of silence, no final for f1
        assertEquals("the ask became evidence", 2, Shield.turnsFar)
        ev(PcmFrames.SIDE_ME, "m2", "אוקיי, אני רואה את הקוד שקיבלתי ב-SMS, אני אקריא לך אותו רגע שש, שלוש, שתיים, שתיים", true)
        assertStop("my digits"); assertTrue(ui().getBoolean("critical"))
    }

    @Test fun aLowJudgeNeverPullsAnL0StopBelowStop() {
        stuckJudge()
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden)
        ev(PcmFrames.SIDE_FAR, "f1", far, true)
        repeat(5) { ev(PcmFrames.SIDE_FAR, "f${it + 2}", "רגע, אני כבר נותן לך", true) }
        assertStop("after 5 low verdicts")
    }
}
