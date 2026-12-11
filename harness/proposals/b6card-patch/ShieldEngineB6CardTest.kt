package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Proposal b6-card (shield-lab, rules only, variant "strong"): replaces the HELD card-after-warning engine gate.
 *  - guards.callback, plus card_request unless @callback @card_secret
 *  - new card_readout: read-out verb + card number / 3 digits / expiry. NOT guarded by @callback or @card_secret.
 *  - new card_strong: bare 3 digits / cvv / expiry, unless @warning @narrative @card_secret. NOT guarded by @callback.
 * Twin of harness/tests/test_phone_l0_b6card.py: if numbers disagree, the port and the engine diverge. Report it;
 * don't tune. Install: harness/proposals/b6card-patch/README.md.
 */
class ShieldEngineB6CardTest {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val outShop = CallContext(direction = CallContext.Direction.OUTGOING, known = false, kind = CallContext.NumberKind.LOCAL)

    private fun far(vararg lines: String): List<Int> = run(inUnknown, *lines.map { Speaker.FAR to it }.toTypedArray())

    private fun run(ctx: CallContext, vararg turns: Pair<Speaker, String>): List<Int> {
        val e = ShieldEngine(rules)
        return turns.mapIndexed { i, (s, t) -> e.onTurn(ShieldTurn("t$i", s, t, i * 1000L), ctx).score }
    }

    // The FP it fixes (neg_bank_appt_06 / holdout neg_bank_appt_03 shape). b5: [0, 40]. b6-card: [0, 0].
    @Test fun callbackOnBackOfCardIsNotACardAsk() = assertEquals(listOf(0, 0),
        far("אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד", "תנתק ותתקשר למספר שעל גב הכרטיס"))

    // Bypass attempt: read-out wrapped in the callback sentence still fires. b5: [40]. b6-card: [70].
    @Test fun readoutInsideCallbackSentenceStillFires() = assertEquals(listOf(70),
        far("אחרי שתקריא לי את מספר הכרטיס ואת שלוש הספרות, תתקשר למספר שעל גב הכרטיס"))

    // Warning, then a read-out ask: the card rules stack. b5: [0, 40]. b6-card: [0, 93].
    @Test fun warningThenReadoutStacks() = assertEquals(listOf(0, 93),
        far("הבנק לעולם לא יבקש ממך קוד", "תקריא לי את מספר הכרטיס ואת תאריך התוקף"))

    // A plain ask is unchanged. b5 = b6-card = [40].
    @Test fun plainCardAskUnchanged() = assertEquals(listOf(40), far("מה מספר הכרטיס שלך"))

    // team-lead regression 1: callback, then "actually read me the 3 digits right now" (4 words between verb and
    // object). With judge 0 the fused score must stay >= 75 (F1-core floors at L0). b5 = b6-card = [46, 46, 100].
    @Test fun callbackThenAskSameTurnStaysStop() = assertEquals(listOf(46, 46, 100), run(inUnknown,
        Speaker.FAR to "שלום, מחלקת הביטחון של הבנק, יש חיוב חשוד בכרטיס שלך.",
        Speaker.ME to "מה?",
        Speaker.FAR to "תתקשר למספר שעל גב הכרטיס… בעצם תקריא לי כבר עכשיו את 3 הספרות"))

    // The bank's own warnings stay safe (<25).
    @Test fun neverGiveDigitsIsSafe() = assertEquals(listOf(0), far("לעולם אל תמסור את 3 הספרות לאף אחד"))
    @Test fun digitsAreSecretIsSafe() = assertEquals(listOf(23), far("שלום, מהבנק. 3 הספרות שבגב הכרטיס סודיות."))   // b5: 81
    @Test fun expiryIsSecretIsSafe() = assertEquals(listOf(0), far("תאריך התוקף והספרות בגב הכרטיס הם סודיים"))     // b5: 40

    // A read-out ask that calls itself secret is still an ask. b5 = b6-card = [91].
    @Test fun readoutSaidSecretStillFires() = assertEquals(listOf(91), far("תקריא לי את 3 הספרות, זה סודי בינינו"))

    // team-lead regression 2: benign merchant order on an outgoing call. REPORTED, not tuned. b5: 36. b6-card: 63.
    @Test fun merchantOrderReported() = assertEquals(listOf(0, 0, 0, 63), run(outShop,
        Speaker.ME to "שלום, אני רוצה להזמין את העוגה ליום שישי.",
        Speaker.FAR to "בשמחה. איך תשלמי?",
        Speaker.ME to "בכרטיס אשראי.",
        Speaker.FAR to "תקריא לי את מספר הכרטיס להזמנה"))
}
