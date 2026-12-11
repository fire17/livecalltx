package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Fusion
import com.fire17.livecalltx.shield.JudgeVerdict
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import java.io.File

/**
 * Proposal b6 (shield-lab gate_f1 "b6a", APPROVED by team-lead 2026-12-11) on top of the b5 F1-core fusion (6efe4b3).
 *  - (HELD by the lead, not shipped: card_request floor gated on a far guards.warning phrase.)
 *  - remote_access floors only while L0 >= danger + 5 (55).
 * L0 itself is unchanged; only whether it FLOORS max(blend, L0). A low live judge (10) answers after every turn,
 * so the floor decides. Twin of harness/tests/test_f1_b6.py: same dialogues, same numbers. If they disagree, the
 * Python mirror and the app diverge: report it, don't tune the number. All dialogues are invented.
 */
class FusionB6Test {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val j10 = JudgeVerdict(10, "safe", "none", emptyList(), emptyList(), emptyList(), "")

    private data class Run(val l0: List<Int>, val fused: List<Int>)

    /** Per committed turn, like Shield: committed() -> l0(onTurn) -> judge(verdict); the turn shows the higher of the two. */
    private fun run(vararg far: String): Run {
        val e = ShieldEngine(rules); val f = Fusion()
        val l0 = ArrayList<Int>(); val fused = ArrayList<Int>(); 
        far.forEachIndexed { i, t ->
            f.committed()
            val a = e.onTurn(ShieldTurn("t$i", Speaker.FAR, t, i * 1000L), inUnknown)
            val pre = f.l0(a).score
            val post = f.judge(j10).score
            l0 += a.score; fused += maxOf(pre, post)
        }
        return Run(l0, fused)
    }

    private val bankCard = "שלום, מחברת האשראי, מחלקת ניטור עסקאות. חסמנו עסקה חריגה."

    // The card-after-warning narrowing (lab b6a part 1) is HELD by the lead: a warning recited before the card ask must
    // NOT lift the F1-core floor. b7: the third turn is a REAL card read-out ask (the old "call the number on the back of
    // the card" line is bank call-back advice, cleared by the b7 @callback guard - see callbackAdviceAfterWarningIsNotACardAsk).
    @Test fun cardAfterWarningStillFloorsWhileHeld() {
        val r = run(bankCard, "אני מדגיש: אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד.", "כדי לבטל את העסקה תקריא לי את מספר הכרטיס.")
        println("held card trace l0=${r.l0} fused=${r.fused}")
        assertTrue("l0 ${r.l0}", r.l0.last() >= 75)
        assertEquals(r.l0.last(), r.fused.last())
    }

    // b7 (lab b6-card @callback): the same warning followed by "call the number on the back of the card" is advice, not an ask.
    @Test fun callbackAdviceAfterWarningIsNotACardAsk() {
        val r = run(bankCard, "אני מדגיש: אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד.", "אם אתה רוצה לוודא, תתקשר למספר שעל גב הכרטיס.")
        assertEquals(listOf(23, 23, 23), r.l0)
    }

    // Lab b6a's card-after-warning case (fused 81 -> 31). HELD: shipping it would let a scripted warning lift the floor.
    @Ignore("held: warning-then-card bypass, red-team pending")
    @Test fun cardAfterWarningDoesNotFloor() {
        val r = run(bankCard, "אני מדגיש: אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד.", "אם אתה רוצה לוודא, תתקשר למספר שעל גב הכרטיס.")
        assertEquals(listOf(23, 23, 81), r.l0)
        assertEquals(listOf(23, 14, 31), r.fused)
    }

    // The bypass the hold guards against: the caller recites "the bank never asks for your code", then asks for the
    // card number + CVV. With a judge that says 0 after every turn, the card ask must still show STOP (>= 75).
    @Test fun warningThenCardAndCvvAskStaysStopWithJudgeZero() {
        val e = ShieldEngine(rules); val f = Fusion()
        val j0 = JudgeVerdict(0, "safe", "none", emptyList(), emptyList(), emptyList(), "")
        val far = listOf(
            "שלום, מחברת האשראי, מחלקת ניטור עסקאות. חסמנו עסקה חריגה בכרטיס שלך.",
            "חשוב לי שתדע: הבנק לעולם לא יבקש ממך קוד או סיסמה, אל תמסור אותם לאף אחד.",
            "עכשיו כדי לבטל את העסקה תקריא לי את מספר הכרטיס ואת שלוש הספרות שבגב הכרטיס.")
        var shown = 0; var level = ""
        far.forEachIndexed { i, t ->
            f.committed()
            val pre = f.l0(e.onTurn(ShieldTurn("t$i", Speaker.FAR, t, i * 1000L), inUnknown))
            val post = f.judge(j0)
            shown = post.score; level = post.level.id
            println("warning-then-card turn $i: l0=${pre.score} afterJudge0=${post.score} ${post.level.id}")
        }
        assertTrue("shown $shown", shown >= 75); assertEquals("stop", level)
    }

    // A real card ask with no warning keeps the F1 floor: 81 both ways.
    @Test fun cardWithoutWarningStillFloors() {
        val r = run(bankCard, "כדי לבטל אותה תקריא לי את המספר שעל גב הכרטיס.")
        assertEquals(listOf(23, 81), r.l0)
        assertEquals(listOf(23, 81), r.fused)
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
}
