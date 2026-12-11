package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.call.CallSessionCore
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.diag.DiagStore
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.LiveTranscription
import com.fire17.livecalltx.stt.TranscriptEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * v0.4.0-b2 (owner feedback ACED184E: "no transcripts, the meter never moved"): the chain from a transcript turn to
 * the shield, its Genie Link counters (numbers only), and the never-silent status lines.
 */
class ShieldChainTest {
    private val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()

    @Before fun setUp() { Shield.resetForTests(); assertTrue(Shield.install(rules)); CallScreenState.clear() }
    @After fun tearDown() { CallScreenState.clear(); Shield.resetForTests() }

    private fun turn(side: Int, id: String, text: String) = CallScreenState.turn(side, TranscriptEvent.Turn(id, text, true, 0L))

    @Test fun finalTurnsOfBothSidesReachTheShieldAndAreCounted() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        turn(PcmFrames.SIDE_FAR, "f1", "שלום, מדברים מהבנק, נפרץ לך החשבון ואנחנו צריכים לאמת את הזהות שלך")
        turn(PcmFrames.SIDE_FAR, "f2", "שלחנו לך עכשיו קוד בהודעה, תקריא לי אותו בבקשה")
        turn(PcmFrames.SIDE_ME, "m1", "רגע, הקוד הוא 4 8 7 2 9 1")
        turn(PcmFrames.SIDE_ME, "m1", "רגע, הקוד הוא 4 8 7 2 9 1") // the same final again: scored once
        CallScreenState.turn(PcmFrames.SIDE_FAR, TranscriptEvent.Turn("f3", "עוד רגע", false, 0L)) // a partial: not scored
        assertEquals(2, Shield.turnsFar); assertEquals(1, Shield.turnsMe)
        assertTrue("score ${Shield.scoreMax}", Shield.scoreMax >= 90)

        // The Genie Link carries the three numbers, and never the words.
        DiagStore.vizBegin()
        val v = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("visualizer")
        assertEquals(2, v.getInt("shield_turns_far")); assertEquals(1, v.getInt("shield_turns_me"))
        assertEquals(Shield.scoreMax, v.getInt("shield_score_max"))
        assertFalse(v.toString().contains("קוד")); assertFalse(v.toString().contains("4872"))

        // A new call starts the counters from zero.
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        assertEquals(0, Shield.turnsFar); assertEquals(0, Shield.turnsMe); assertEquals(0, Shield.scoreMax)
    }

    @Test fun selfTestJudgesMyWordsAsTheFarSideButKeepsMyLabel() {
        CallScreenState.selfTest = true
        try {
            CallScreenState.begin(CallScreenState.Kind.CELLULAR)
            turn(PcmFrames.SIDE_ME, "m1", "שלום, מדברים מהבנק, נפרץ לך החשבון. שלחנו לך קוד בהודעה, תקריא לי אותו בבקשה")
            assertEquals(1, Shield.turnsFar); assertEquals(0, Shield.turnsMe)
            assertTrue("score ${Shield.assessment.score}", Shield.assessment.level.ordinal >= com.fire17.livecalltx.shield.Level.DANGER.ordinal)
            // The transcript still says it was me.
            assertTrue(CallScreenState.snapshot().contains("\"speaker\":\"me\"")); assertFalse(CallScreenState.snapshot().contains("\"speaker\":\"them\""))
            // The demo is never affected (its script has both sides).
            CallScreenState.begin(CallScreenState.Kind.CELLULAR, demo = true)
            turn(PcmFrames.SIDE_ME, "m2", "רגע, הקוד הוא 4 8 7 2 9 1")
            assertEquals(1, Shield.turnsMe)
        } finally { CallScreenState.selfTest = false }
    }

    @Test fun noKeySaysSoInBigTextEvenIfASessionCouldOpen() {
        // A factory that opens (e.g. the Mac route) but no APIPlan key: still the plain no-key line.
        val core = CallSessionCore(hasKey = { false }) { LiveTranscription(gate = { true }) { _, _, _ -> null } }
        core.callStarted(CallScreenState.Kind.CELLULAR)
        assertEquals("אין מפתח תמלול – אין תמלול ואין שיפוט", JSONObject(CallScreenState.snapshot()).getString("status"))
        core.callEnded()
    }

    @Test fun feedNeverSaysWaitingWhileTranscriptionIsDead() {
        fun ph() = JSONObject(CallScreenState.snapshot(gateOn = true)).getString("placeholder")
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        assertEquals("", ph())                                   // healthy: the page's own "waiting for speech"
        CallScreenState.status(CallScreenState.CONNECTING); assertEquals("", ph())
        CallScreenState.status(CallScreenState.NO_KEY); assertEquals("התמלול לא פעיל", ph())
        CallScreenState.status("")
        CallScreenState.sideDead(PcmFrames.SIDE_FAR); assertEquals("הצד השני לא מחובר", ph())
        CallScreenState.sideDead(PcmFrames.SIDE_ME); assertEquals("התמלול לא פעיל", ph())
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)    // a new call starts clean
        assertEquals("", ph())
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, demo = true)
        CallScreenState.status(CallScreenState.NO_KEY); assertEquals("", ph())
        CallScreenState.clear()
    }

    @Test fun droppedLineIsAFixedLabel() {
        assertEquals("התמלול נותק (הצד השני · HTTP_429)", CallScreenState.dropped(PcmFrames.SIDE_FAR, "http_429"))
        assertEquals("התמלול נותק (אני · CONNECT)", CallScreenState.dropped(PcmFrames.SIDE_ME, "connect"))
        assertFalse(CallScreenState.dropped(PcmFrames.SIDE_FAR, "bad thing: {\"x\"}").contains(" thing"))
    }

        @Test fun connectingLineGoesAwayWithTheFirstWords() {
        CallScreenState.begin(CallScreenState.Kind.CELLULAR)
        CallScreenState.status(CallScreenState.CONNECTING)
        CallScreenState.connected()
        assertEquals("", CallScreenState.status)
        CallScreenState.status(CallScreenState.NO_KEY)
        CallScreenState.connected() // a problem line is never cleared by "connected"
        assertEquals(CallScreenState.NO_KEY, CallScreenState.status)
    }
}
