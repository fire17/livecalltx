package com.fire17.livecalltx

import com.fire17.livecalltx.shield.*
import com.fire17.livecalltx.link.LinkStatus
import com.fire17.livecalltx.diag.DiagStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

/** b12 availability ONLY: runtime health is not a low risk score, a socket open, or an old verdict. Synthetic text. */
class JudgeAvailabilityTest {
    private val rules = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
    private lateinit var listener: Judge.Listener
    private val ctx = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    @Before fun setup() {
        Shield.resetForTests(); assertTrue(Shield.install(rules)); DiagStore.reset()
    }
    @After fun cleanup() { Shield.resetForTests(); DiagStore.reset() }
    private fun start() {
        Shield.attachJudge { l -> listener = l; object : Judge {
            override fun onTurn(turn: ShieldTurn, ctx: CallContext) {}
            override fun close() {}
        } }
        Shield.begin(ctx)
        Shield.onTurn(ShieldTurn("first", Speaker.FAR, "שלום", 0L))
    }
    private fun verdict(score: Int, epoch: Int = 1, current: Boolean = true) =
        JudgeVerdict(score, Level.forScore(score).id, "none", emptyList(), emptyList(), emptyList(), "", epoch, current)
    private fun state(s: JudgeAvailability, epoch: Int = 1) = listener.onState(s, epoch)
    private fun ui() = Shield.json()

    @Test fun disabledLoadingAndAvailableAreDistinct() {
        Shield.begin(ctx)
        assertEquals("disabled", ui().getString("judgeAvailability")); assertFalse(ui().getBoolean("judgeAvailable"))
        start()
        assertEquals("loading", ui().getString("judgeAvailability")); assertFalse(ui().getBoolean("judgeAvailable"))
        state(JudgeAvailability.LOADING)
        assertEquals("loading", ui().getString("judgeAvailability"))
        listener.onVerdict(verdict(10))
        assertEquals("available", ui().getString("judgeAvailability")); assertTrue(ui().getBoolean("judgeAvailable"))
        assertEquals("", ui().getString("judgeWarning"))
    }

    @Test fun giveUpImmediatelyRemovesCachedJudgeWithoutANewTurn() {
        start(); state(JudgeAvailability.LOADING)
        Shield.onTurn(ShieldTurn("bank", Speaker.FAR, "שלום, אני מהבנק", 1L))
        val l0 = Shield.l0Peak
        listener.onVerdict(verdict(90))
        val before = ui().getInt("score"); val peak = Shield.scoreMax; val turns = Shield.turnsFar
        assertTrue("judge contributed: $before vs $l0", before > l0)
        state(JudgeAvailability.GAVE_UP)
        assertEquals("not a fabricated AI zero: the real rule score", l0, ui().getInt("score"))
        assertEquals("rules", ui().getString("source"))
        assertEquals(turns, Shield.turnsFar); assertEquals(l0, Shield.l0Peak); assertEquals(peak, Shield.scoreMax)
        assertEquals("gave_up", ui().getString("judgeAvailability")); assertFalse(ui().getBoolean("judgeAvailable"))
        assertEquals(Shield.DEGRADED_WARNING, ui().getString("judgeWarning"))
    }

    @Test fun giveUpIsTerminalAndOldCallbacksCannotRemoveWarning() {
        start(); state(JudgeAvailability.LOADING); listener.onVerdict(verdict(80))
        state(JudgeAvailability.GAVE_UP)
        val expected = ui().toString()
        listener.onVerdict(verdict(0))
        state(JudgeAvailability.LOADING)
        state(JudgeAvailability.AVAILABLE)
        listener.onVerdict(verdict(5, epoch = 2))
        Shield.onSummary("obsolete", "obsolete")
        assertEquals(expected, ui().toString())
    }

    @Test fun onlyAValidVerdictForTheCurrentEpochClearsReconnectWarning() {
        start(); state(JudgeAvailability.LOADING); listener.onVerdict(verdict(25))
        state(JudgeAvailability.RECONNECTING)
        assertFalse(ui().getBoolean("judgeAvailable"))
        state(JudgeAvailability.LOADING, epoch = 2) // session.updated isn't healthy
        listener.onVerdict(verdict(0, epoch = 1))  // old connection's verdict
        listener.onVerdict(verdict(0, epoch = 2, current = false)) // unknown response / unacknowledged
        assertEquals("loading", ui().getString("judgeAvailability")); assertTrue(ui().getString("judgeWarning").isNotEmpty())
        listener.onVerdict(verdict(10, epoch = 2))
        assertEquals("available", ui().getString("judgeAvailability")); assertEquals("", ui().getString("judgeWarning"))
    }

