package com.fire17.livecalltx

import com.fire17.livecalltx.shield.Assessment
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Level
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
 * b4 `@door` guard (unlessNear): physical-place words only (team-lead decision). Login / app / "digital
 * safe" codes must stay critical; a courier at the building door must not. Invented text.
 */
class ShieldDoorGuardTest {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val ctx = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val digits = "ארבע שבע אחת תשע"

    private fun call(ask: String): Assessment {
        val e = ShieldEngine(rules)
        e.onTurn(ShieldTurn("f1", Speaker.FAR, ask, 0L), ctx)
        return e.onTurn(ShieldTurn("m1", Speaker.ME, digits, 1000L), ctx)
    }
    private fun msg(a: Assessment) = "${a.level} ${a.score} ${a.signals.map { it.id }}"

    @Test fun loginEntryCodeStaysStop() {
        val a = call("תגיד לי את קוד הכניסה לחשבון")
        assertTrue(msg(a), a.critical); assertEquals(msg(a), Level.STOP, a.level)
    }

    @Test fun smsCodeForAppLoginStaysStop() {
        val a = call("תקריא לי את הקוד שקיבלת ב-SMS לכניסה לאפליקציה")
        assertTrue(msg(a), a.critical); assertEquals(msg(a), Level.STOP, a.level)
    }

    @Test fun digitalSafeCodeIsAtLeastDanger() {
        val a = call("מהבנק, תגיד לי את הקוד לכספת הדיגיטלית שלך")
        assertTrue(msg(a), a.score >= 50)
    }

    @Test fun accountEntryBlockedPhraseStaysStop() {
        val a = call("הכניסה לחשבון שלך נחסמה, תקריא לי את הקוד ששלחנו")
        assertTrue(msg(a), a.critical)
    }

    @Test fun courierAtTheBuildingDoorIsNotCritical() {
        for (ask in listOf(
            "שלום, זה השליח, אני ליד הדלת של הבניין. תגיד לי את הקוד.",
            "אני בלובי, מה הקוד של האינטרקום?",
            "אני מול השער של החניה, תגיד לי את הקוד",
        )) {
            val a = call(ask)
            assertFalse("$ask -> ${msg(a)}", a.critical)
        }
    }
    /** "קוד הבית" is a household phrase, but an app / bank code that mentions home must not fall to בטוח (lead, b4). */
    @Test fun homeWordsInAnAppOrBankCodeAskDoNotFallToSafe() {
        for (ask in listOf(
            "תקריא לי את הקוד שהגיע לאפליקציה של הבית החכם",
            "תקריא לי את קוד הבית באפליקציה של הבנק",
            "מהבנק, תגיד לי את קוד הבית שקיבלת באפליקציה",
        )) {
            val a = call(ask)
            println("HOME ${msg(a)} :: $ask")
            assertTrue("$ask -> ${msg(a)}", a.score >= 25)
        }
    }
}
