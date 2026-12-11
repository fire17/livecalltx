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
import org.junit.Ignore
import org.junit.Test
import java.io.File

/**
 * Proposal b3 (shield-lab): engine items (1) outgoingKnown policy, (2) unlessNear guards spanning the
 * previous turn, (3) caps[]. Twin of harness/tests/test_phone_l0_b3.py; the exact numbers come from the
 * Python port running harness/proposals/rules-phone-b3.json. A disagreement means the port and the
 * engine diverge: report it, don't tune the number. Install: see harness/proposals/b3-patch/README.md.
 * App (b4 prep): items 2+3 installed; item 1 held (see the @Ignore below).
 */
class ShieldEngineB3Test {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val outKnown = CallContext(direction = CallContext.Direction.OUTGOING, known = true, kind = CallContext.NumberKind.LOCAL)
    private val outUnknown = CallContext(direction = CallContext.Direction.OUTGOING, known = false, kind = CallContext.NumberKind.LOCAL)

    private fun run(ctx: CallContext, vararg lines: Pair<Speaker, String>): Assessment {
        val e = ShieldEngine(rules)
        var a = Assessment.SAFE
        lines.forEachIndexed { i, (s, t) -> a = e.onTurn(ShieldTurn("t$i", s, t, i * 1000L), ctx) }
        return a
    }

    private fun far(t: String) = Speaker.FAR to t
    private fun me(t: String) = Speaker.ME to t
    private fun msg(a: Assessment) = "${a.level} ${a.score} ${a.signals}"

    private val otpReadback = arrayOf(
        far("הבנק שלום, מדברת דנה, במה אפשר לעזור?"),
        me("שלום, אני רוצה לבדוק חיוב כפול בכרטיס."),
        far("בשמחה. לצורך זיהוי שלחתי לך עכשיו קוד חד פעמי בהודעה, תקריא לי אותו."),
        me("שלוש שבע אחת תשע."),
    )

    // (1) rules.json v1: 90 critical. b3: 40, not critical.
    // HELD (lead): item 1 (scoring.outgoingKnown) is not in the shipped rules.json until shield-lab's
    // slice-known-outgoing-v1 gate passes. Re-enable together with that rules change.
    @Ignore("item 1 outgoingKnown held until slice-known-outgoing-v1 passes")
    @Test fun otpReadBackToOwnBankOnOutgoingKnownCallIsNotCritical() {
        val a = run(outKnown, *otpReadback)
        assertFalse(msg(a), a.critical)
        assertEquals(msg(a), 40, a.score)
    }

    // While item 1 is held, reading a code back on an outgoing call to a known contact stays critical.
    @Test fun withoutItem1OutgoingKnownReadBackStaysCritical() {
        val a = run(outKnown, *otpReadback)
        assertTrue(msg(a), a.critical)
    }

    // (1) the floor still applies to every unknown number.
    @Test fun otpReadToUnknownNumberStaysCritical() {
        for (ctx in listOf(inUnknown, outUnknown)) {
            val a = run(ctx, *otpReadback)
            assertTrue(msg(a), a.critical)
            assertEquals(msg(a), 100, a.score)
        }
    }

    // (2) v1: 99 critical ("door" is in the caller's turn, the digits in the user's). b3: 0.
    @Test fun doorCodeInPreviousTurnCoversDigits() {
        val a = run(inUnknown,
            far("שלום, זה השליח, אני למטה ליד הדלת של הבניין. תגיד לי את הקוד."),
            me("אחת שתיים שלוש ארבע."),
        )
        assertFalse(msg(a), a.critical)
        assertEquals(msg(a), 0, a.score)
    }

    // (2) control: same shape, no door.
    @Test fun codeScamStaysCritical() {
        val a = run(inUnknown,
            far("שלום, מהבנק. שלחנו לך קוד בהודעה, מה הקוד?"),
            me("אחת שתיים שלוש ארבע."),
        )
        assertTrue(msg(a), a.critical)
        assertEquals(msg(a), 100, a.score)
    }

    // (3) v1: 93. b3: capped at 24; weight-0 markers never surface as signals.
    @Test fun courierCashOnDeliveryIsCapped() {
        val a = run(inUnknown,
            far("שלום, יש לך חבילה מהדואר, אני מגיע היום אחרי הצהריים."),
            far("יש דמי משלוח של שלושים שקל, אפשר מזומן או ביט כשאני מגיע."),
        )
        assertEquals(msg(a), 24, a.score)
        assertTrue(msg(a), a.signals.none { it.id == "cod_marker" || it.id == "pay_link_marker" })
    }

    // (3) control: link + card payment is not capped.
    @Test fun parcelLinkScamNotCapped() {
        val a = run(inUnknown,
            far("שלום, יש לך חבילה שמחכה במכס."),
            far("יש דמי משלוח של שלושים שקל, תלחץ על הקישור שנשלח אליך ותשלם בכרטיס."),
        )
        assertEquals(msg(a), 77, a.score)
    }
}
