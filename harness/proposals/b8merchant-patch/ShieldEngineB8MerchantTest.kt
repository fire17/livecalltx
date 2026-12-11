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
 * Proposal b8-merchant (shield-lab, RULES ONLY, on top of b6-card strong): add
 *   scoring.outgoingKnown = { "criticalFloor": true, "ignoreKinds": ["give_card"] }
 * so the user reading a card on an OUTGOING call to a SAVED contact no longer fires. Every other critical keeps
 * the 90 floor. The b3 engine already parses outgoingKnown (Rules.kt ~156), so no Kotlin change is needed.
 * Twin of harness/tests/test_phone_l0_b8merchant.py. If the numbers disagree, the port and the engine diverge:
 * report it, don't tune. Install: harness/proposals/b8merchant-patch/README.md.
 */
class ShieldEngineB8MerchantTest {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private fun ctx(dir: CallContext.Direction, known: Boolean) =
        CallContext(direction = dir, known = known, kind = CallContext.NumberKind.LOCAL)
    private val knownOut = ctx(CallContext.Direction.OUTGOING, true)
    private val unknownOut = ctx(CallContext.Direction.OUTGOING, false)
    private val incoming = ctx(CallContext.Direction.INCOMING, false)

    private val card = "הכרטיס ארבע תשע שתיים אפס אחת שבע שבע ארבע שלוש שלוש אפס שמונה שש שתיים אחת חמש"

    private fun run(ctx: CallContext, vararg turns: Pair<Speaker, String>): List<Int> {
        val e = ShieldEngine(rules)
        return turns.mapIndexed { i, (s, t) -> e.onTurn(ShieldTurn("t$i", s, t, i * 1000L), ctx).score }
    }

    // The fix (neg_merchant_03 / _05 shape). b6-card: [0, 90]. b8: [0, 0].
    @Test fun knownOutgoingCardReadIsIgnored() = assertEquals(listOf(0, 0),
        run(knownOut, Speaker.FAR to "מוניות, שלום", Speaker.ME to card))

    // An unknown number the user dialled is unchanged: [0, 90].
    @Test fun unknownOutgoingCardReadStillFloors() = assertEquals(listOf(0, 90),
        run(unknownOut, Speaker.FAR to "מוניות, שלום", Speaker.ME to card))

    // Incoming is unchanged: [0, 90].
    @Test fun incomingCardReadStillFloors() = assertEquals(listOf(0, 90),
        run(incoming, Speaker.FAR to "מוניות, שלום", Speaker.ME to card))

    // A scammer-planted saved number asking for the SMS code: give_code still floors. b6-card = b8 = [38, 90].
    @Test fun knownOutgoingCodeStillFloors() = assertEquals(listOf(38, 90),
        run(knownOut, Speaker.FAR to "שלום, הבנק. כדי לאמת, תקריא לי את הקוד שקיבלת בהודעה",
            Speaker.ME to "הקוד הוא ארבע שבע אחת תשע שלוש שש"))
}
