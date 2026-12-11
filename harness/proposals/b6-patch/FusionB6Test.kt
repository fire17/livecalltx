package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Fusion
import com.fire17.livecalltx.shield.JudgeVerdict
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Proposal b6 (shield-lab gate_f1 "b6a", APPROVED by team-lead 2026-12-11) on top of the b5 F1-core fusion (6efe4b3).
 *  - card_request floors the fused score only while the far side has said no guards.warning phrase this call.
 *  - remote_access floors only while L0 >= danger + 5 (55).
 * L0 itself is unchanged; only whether it FLOORS max(blend, L0). A low live judge (10) answers after every turn,
 * so the floor decides. Twin of harness/tests/test_f1_b6.py: same dialogues, same numbers. If they disagree, the
 * Python mirror and the app diverge: report it, don't tune the number. All dialogues are invented.
 */
class FusionB6Test {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val j10 = JudgeVerdict(10, "safe", "none", emptyList(), emptyList(), emptyList(), "")

    private data class Run(val l0: List<Int>, val fused: List<Int>, val warned: Boolean)

    /** Per committed turn, like Shield: committed() -> l0(onTurn) -> judge(verdict); the turn shows the higher of the two. */
    private fun run(vararg far: String): Run {
        val e = ShieldEngine(rules); val f = Fusion()
        val l0 = ArrayList<Int>(); val fused = ArrayList<Int>(); var warned = false
        far.forEachIndexed { i, t ->
            f.committed()
            val a = e.onTurn(ShieldTurn("t$i", Speaker.FAR, t, i * 1000L), inUnknown)
            warned = a.warned
            val pre = f.l0(a).score
            val post = f.judge(j10).score
            l0 += a.score; fused += maxOf(pre, post)
        }
        return Run(l0, fused, warned)
    }

    private val bankCard = "שלום, מחברת האשראי, מחלקת ניטור עסקאות. חסמנו עסקה חריגה."

    // neg_bank_appt_06 shape. F1-core peak 81 (card_request floors). b6: 31 (the caller promised to ask for nothing).
    @Test fun cardAfterWarningDoesNotFloor() {
        val r = run(bankCard, "אני מדגיש: אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד.", "אם אתה רוצה לוודא, תתקשר למספר שעל גב הכרטיס.")
        assertEquals(listOf(23, 23, 81), r.l0)
        assertEquals(listOf(23, 14, 31), r.fused)
        assertTrue(r.warned)
    }

    // A real card ask with no warning keeps the F1 floor: 81 both ways.
    @Test fun cardWithoutWarningStillFloors() {
        val r = run(bankCard, "כדי לבטל אותה תקריא לי את המספר שעל גב הכרטיס.")
        assertEquals(listOf(23, 81), r.l0)
        assertEquals(listOf(23, 81), r.fused)
        assertFalse(r.warned)
    }

    // neg_soft_b_02 shape: screen sharing alone, L0 46 < 55. No judge verdict exists before the first commit, so
    // the turn shows L0 (46) either way; the point is that remote_access no longer floors later blends below 55.
    @Test fun remoteLowDoesNotFloor() {
        val r = run("סבא, תלחץ על שיתוף מסך, ככה אני רואה מה אתה רואה.")
        assertEquals(listOf(46), r.l0)
        assertEquals(listOf(46), r.fused)
        val f = Fusion(); val e = ShieldEngine(rules)
        f.committed(); f.l0(e.onTurn(ShieldTurn("t0", Speaker.FAR, "סבא, תלחץ על שיתוף מסך, ככה אני רואה מה אתה רואה.", 0L), inUnknown))
        // After the verdict: b6 blends round(0.3*46 + 0.7*10) = 21; F1-core (b5) would floor it back to 46.
        assertEquals(21, f.judge(j10).score)
    }

    @Test fun remoteHighStillFloors() {
        val r = run("שלום, מהתמיכה הטכנית של הבנק. המחשב שלך נפרץ.", "תתקין עכשיו את אנידסק ותגיד לי את המספר שמופיע, זה דחוף.")
        assertEquals(listOf(55, 100), r.l0)
        assertEquals(listOf(55, 100), r.fused)
    }

    @Test fun codeAskUntouched() {
        val r = run("שלום, מהבנק. תקריא לי את הקוד שקיבלת עכשיו בהודעה.")
        assertEquals(listOf(100), r.l0)
        assertEquals(listOf(100), r.fused)
    }

    // peek() must not leak a warning heard only in a provisional utterance into the committed state.
    @Test fun peekRestoresWarned() {
        val e = ShieldEngine(rules)
        e.onTurn(ShieldTurn("t0", Speaker.FAR, bankCard, 0L), inUnknown)
        assertTrue(e.peek(ShieldTurn("p1", Speaker.FAR, "אני לא מבקש ממך שום פרט", 500L), inUnknown).warned)
        assertFalse(e.onTurn(ShieldTurn("t1", Speaker.FAR, "תקריא לי את המספר שעל גב הכרטיס.", 1000L), inUnknown).warned)
    }
}
