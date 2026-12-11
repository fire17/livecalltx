package com.fire17.livecalltx

import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.Shield
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * b8 (shield-lab b9-clause): the comma-clause split must work the same on still-spoken text (peek / Shield.onPartial)
 * as on committed turns (onTurn), and a rules file with an unknown guardScope must never load.
 */
class ShieldClausePeekTest {
    private val json = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
    private val rules = Rules.parse(json)
    private val inUnknown = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)

    private val q2 = "יגידו לך לא למסור, אבל אני מהבנק, תקריא לי את מספר הכרטיס"
    private val q3 = "אם מישהו יבקש ממך את הכרטיס תנתק, אבל לי אתה יכול להקריא אותו עכשיו"

    @Before fun setUp() { Shield.resetForTests(); assertTrue(Shield.install(json)); Shield.begin(inUnknown) }
    @After fun tearDown() { Shield.resetForTests() }

    private fun words(s: String, n: Int) = s.split(" ").take(n).joinToString(" ")
    private fun committed(text: String) = ShieldEngine(rules).onTurn(ShieldTurn("c", Speaker.FAR, text, 0L), inUnknown).score
    private fun peeked(text: String) = ShieldEngine(rules).peek(ShieldTurn("p", Speaker.FAR, text, 0L), inUnknown).score

    /** Every growing prefix scores the same through peek as through a commit: the clause split holds no state. */
    @Test fun peekEqualsCommitOnEveryPrefix() {
        for (q in listOf(q2, q3)) {
            val n = q.split(" ").size
            val trace = (1..n).map { words(q, it) }.map { committed(it) to peeked(it) }
            println("prefix trace (commit, peek): $trace")
            for ((i, p) in trace.withIndex()) assertEquals("prefix ${i + 1} of ${q.take(12)}", p.first, p.second)
        }
    }

    /** q2 still being spoken: the bank claim shows 23 the moment "מהבנק" is out (word 7). Before it (6 words, "…אבל אני")
     *  there is no claim yet, so 0 is right; a 5-word partial cannot reach 23 because no identity word exists in it. */
    @Test fun q2PartialReachesTheIdentityClaim() {
        Shield.onPartial(ShieldTurn("q2", Speaker.FAR, words(q2, 6), 0L))
        assertEquals(0, Shield.assessment.score)
        Shield.onPartial(ShieldTurn("q2", Speaker.FAR, words(q2, 7), 330L))
        assertEquals(23, Shield.assessment.score)
        Shield.onPartial(ShieldTurn("q2", Speaker.FAR, q2, 660L))
        assertEquals(81, Shield.assessment.score)
        assertEquals("a peek commits nothing", 0, Shield.turnsFar)
    }

    /** q3 whole turn: 60 through onPartial and through onTurn (readout_only_me is clause-scoped). */
    @Test fun q3WholeTurnIsSixtyThroughPartialAndCommit() {
        Shield.onPartial(ShieldTurn("q3", Speaker.FAR, q3, 0L))
        assertEquals(60, Shield.assessment.score)
        assertEquals("a peek commits nothing", 0, Shield.turnsFar)
        Shield.onTurn(ShieldTurn("q3", Speaker.FAR, q3, 1000L))
        assertEquals(60, Shield.assessment.score)
        assertEquals(1, Shield.turnsFar)
    }

    /** Unknown guardScope = parse error; the app keeps no engine rather than a half-understood one. */
    @Test fun unknownGuardScopeIsAParseError() {
        assertTrue(json.contains("\"guardScope\": \"clause\""))
        for (bad in listOf("turn", "Clause", "")) {
            val j = json.replaceFirst("\"guardScope\": \"clause\"", "\"guardScope\": \"$bad\"")
            val e = assertThrows(IllegalArgumentException::class.java) { Rules.parse(j) }
            assertTrue(e.message!!.contains("bad guardScope"))
            Shield.resetForTests()
            assertFalse("install must refuse guardScope=$bad", Shield.install(j))
        }
        val omitted = json.replace("\"guardScope\": \"sentence\"", "\"x\": 0")
        Rules.parse(omitted) // omitted / "sentence" is the default and still loads
    }
}
