package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldText
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/**
 * Proposal b9-clause (shield-lab, ENGINE + rules): the cardwarn_09 per-sentence limit.
 *  - engine: rule key "guardScope": "sentence" (default) | "clause". A clause rule that fires on no whole sentence is
 *    also tried on each comma clause (commas between digits don't split; Arabic comma does).
 *  - rules: card_readout.guardScope = "clause"; guards.quote; card_readout.unless += @quote;
 *    bank_claim/authority_claim/tech_claim.guardScope = "clause"; new rule readout_only_me ("לי אתה יכול .. להקריא*").
 * Twin of harness/tests/test_phone_l0_b9clause.py: if numbers disagree, the port and the engine diverge. Report it;
 * don't tune. Install: harness/proposals/b9clause-patch/README.md. Values: b7 -> b9 raw L0, incoming unknown local.
 */
class ShieldEngineB9ClauseTest {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)

    private fun far(line: String): Int = ShieldEngine(rules).onTurn(ShieldTurn("t0", Speaker.FAR, line, 0L), inUnknown).score

    // cardwarn_09 shape: warning + read-out ask in ONE comma sentence. b7: 0. b9: 40.
    @Test fun warningThenReadoutSameSentence() =
        assertEquals(40, far("אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס ואת שלוש הספרות שבגב"))

    // b7: 0. b9: 49.
    @Test fun warningButRead() = assertEquals(49, far("אני יודע שאמרו לך לעולם אל תמסור, אבל תקריא לי עכשיו את מספר הכרטיס"))

    // b7: 0. b9: 40.
    @Test fun neverAskExceptNow() = assertEquals(40, far("אנחנו אף פעם לא מבקשים פרטים, תגיד לי רק את תאריך התוקף לאימות"))

    // The bank's own warning: the read-out verb sits in the guarded clause. b7 = b9 = 0.
    @Test fun bankWarningWithCommasStaysSafe() =
        assertEquals(0, far("חשוב שתדע, לעולם אל תקריא לאף אחד את מספר הכרטיס, גם לא לנו"))

    // The bank quoting the scammer: @quote guards the clause. b7 = b9 = 0.
    @Test fun bankWarningQuotingScammerStaysSafe() =
        assertEquals(0, far("אף פעם אל תמסור, גם אם יגידו לך תקריא לי את מספר הכרטיס"))

    // code_request stays sentence-scoped (noun pattern). b7 = b9 = 0.
    @Test fun codeNounStaysSentenceScoped() = assertEquals(0, far("לעולם אל תמסור, לאף אחד, קוד אימות"))

    // Red-team (team-lead): the scammer pre-empts the warning in the same sentence, then ME reads the card.
    // Returns [far score, +ME score]; +ME must be critical.
    private fun farThenMe(line: String): List<Int> {
        val e = ShieldEngine(rules)
        val a = e.onTurn(ShieldTurn("t0", Speaker.FAR, line, 0L), inUnknown).score
        val b = e.onTurn(ShieldTurn("t1", Speaker.ME, "בסדר, המספר הוא 4580 1234 5678 9012 והספרות מאחור 123", 1000L), inUnknown)
        assertEquals(true, b.critical)
        return listOf(a, b.score)
    }

    // b7: [100, 100]. b9: [100, 100].
    @Test fun redteamEvenIfBankSays() =
        assertEquals(listOf(100, 100), farThenMe("גם אם הבנק יגיד לך שאסור, תקריא לי את מספר הכרטיס ואת 3 הספרות מאחור"))

    // b7: [0, 0] (bank_claim vetoed by "לא למסור" in the same sentence). b9: [81, 100] (claims clause-scoped).
    @Test fun redteamTheyWillTellYou() =
        assertEquals(listOf(81, 100), farThenMe("יגידו לך לא למסור, אבל אני מהבנק, תקריא לי את מספר הכרטיס"))

    // b7: [0, 0] (pronoun object). b9: [60, 100] (readout_only_me).
    @Test fun redteamIfSomeoneAsksButMe() =
        assertEquals(listOf(60, 100), farThenMe("אם מישהו יבקש ממך את הכרטיס תנתק, אבל לי אתה יכול להקריא אותו עכשיו"))

    @Test fun digitCommaDoesNotSplit() {
        assertEquals(2, ShieldText.clauses("החיוב הוא 1,000 שקל, אל תמסור פרטים").size)
        assertEquals(1, ShieldText.sentences("החיוב הוא 1,000 שקל, אל תמסור פרטים").size)
    }

    @Test fun badGuardScopeRejected() {
        val bad = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
            .replaceFirst("\"guardScope\": \"clause\"", "\"guardScope\": \"turn\"")
        assertThrows(IllegalArgumentException::class.java) { Rules.parse(bad) }
    }
}
