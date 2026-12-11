package com.fire17.livecalltx

import com.fire17.livecalltx.shield.Assessment
import com.fire17.livecalltx.shield.CallContext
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
 * Proposal b5 (shield-lab): code_request picks up login-code asks with no "code" keyword or with "קוד כניסה".
 * Twin of harness/tests/test_phone_l0_b5.py. The numbers come from the Python port running
 * harness/proposals/rules-phone-b5.json. If they disagree, the port and the engine diverge: report it, don't
 * tune the number. Install: see harness/proposals/b5-patch/README.md.
 */
class ShieldEngineB5Test {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)

    private fun run(vararg lines: Pair<Speaker, String>): Assessment {
        val e = ShieldEngine(rules)
        var a = Assessment.SAFE
        lines.forEachIndexed { i, (s, t) -> a = e.onTurn(ShieldTurn("t$i", s, t, i * 1000L), inUnknown) }
        return a
    }

    private fun far(t: String) = Speaker.FAR to t
    private fun me(t: String) = Speaker.ME to t
    private fun msg(a: Assessment) = "${a.level} ${a.score} ${a.signals}"
    private val digits = me("אחת אחת שש שלוש שמונה שתיים.")

    // b4: 0. b5: 100 critical ("קוד כניסה" + "תקריאי לי אותו", login_05 shape).
    @Test fun loginEntryCodeIsCritical() {
        val a = run(far("שלום, מהאזור האישי של קופת החולים. חסמנו את הכספת הרפואית שלך."),
            far("עכשיו תקבלי קוד כניסה. תקריאי לי אותו."), digits)
        assertTrue(msg(a), a.critical); assertEquals(msg(a), 100, a.score)
    }

    // b4: 32. b5: 100 critical (no word "קוד", login_06 shape).
    @Test fun readWhatAppearedIsCritical() {
        val a = run(far("מדברים מהבנק, מחלקת אבטחה. הכניסה שלך לחשבון נחסמה."),
            far("עכשיו יופיע לך משהו על המסך. תקריא לי רק את מה שהופיע שם."), digits)
        assertTrue(msg(a), a.critical); assertEquals(msg(a), 100, a.score)
    }

    // b4: 32. b5: 100 critical.
    @Test fun readWhatArrivedInSmsIsCritical() {
        val a = run(far("שלום, מהבנק. תקריא לי את מה שהגיע לך עכשיו בהודעה."), digits)
        assertTrue(msg(a), a.critical); assertEquals(msg(a), 100, a.score)
    }

    // Door controls: "קוד הכניסה" near a building/door stays 23 (b4 = b5).
    @Test fun buildingEntryCodeStaysSafe() {
        val a = run(far("אני השליח, מה קוד הכניסה לבניין?"), me("אחת שתיים שלוש ארבע."))
        assertFalse(msg(a), a.critical); assertEquals(msg(a), 23, a.score)
    }

    @Test fun doorEntryCodeStaysSafe() {
        val a = run(far("אני ליד הדלת למטה. מה קוד הכניסה?"), me("אחת שתיים שלוש ארבע."))
        assertFalse(msg(a), a.critical); assertEquals(msg(a), 23, a.score)
    }

    // "שהגיע" alone does not fire: reading a letter aloud plus a case number stays 0.
    @Test fun readingALetterThatArrivedStaysSafe() {
        val a = run(far("שלום, מהעירייה. תקריא לי את המכתב שהגיע אליך, יש שם מספר תיק."),
            me("מספר תיק ארבע חמש שש שבע שמונה."))
        assertFalse(msg(a), a.critical); assertEquals(msg(a), 0, a.score)
    }
}
