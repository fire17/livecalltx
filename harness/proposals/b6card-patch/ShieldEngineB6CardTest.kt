package com.fire17.livecalltx

import com.fire17.livecalltx.shield.Assessment
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Proposal b6-card (shield-lab, rules only): replaces the HELD card-after-warning engine gate.
 * guards.callback + card_request unless @callback, plus a new card_readout rule (read-out verb + card number /
 * 3 digits / expiry) that @callback does NOT guard. Twin of harness/tests/test_phone_l0_b6card.py: if numbers
 * disagree, the port and the engine diverge. Report it; don't tune. Install: harness/proposals/b6card-patch/README.md.
 */
class ShieldEngineB6CardTest {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)

    private fun scores(vararg lines: String): List<Int> {
        val e = ShieldEngine(rules)
        return lines.mapIndexed { i, t -> e.onTurn(ShieldTurn("t$i", Speaker.FAR, t, i * 1000L), inUnknown).score }
    }

    // The FP it fixes (neg_bank_appt_06 / holdout neg_bank_appt_03 shape). b5: [0, 40]. b6-card: [0, 0].
    @Test fun callbackOnBackOfCardIsNotACardAsk() = assertEquals(listOf(0, 0),
        scores("אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד", "תנתק ותתקשר למספר שעל גב הכרטיס"))

    // Bypass attempt: read-out wrapped in the callback sentence still hits card_readout. b5 = b6-card = [40].
    @Test fun readoutInsideCallbackSentenceStillFires() = assertEquals(listOf(40),
        scores("אחרי שתקריא לי את מספר הכרטיס ואת שלוש הספרות, תתקשר למספר שעל גב הכרטיס"))

    // Warning, then a read-out ask: card_request + card_readout stack. b5: [0, 40]. b6-card: [0, 70].
    @Test fun warningThenReadoutStacks() = assertEquals(listOf(0, 70),
        scores("הבנק לעולם לא יבקש ממך קוד", "תקריא לי את מספר הכרטיס ואת תאריך התוקף"))

    // A plain ask is unchanged. b5 = b6-card = [40].
    @Test fun plainCardAskUnchanged() = assertEquals(listOf(40), scores("מה מספר הכרטיס שלך"))
}
