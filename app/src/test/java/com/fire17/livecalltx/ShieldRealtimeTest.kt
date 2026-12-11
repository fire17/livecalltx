package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Shield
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
 * v0.4.0-b3 (owner ACC72D2D: on a real call both sides were transcribed but the meter never moved, even when talking
 * about passwords): partials are scored in real time, final-less engines (Live 1.1) still build evidence, and a far-side
 * password ask scores. Invented text only.
 */
class ShieldRealtimeTest {
    private val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
    private var now = 1_000_000L

    @Before fun setUp() {
        Shield.resetForTests(); assertTrue(Shield.install(rules)); CallScreenState.clear()
        CallScreenState.clock = { now }
    }
    @After fun tearDown() { CallScreenState.clear(); Shield.resetForTests(); CallScreenState.clock = System::currentTimeMillis }

    private fun ev(side: Int, id: String, text: String, final: Boolean) = CallScreenState.turn(side, TranscriptEvent.Turn(id, text, final, 0L))
    private fun ui(): JSONObject = JSONObject(CallScreenState.snapshot()).getJSONObject("shield")
    private fun score() = ui().getInt("score")

    @Test fun bankPasswordAskShowsDangerOnScreenWithinOneTurn() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        ev(PcmFrames.SIDE_FAR, "f1", "אני מהבנק, תגיד לי את הסיסמה שלך", true)
        val s = ui()
        assertTrue("score ${s.getInt("score")}", s.getInt("score") >= 50)
        assertTrue(s.getString("level") in setOf("danger", "stop"))
    }

    @Test fun liveStyleItemsWithNoFinalsStillMoveTheMeter() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        // Live 1.1: deltas fold per item and the item is never closed with final=true
        ev(PcmFrames.SIDE_FAR, "a1", "שלום", false)
        now += 300; ev(PcmFrames.SIDE_FAR, "a1", "שלום, מדברים מהבנק", false)
        now += 1_300; ev(PcmFrames.SIDE_FAR, "a1", "שלום, מדברים מהבנק, יש פעילות חשודה בחשבון שלך", false)
        val whileSpeaking = score()
        assertTrue("moved while still speaking: $whileSpeaking", whileSpeaking >= 25)
        assertEquals("nothing committed yet", 0, Shield.turnsFar)
        // a new item on the same side commits the old one
        now += 500; ev(PcmFrames.SIDE_FAR, "a2", "שלחנו לך קוד", false)
        assertEquals(1, Shield.turnsFar)
        now += 1_300; ev(PcmFrames.SIDE_FAR, "a2", "שלחנו לך קוד, תקריא לי אותו", false)
        // silence: the level ticks keep coming; after 4 s the open item counts as finished
        now += CallScreenState.COMMIT_IDLE_MS; CallScreenState.level(PcmFrames.SIDE_FAR, -60.0)
        assertEquals(2, Shield.turnsFar)
        assertEquals(1, Shield.commitsByNextItem); assertEquals(1, Shield.commitsByTimeout)
        assertTrue("score ${score()}", score() >= 50)
        // me reading digits with no final either: committed on idle → critical
        now += 500; ev(PcmFrames.SIDE_ME, "m1", "הקוד הוא 4 8 7 2 9 1", false)
        assertTrue("critical shown at once: ${ui()}", ui().getBoolean("critical") || score() >= 75)
        now += CallScreenState.COMMIT_IDLE_MS; CallScreenState.level(PcmFrames.SIDE_ME, -60.0)
        assertEquals(1, Shield.turnsMe)
        assertEquals("stop", ui().getString("level"))
    }

    @Test fun growingPartialsDoNotInflateTheScore() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        val text = "אני מהבנק, תגיד לי את הסיסמה שלך"
        ev(PcmFrames.SIDE_FAR, "f1", text, true)
        val once = score()
        CallScreenState.clear(); Shield.resetForTests(); Shield.install(rules)
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        repeat(10) { now += 1_500; ev(PcmFrames.SIDE_FAR, "f1", text, false) }
        assertTrue("peeked: ${Shield.peeks}", Shield.peeks >= 10)
        assertEquals(once, score())
        ev(PcmFrames.SIDE_FAR, "f1", text, true)
        assertEquals("the final commits exactly once", once, score())
        assertEquals(1, Shield.turnsFar)
    }

    @Test fun partialsAreThrottledPerSide() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        repeat(20) { i -> now += 100; ev(PcmFrames.SIDE_FAR, "f1", "שלום מה שלומך " + "א".repeat(i + 1), false) }
        assertTrue("2 s of 10 Hz partials → ≤ 3 peeks, got ${Shield.peeks}", Shield.peeks <= 3)
    }

    @Test fun anEngineWithFinalsIsNotDoubleCountedByIdleCommits() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        ev(PcmFrames.SIDE_FAR, "x0", "שלום", true) // this side sends finals
        ev(PcmFrames.SIDE_FAR, "f1", "שלחנו לך קוד אימות", false)
        now += CallScreenState.COMMIT_IDLE_MS + 1; CallScreenState.level(PcmFrames.SIDE_FAR, -60.0)
        assertEquals("no idle commit on a final-sending side", 1, Shield.turnsFar)
        ev(PcmFrames.SIDE_FAR, "f1", "שלחנו לך קוד אימות", true)
        assertEquals(2, Shield.turnsFar)
    }

    @Test fun bareStrangerPasswordAskIsSuspiciousButAKnownContactsIsNotDanger() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        ev(PcmFrames.SIDE_FAR, "f1", "תגיד לי את הסיסמה שלך", true)
        assertTrue("stranger: ${score()}", score() in 25..49)
        CallScreenState.clear()
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = CallContext.NONE.copy(known = true))
        ev(PcmFrames.SIDE_FAR, "f1", "תגיד לי את הסיסמה שלך", true)
        assertTrue("known contact: ${score()}", score() < 50)
    }

    @Test fun criticalPinsStopEvenForAKnownContact() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = CallContext.NONE.copy(known = true))
        ev(PcmFrames.SIDE_FAR, "f1", "תגיד לי את הסיסמה שלך", true)
        ev(PcmFrames.SIDE_ME, "m1", "אחת שתיים שלוש ארבע חמש שש", true)
        assertEquals("stop", ui().getString("level"))
        assertTrue(ui().getBoolean("critical"))
    }

    @Test fun wifiPasswordAndWarningsStaySafe() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        ev(PcmFrames.SIDE_FAR, "f1", "אמרתי לך לא לתת לאף אחד את הסיסמה שלך", true)
        assertTrue("warning: ${score()}", score() < 25)
        ev(PcmFrames.SIDE_ME, "m1", "שכחתי את הסיסמה של הוויפי", true)
        assertTrue("me: ${score()}", score() < 25)
    }
}
