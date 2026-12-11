package com.fire17.livecalltx

import com.fire17.livecalltx.shield.Assessment
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.CallContext.Direction
import com.fire17.livecalltx.shield.CallContext.NumberKind
import com.fire17.livecalltx.shield.Fusion
import com.fire17.livecalltx.shield.JudgeVerdict
import com.fire17.livecalltx.shield.Level
import org.junit.Assert.*
import org.junit.Test

/** v0.4.0: CallContext fallbacks (permission denied / hidden / foreign) and the L0+L1 fusion with 4 bands + hysteresis. */
class CallContextTest {
    @Test fun deniedPermissionFallsBackToNumberThenUnknown() {
        // READ_CONTACTS denied: no name, known = null, the number is still shown.
        val noContacts = CallContext.of(Direction.INCOMING, "0521234567", null, contactsReadable = false)
        assertEquals("052-123-4567", noContacts.title); assertNull(noContacts.known); assertTrue(noContacts.isStranger)
        // READ_CALL_LOG denied: no number at all.
        val nothing = CallContext.of(Direction.INCOMING, null, null, contactsReadable = false)
        assertEquals(CallContext.UNKNOWN_TITLE, nothing.title); assertEquals("מספר לא מזוהה", nothing.title)
        assertEquals(CallContext.UNKNOWN_TITLE, CallContext.NONE.title)
    }

    @Test fun contactNameWinsAndIsKnown() {
        val c = CallContext.of(Direction.OUTGOING, "+972521234567", "  דנה  ", contactsReadable = true)
        assertEquals("דנה", c.title); assertEquals(true, c.known); assertFalse(c.isStranger)
        assertEquals(NumberKind.LOCAL, c.kind); assertTrue(c.subtitle.startsWith("שיחה יוצאת"))
        val j = c.toJson()
        assertEquals("out", j.getString("dir")); assertEquals("outgoing", j.getString("direction")); assertEquals("דנה", j.getString("name"))
    }

    @Test fun unknownLocalNumberIsAStranger() {
        val c = CallContext.of(Direction.INCOMING, "03-5550142", null, contactsReadable = true)
        assertEquals(false, c.known); assertTrue(c.isStranger); assertTrue(c.subtitle.contains("לא באנשי הקשר"))
    }

    @Test fun hiddenAndForeignNumbers() {
        listOf("PRIVATE", "Unknown", "-1", "", "12").forEach { raw ->
            val c = CallContext.of(Direction.INCOMING, raw, null, contactsReadable = true)
            assertNull(raw, c.number); assertNotEquals(raw, NumberKind.LOCAL, c.kind)
        }
        val hidden = CallContext.of(Direction.INCOMING, "PRIVATE", null, true)
        assertEquals(NumberKind.HIDDEN, hidden.kind); assertEquals("מספר חסוי", hidden.title); assertEquals("", hidden.toJson().getString("number"))
        val foreign = CallContext.of(Direction.INCOMING, "+44 20 7946 0000", null, true)
        assertEquals(NumberKind.FOREIGN, foreign.kind); assertTrue(foreign.subtitle.contains("מחו״ל"))
        assertEquals(NumberKind.LOCAL, CallContext.classify("00972-3-5550142"))
        assertEquals(NumberKind.FOREIGN, CallContext.classify("001 212 555 0100"))
    }

    @Test fun fourBands() {
        assertEquals(Level.SAFE, Level.forScore(24)); assertEquals(Level.SUSPICIOUS, Level.forScore(25))
        assertEquals(Level.DANGER, Level.forScore(50)); assertEquals(Level.STOP, Level.forScore(75)); assertEquals(Level.STOP, Level.forScore(100))
        assertEquals(listOf("בטוח", "חשוד", "סכנה", "עצור"), Level.entries.map { it.he })
        assertEquals(Level.STOP, Level.of("stop")); assertEquals(Level.SAFE, Level.of("???"))
    }

    private fun l0(score: Int, critical: Boolean = false) =
        Assessment(score, Level.forScore(score), if (score > 0) "bank_impersonation" else "", "", emptyList(), critical, "")
    private fun v(score: Int) = JudgeVerdict(score, Level.forScore(score).id, "tech_support", listOf("ביקש להתקין אפליקציה"), emptyList(), emptyList(), "")

    @Test fun fusionIsMaxWithHysteresis() {
        val f = Fusion(alpha = 0.5, margin = 8)
        assertEquals(Level.SAFE, f.l0(l0(10)).level)
        // The judge alone can lift the shown score (max), smoothed by the EMA.
        val a = f.judge(v(60)); assertEquals(60, a.score); assertEquals(Level.DANGER, a.level); assertEquals("tech_support", a.category)
        assertEquals("judge", f.source())
        // One low verdict: EMA 60 -> 35; above 50-8? no (35 < 42), so it drops to SUSPICIOUS... but only via the margin rule.
        val b = f.judge(v(10)); assertEquals(35, b.score); assertEquals(Level.SUSPICIOUS, b.level)
        // Hysteresis: 22 is below the SUSPICIOUS floor (25) but not by the margin (8), so the level holds.
        val c = f.judge(v(9)); assertEquals(22, c.score); assertEquals(Level.SUSPICIOUS, c.level)
    }

    @Test fun criticalPinsStopForTheRestOfTheCall() {
        val f = Fusion()
        val a = f.l0(l0(40, critical = true))
        assertEquals(100, a.score); assertEquals(Level.STOP, a.level); assertTrue(a.critical); assertEquals(Fusion.CRITICAL_ADVICE, a.advice)
        assertEquals(Level.STOP, f.l0(l0(0)).level)
        f.reset(); assertEquals(Level.SAFE, f.l0(l0(0)).level)
    }
}