    @Test fun l0CriticalAndHistoryPeakSurviveTerminalGiveUp() {
        start(); state(JudgeAvailability.LOADING)
        Shield.onTurn(ShieldTurn("ask", Speaker.FAR, "שלום מהבנק, תקריא לי את הקוד שקיבלת בהודעה", 1L))
        Shield.onTurn(ShieldTurn("read", Speaker.ME, "אחת שתיים שלוש ארבע חמש שש", 2L))
        listener.onVerdict(verdict(0))
        assertTrue(ui().getBoolean("critical")); assertEquals(100, ui().getInt("score"))
        val l0 = Shield.l0Peak; val peak = Shield.scoreMax
        state(JudgeAvailability.GAVE_UP)
        assertEquals("stop", ui().getString("level")); assertTrue(ui().getBoolean("critical"))
        assertEquals(100, ui().getInt("score")); assertEquals(l0, Shield.l0Peak); assertEquals(peak, Shield.scoreMax)
    }

    @Test fun unavailableNeverExpiresBecauseATurnOrSnapshotArrived() {
        start(); state(JudgeAvailability.UNAVAILABLE)
        repeat(5) { Shield.onTurn(ShieldTurn("s$it", Speaker.FAR, "שלום", it.toLong())) }
        repeat(10) {
            assertEquals("unavailable", ui().getString("judgeAvailability"))
            assertTrue(ui().getString("judgeWarning").contains("ציון נמוך לא אומר שהשיחה בטוחה"))
        }
    }

    @Test fun currentCallGenerationRejectsThePreviousCallsVerdictAndState() {
        start(); val old = listener
        state(JudgeAvailability.GAVE_UP)
        start(); state(JudgeAvailability.LOADING)
        old.onVerdict(verdict(80)); old.onState(JudgeAvailability.AVAILABLE, 99)
        assertEquals("loading", ui().getString("judgeAvailability"))
        listener.onVerdict(verdict(10))
        assertEquals("available", ui().getString("judgeAvailability"))
    }

    @Test fun runtimeAvailabilityIsLabelOnlyInGenieAndLastCall() {
        start(); state(JudgeAvailability.LOADING); listener.onVerdict(verdict(10))
        DiagStore.vizBegin(call = true)
        state(JudgeAvailability.GAVE_UP)
        val recent = LinkStatus.recent(DiagStore.snapshot())
        for (o in listOf(LinkStatus.shield(), recent.getJSONObject("last_call"))) {
            assertEquals("gave_up", o.getString("shield_judge_availability"))
            assertFalse(o.getBoolean("shield_judge_available"))
            assertTrue(Regex("^[a-z_]+$").matches(o.getString("shield_judge_availability")))
            assertFalse(o.toString().contains("רק כללים")) // warning belongs only on local screen
        }
        Shield.end()
        assertEquals("gave_up", LinkStatus.shield().getString("shield_judge_availability"))
    }

    @Test fun benignExplanationCannotSurviveCriticalRiskOrGiveUp() {
        start(); state(JudgeAvailability.LOADING); listener.onVerdict(verdict(10))
        Shield.onSummary("לא זוהה שום דבר חשוד בינתיים.", "STALE_AI_SUMMARY")
        println("UI_SEQ healthy ${ui()}")
        Shield.onTurn(ShieldTurn("ask", Speaker.FAR, "שלום מהבנק, תקריא לי את הקוד שקיבלת בהודעה", 1L))
        Shield.onTurn(ShieldTurn("read", Speaker.ME, "אחת שתיים שלוש ארבע חמש שש", 2L))
        assertTrue(ui().getBoolean("critical"))
        assertFalse(Shield.now().contains("לא זוהה"))
        assertFalse(Shield.now().contains("שום דבר חשוד"))
        assertEquals("", ui().getString("summary"))
        println("UI_SEQ critical ${ui()}")
        state(JudgeAvailability.GAVE_UP)
        assertTrue(Shield.now().contains("הסבר הבדיקה החכמה אינו זמין"))
        assertFalse(Shield.now().contains("לא זוהה"))
        assertEquals("", ui().getString("summary"))
        assertEquals(100, ui().getInt("score"))
        println("UI_SEQ gave_up ${ui()}")
        Shield.begin(ctx)
        assertEquals("loading", ui().getString("judgeAvailability"))
        assertFalse(Shield.now().contains("לא זוהה")); assertEquals("",ui().getString("summary"))
        assertFalse(ui().getBoolean("critical"))
        println("UI_SEQ next_loading ${ui()}")
    }

    @Test fun offlineUiFixturesComeFromRealShieldJson() {
        start(); println("UI_FIXTURE loading ${ui()}")
        state(JudgeAvailability.LOADING); listener.onVerdict(verdict(10)); println("UI_FIXTURE available ${ui()}")
        state(JudgeAvailability.RECONNECTING); println("UI_FIXTURE reconnecting ${ui()}")
        state(JudgeAvailability.LOADING, epoch = 2); listener.onVerdict(verdict(10, epoch = 2)); println("UI_FIXTURE recovered ${ui()}")
        state(JudgeAvailability.GAVE_UP, epoch = 2); println("UI_FIXTURE gave_up ${ui()}")
        Shield.begin(ctx); // next call still has factory: loading, not healthy
        println("UI_FIXTURE new_call ${ui()}")
    }
}
