package com.fire17.livecalltx

import com.fire17.livecalltx.call.CallScreenState
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Judge
import com.fire17.livecalltx.shield.JudgeVerdict
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shizu.tap.PcmFrames
import com.fire17.livecalltx.stt.TranscriptEvent
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.diag.DiagStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * v0.4.0-b5 F1/F2 regressions from the owner's staged b3 call (shield-lab replay: only "יוסי מהבנק, אני צריך ש..." was
 * committed, the code ask lived only as a peek, and a judge at 0 blended L0 23 down to 7). Invented/staged text only.
 */
class ShieldLiveMissF2Test {
    private val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
    private var now = 1_000_000L

    private val far = "יוסי מהבנק, אני צריך ש... אה, תביא לי, אה, בבקשה את הקוד שקיבלת ב-SMS כדי לוודא שזה אתה. נראה שמישהו פרץ לך לחשבון, ואנחנו רוצים לסדר את זה קיבלת הלו, אוי אוי אוי. רגע, אני כבר נותן לך את הקוד"
    private val farOpen = "יוסי מהבנק, אני צריך ש..."
    private val me = "Hello. Oi, oi, oi .Estamos com um detalhe técnico אוקיי, אני רואה את הקוד שקיבלתי ב-SMS, אני אקריא לך אותו רגע שש, שלוש, שתיים, שתיים"
    private val hidden = CallContext.NONE.copy(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.HIDDEN)

    @Before fun setUp() {
        Shield.resetForTests(); assertTrue(Shield.install(rules)); CallScreenState.clear(); DiagStore.reset()
        CallScreenState.clock = { now }
    }
    @After fun tearDown() { CallScreenState.clear(); Shield.resetForTests(); CallScreenState.clock = System::currentTimeMillis; DiagStore.reset() }

    private fun ev(side: Int, id: String, text: String, final: Boolean) = CallScreenState.turn(side, TranscriptEvent.Turn(id, text, final, 0L))
    private fun ui(): JSONObject = JSONObject(CallScreenState.snapshot()).getJSONObject("shield")
    private fun tick(ms: Long) { now += ms; CallScreenState.level(PcmFrames.SIDE_FAR, -60.0) }

    /** partials every 5 words (~1.6 s), never closed */
    private fun speak5(side: Int, id: String, text: String) {
        val w = text.split(" ")
        var i = 0
        while (i < w.size) { i = minOf(w.size, i + 5); now += 1_650; ev(side, id, w.take(i).joinToString(" "), false) }
    }

    private fun judge(score: Int?) = Shield.attachJudge { l ->
        object : Judge {
            override fun onTurn(turn: ShieldTurn, ctx: CallContext) {
                if (score != null) l.onVerdict(JudgeVerdict(score, "safe", "none", emptyList(), emptyList(), emptyList(), ""))
            }
            override fun close() {}
        }
    }

    private fun assertStop(where: String, critical: Boolean = false) {
        val s = ui()
        assertEquals("$where: $s", "stop", s.getString("level"))
        assertTrue("$where: $s", s.getInt("score") >= 75)
        assertTrue("$where: $s", s.getString("categoryHe").isNotBlank())
        assertFalse("$where: $s", s.getString("now").startsWith("לא זוהה"))
        if (critical) { assertTrue("$where critical: $s", s.getBoolean("critical")); assertEquals("$where: $s", 100, s.getInt("score")) }
    }

