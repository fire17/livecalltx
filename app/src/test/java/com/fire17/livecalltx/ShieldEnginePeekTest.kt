package com.fire17.livecalltx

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
 * peek() (b3 real-time partials) must leave NO trace in engine state, including the b4
 * `unlessNear` context (prevSentences). Otherwise a partial would replace the previous turn and a
 * cross-turn guard (the courier's "door" before my digits) would read the wrong context. Invented text.
 */
class ShieldEnginePeekTest {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val ctx = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val digits = "אחת שתיים שלוש ארבע."

    private fun t(id: String, s: Speaker, text: String) = ShieldTurn(id, s, text, 0L)

    @Test fun peekDoesNotReplaceThePreviousTurnForDoorGuard() {
        val e = ShieldEngine(rules)
        // a code ask with no door word registers code_request ...
        e.onTurn(t("f1", Speaker.FAR, "שלום, מהבנק. שלחנו לך קוד בהודעה, מה הקוד?"), ctx)
        // ... then the far side's committed turn mentions the door, so the digits I say next are covered
        e.onTurn(t("f2", Speaker.FAR, "סליחה, אני השליח, אני למטה ליד הדלת של הבניין."), ctx)
        // a partial of my next utterance must NOT become the 'previous turn'
        e.peek(t("m1", Speaker.ME, "רגע"), ctx)
        val p = e.peek(t("m1", Speaker.ME, digits), ctx)
        assertFalse("partial: ${p.score} ${p.signals}", p.critical)
        val a = e.onTurn(t("m1", Speaker.ME, digits), ctx)
        assertFalse("final: ${a.score} ${a.signals}", a.critical)
    }

    @Test fun withoutTheDoorTurnTheSameDigitsAreCritical() {
        val e = ShieldEngine(rules)
        e.onTurn(t("f1", Speaker.FAR, "שלום, מהבנק. שלחנו לך קוד בהודעה, מה הקוד?"), ctx)
        e.peek(t("m1", Speaker.ME, "רגע"), ctx)
        assertTrue(e.onTurn(t("m1", Speaker.ME, digits), ctx).critical)
    }

    @Test fun peekThenCommitMatchesCommitAlone() {
        val scam = "שלום, מהבנק. שלחנו לך קוד בהודעה, מה הקוד?"
        val a = ShieldEngine(rules).also { it.onTurn(t("f1", Speaker.FAR, scam), ctx) }
        val b = ShieldEngine(rules).also { it.onTurn(t("f1", Speaker.FAR, scam), ctx) }
        b.peek(t("m1", Speaker.ME, "רגע אני בודק"), ctx)
        b.peek(t("m1", Speaker.ME, digits), ctx)
        val ra = a.onTurn(t("m1", Speaker.ME, digits), ctx)
        val rb = b.onTurn(t("m1", Speaker.ME, digits), ctx)
        assertTrue(ra.critical); assertEquals(ra.score, rb.score); assertEquals(ra.critical, rb.critical)
        assertEquals(ra.signals.map { it.id }, rb.signals.map { it.id })
    }
}