    private fun call(j: Int?) { judge(j); CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden) }

    @Test fun wholeTurnsJudgeZero() { call(0); ev(1, "f1", far, true); assertStop("far"); ev(0, "m1", me, true); assertStop("me", critical = true) }
    @Test fun wholeTurnsJudgeMissing() { call(null); ev(1, "f1", far, true); assertStop("far"); ev(0, "m1", me, true); assertStop("me", critical = true) }

    @Test fun partialsEvery5WordsJudgeZeroAndTen() {
        for (j in listOf(0, 10)) {
            setUp(); call(j)
            speak5(PcmFrames.SIDE_FAR, "f1", far); assertStop("far partials j=$j")
            speak5(PcmFrames.SIDE_ME, "m1", me); tick(CallScreenState.PEEK_MS); assertStop("my digits partials j=$j", critical = true)
        }
    }

    @Test fun farNeverCommittedThenMyFinalIsCritical() {
        // the far side's ask is never finalised; my FINAL hands off: the far ask is committed first (F2), so
        // me_digits_after_ask sees a committed ask
        call(0)
        ev(PcmFrames.SIDE_FAR, "f0", "שלום", true)          // the far engine DOES send finals (b3 skipped idle commits)
        speak5(PcmFrames.SIDE_FAR, "f1", far)
        ev(PcmFrames.SIDE_ME, "m1", me, true)
        assertStop("my final", critical = true)
        assertEquals("the ask was committed by the hand-off", 1, Shield.commitsByNextItem)
    }

    @Test fun onlyTheOpeningWasCommittedTheRestKeepsGrowing() {
        // shield-lab replay 1: "יוסי מהבנק, אני צריך ש..." committed (hand-off/silence), then the SAME item kept growing:
        // its new words are a continuation, not lost
        call(0)
        ev(PcmFrames.SIDE_FAR, "f1", farOpen, false)
        ev(PcmFrames.SIDE_ME, "m0", "כן?", true)            // my final hands off: f1's opening is committed
        assertEquals(1, Shield.turnsFar)
        speak5(PcmFrames.SIDE_FAR, "f1", far)               // the same item, now the whole ask
        assertStop("far continuation")
        ev(PcmFrames.SIDE_ME, "m1", me, true)
        assertStop("me", critical = true)
        assertEquals("opening + continuation, never the same words twice", 2, Shield.turnsFar)
    }

    @Test fun shieldNumbersAreOnTheLinkWithoutWords() {
        call(0); ev(1, "f1", far, true); ev(0, "m1", me, true)
        val sh = LinkStatus.recent(DiagStore.snapshot()).getJSONObject("shield")
        for (k in listOf("shield_turns_far", "shield_turns_me", "shield_partials_scored", "shield_commits_by_timeout",
                "shield_commits_by_next_item", "shield_score_max", "shield_l0_peak", "shield_judge_verdicts", "shield_judge_last_score"))
            assertTrue(k, sh.has(k))
        assertEquals(100, sh.getInt("shield_l0_peak")); assertEquals(2, sh.getInt("shield_judge_verdicts"))
        assertEquals(0, sh.getInt("shield_judge_last_score")); assertEquals("stop", sh.getString("shield_level"))
        val all = sh.toString()
        for (w in listOf("בנק", "קוד", "SMS", "6322", "שש")) assertFalse(w, all.contains(w))
        sh.keys().forEach { assertTrue(it, Regex("^[A-Za-z0-9_]{1,64}$").matches(it)) }
    }

    @Test fun aVisualizerRunDoesNotHideTheLastCall() {
        DiagStore.vizBegin(1L, call = true); DiagStore.vizEngine("REALTIME"); DiagStore.vizEnd(2L)
        DiagStore.vizBegin(3L)                                // the visualizer
        val r = LinkStatus.recent(DiagStore.snapshot())
        assertEquals("REALTIME", r.getJSONObject("last_call").getString("engine_active"))
        assertEquals(3L, r.getJSONObject("visualizer").getLong("started_at_ms"))
    }

    // ---- b6 (owner AC7B466E): partials reach the judge (throttled), committed turns supersede them; diag counts ----

    @Test fun stillSpokenTextReachesTheJudgeAndIsCountedOnTheLink() {
        val partials = ArrayList<String>(); val turns = ArrayList<String>()
        Shield.attachJudge { _ ->
            object : Judge {
                override fun onTurn(turn: ShieldTurn, ctx: CallContext) { turns += turn.text }
                override fun onPartial(turn: ShieldTurn, ctx: CallContext) { partials += turn.text }
                override val partialsSent: Int get() = partials.size
                override val replacements: Int get() = maxOf(0, partials.size - 1)
                override fun close() {}
            }
        }
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden)
        speak5(PcmFrames.SIDE_FAR, "f1", far)
        assertTrue("the judge heard the ask while it was spoken: $partials", partials.size >= 3)
        assertTrue(partials.last().contains("הקוד שקיבלת"))
        assertTrue("nothing committed yet", turns.isEmpty())
        val sh = LinkStatus.shield()
        assertEquals(partials.size, sh.getInt("shield_judge_partials_sent"))
        assertEquals(partials.size - 1, sh.getInt("shield_judge_replacements"))
        ev(PcmFrames.SIDE_FAR, "f1", far, true)
        assertEquals(listOf(far), turns)
        Shield.end()
        val after = LinkStatus.shield()
        assertEquals("kept after the call", partials.size, after.getInt("shield_judge_partials_sent"))
    }

    @Test fun peeksAreThrottledSoTheJudgeIsNotFlooded() {
        val partials = ArrayList<String>()
        Shield.attachJudge { _ ->
            object : Judge {
                override fun onTurn(turn: ShieldTurn, ctx: CallContext) {}
                override fun onPartial(turn: ShieldTurn, ctx: CallContext) { partials += turn.text }
                override fun close() {}
            }
        }
        CallScreenState.begin(CallScreenState.Kind.CELLULAR, context = hidden)
        val w = far.split(" ")
        for (i in 1..w.size) { now += 100; ev(PcmFrames.SIDE_FAR, "f1", w.take(i).joinToString(" "), false) }   // a word every 100 ms
        val spokenMs = w.size * 100L
        assertTrue("${partials.size} partials in $spokenMs ms", partials.size <= spokenMs / CallScreenState.PEEK_MS + 1)
    }

    @Test fun linkCategoryIsAsciiLabelOnly() {
        assertEquals("bank_impersonation", LinkStatus.shieldLabel("bank_impersonation"))
        assertEquals("OTHER", LinkStatus.shieldLabel("התחזות לבנק"))
        assertEquals("bank", LinkStatus.shieldLabel("bank התחזות"))
        assertEquals("none", LinkStatus.shieldLabel(""))
        assertEquals(32, LinkStatus.shieldLabel("x".repeat(80)).length)
    }
}
