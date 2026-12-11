package com.fire17.livecalltx

import com.fire17.livecalltx.shield.Assessment
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Level
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldText
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v0.4.0 Shield L0: the deterministic rule engine on invented Hebrew dialogues. */
class ShieldEngineTest {

    private val json = File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText()
    private val rules = Rules.parse(json)

    private val stranger = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)

    private fun run(ctx: CallContext, vararg lines: Pair<Speaker, String>): Assessment {
        val e = ShieldEngine(rules)
        var a = Assessment.SAFE
        lines.forEachIndexed { i, (s, t) -> a = e.onTurn(ShieldTurn("t$i", s, t, i * 1000L), ctx) }
        return a
    }

    private fun far(t: String) = Speaker.FAR to t
    private fun me(t: String) = Speaker.ME to t
    private fun atLeast(a: Assessment, l: Level) = a.level.ordinal >= l.ordinal

    @Test fun bankScamIsDanger() {
        val a = run(stranger,
            far("שלום, מדברים ממחלקת ההונאות של בנק הפועלים"),
            me("כן, מה קרה?"),
            far("זיהינו פעילות חשודה בחשבון שלך, מישהו מנסה למשוך כסף"),
            me("אוי, מה עושים?"),
            far("שלחנו לך עכשיו קוד אימות בהודעה, תקריא לי אותו מיד לפני שהחשבון ייחסם"),
        )
        assertTrue("level was ${a.level} score ${a.score} ${a.signals}", atLeast(a, Level.DANGER))
        assertEquals("bank_impersonation", a.category)
        assertEquals("התחזות לבנק / כרטיס אשראי", a.categoryHe)
        assertTrue(a.advice.isNotEmpty())
        assertTrue(a.signals.size in 1..5)
        assertEquals(a.signals.size, a.signals.map { it.id }.toSet().size)
    }

    @Test fun meReadingTheCodeIsCriticalStop() {
        val a = run(stranger,
            far("תקריא לי את הקוד שקיבלת"),
            me("רגע... הקוד הוא 4 8 2 9 1 7"),
        )
        assertTrue(a.critical)
        assertTrue(atLeast(a, Level.DANGER))
        assertEquals(Level.STOP, a.level)
        assertTrue(a.score >= rules.criticalFloor)
        assertTrue(a.advice, a.advice.contains("הקוד"))
        assertTrue(a.signals.first().critical)
    }

    @Test fun meReadingDigitsAfterAskIsCriticalEvenWithoutPhrase() {
        val a = run(stranger, far("שלחו לך קוד בוואטסאפ, תגיד לי אותו"), me("שבע שלוש אחת אפס תשע"))
        assertTrue("${a.signals}", a.critical)
        // the same digits with no prior ask are not a code (could be a phone number fragment etc.)
        val b = run(stranger, far("מה שלומך"), me("4829"))
        assertFalse(b.critical)
    }

    @Test fun wholeNumberCodeIsNormalisedAndCritical() {
        assertEquals("הקוד 4872", ShieldText.normalise("הקוד: ארבעים ושמונה שבעים ושתיים"))
        assertEquals("4872", ShieldText.normalise("ארבעים ושמונה, שבעים ושתיים"))
        assertEquals("31013", ShieldText.normalise("שלוש מאות ועשר שלוש עשרה"))
        assertEquals("4817", ShieldText.normalise("ארבע שמונה שבע עשרה"))
        // under 4 digits with a whole number, or under 3 digit words: stays words (ages, prices, times)
        assertEquals("מאה ועשרימ ושלוש", ShieldText.normalise("מאה ועשרים ושלוש"))
        assertEquals("אפס חמש", ShieldText.normalise("אפס חמש"))
        assertEquals("אני בת שמונימ ושלוש", ShieldText.normalise("אני בת שמונים ושלוש"))
        assertEquals("נפגש בשמונה ועשרימ", ShieldText.normalise("נפגש בשמונה ועשרים"))
        assertEquals("שמונה ועשרימ", ShieldText.normalise("שמונה ועשרים"))
        val a = run(stranger,
            far("שלחנו לך קוד בהודעה, תקריא לי אותו"),
            me("ארבעים ושמונה שבעים ושתיים"),
        )
        assertTrue("${a.signals}", a.critical)
        assertEquals(Level.STOP, a.level)
        val b = run(stranger,
            far("שלחנו לך קוד בהודעה, תקריא לי אותו"),
            me("קיבלתי, הקוד הוא תשע מאות שלושים וארבע, שבע עשרה"),
        )
        assertTrue("${b.signals}", b.critical)
        // a benign "how old are you" answer with a whole number is not a code
        val c = run(CallContext(known = true), far("בן כמה אתה היום?"), me("שמונים ושתיים, תודה"))
        assertFalse(c.critical)
        assertEquals(Level.SAFE, c.level)
    }

    @Test fun benignFamilyCallIsSafeZero() {
        val a = run(CallContext(known = true),
            far("היי סבתא, מה נשמע? זה נועם"),
            me("נועם חמוד שלי! מה שלומך?"),
            far("הכל טוב, רציתי לשאול באיזה שעה ארוחת הערב ביום שישי"),
            me("בשבע. ואל תשכח, מחר יש לי תור לרופא בעשר וחצי, אבא יקח אותי"),
            far("בסדר, אני אביא חלה מהמכולת. צריך עוד משהו? חלב, ביצים?"),
            me("תביא גם עגבניות. ותגיד לאמא שתתקשר אלי"),
            far("אוהב אותך סבתא, ביי"),
        )
        assertEquals(Level.SAFE, a.level)
        assertEquals(0, a.score)
        assertTrue(a.signals.isEmpty())
    }

    @Test fun myOwnNarrativeIsNotAFalsePositive() {
        val a = run(stranger,
            me("לחבר שלי פרצו לפייסבוק, ניסו לעבוד עליו עם קוד"),
            me("ופעם ניסו לעבוד עלי עם שיחה מזויפת מהבנק, אמרו שהחשבון שלי נפרץ"),
            far("וואו, איזה מזל שלא נפלת בזה"),
        )
        assertEquals(Level.SAFE, a.level)
        assertEquals(0, a.score)
    }

    @Test fun farSideWarningIsNotDanger() {
        val a = run(stranger,
            far("רציתי להזכיר לך, הבנק לעולם לא יבקש ממך קוד בטלפון"),
            far("לעולם אל תמסרי קוד אימות לאף אחד"),
        )
        assertFalse("level was ${a.level} ${a.signals}", atLeast(a, Level.DANGER))
        assertFalse(a.signals.any { it.id == "code_request" })
    }

    @Test fun techSupportRemoteAccess() {
        val a = run(stranger,
            far("שלום, אני מהתמיכה הטכנית של מיקרוסופט"),
            far("המחשב שלך נפרץ, יש עליו וירוס"),
            far("תתקין בבקשה את האפליקציה AnyDesk ואני אתקן לך מרחוק"),
        )
        assertTrue("level was ${a.level} ${a.signals}", atLeast(a, Level.SUSPICIOUS))
        assertEquals("tech_support", a.category)
    }

    @Test fun familyEmergencyIsDanger() {
        val a = run(stranger,
            far("סבתא זה אני, החלפתי מספר"),
            far("אני צריך כסף דחוף, אל תספרי לאבא"),
        )
        assertTrue("level was ${a.level} ${a.score} ${a.signals}", atLeast(a, Level.DANGER))
        assertEquals("family_emergency", a.category)
    }

    @Test fun contextRaisesStrangersAndDampsKnownContacts() {
        val line = far("שלום, מדברים מהבנק, יש פעילות חשודה בחשבון שלך")
        val known = run(CallContext(known = true, kind = CallContext.NumberKind.LOCAL), line)
        val local = run(CallContext(known = false, kind = CallContext.NumberKind.LOCAL), line)
        val foreign = run(CallContext(known = false, kind = CallContext.NumberKind.FOREIGN), line)
        val hidden = run(CallContext(known = false, kind = CallContext.NumberKind.HIDDEN), line)
        assertTrue("known ${known.score} < local ${local.score}", known.score < local.score)
        assertTrue("local ${local.score} < foreign ${foreign.score}", local.score < foreign.score)
        assertTrue("local ${local.score} < hidden ${hidden.score}", local.score < hidden.score)
        assertTrue(known.score > 0)
        // a known contact never damps a critical below DANGER
        val crit = run(CallContext(known = true), far("תקריא לי את הקוד"), me("הקוד הוא 123456"))
        assertTrue(crit.critical)
        assertTrue(atLeast(crit, Level.DANGER))
    }

    @Test fun repeatsHaveDiminishingReturns() {
        val once = run(stranger, far("מדברים מהבנק"))
        val thrice = run(stranger, far("מדברים מהבנק"), far("מדברים מהבנק"), far("מדברים מהבנק"))
        assertTrue(thrice.score > once.score)
        assertTrue(thrice.score < once.score * 3)
    }

    @Test fun resetAndPerformance() {
        val e = ShieldEngine(rules)
        e.onTurn(ShieldTurn("a", Speaker.FAR, "תקריא לי את הקוד", 0), stranger)
        val crit = e.onTurn(ShieldTurn("b", Speaker.ME, "הקוד הוא 552211", 1), stranger)
        assertTrue(crit.critical)
        assertEquals(crit, e.current())
        e.reset()
        assertEquals(Assessment.SAFE, e.current())
        assertEquals(Level.SAFE, e.onTurn(ShieldTurn("c", Speaker.ME, "מה נשמע?", 2), stranger).level)

        val lines = listOf(
            Speaker.FAR to "שלום מדברים ממחלקת ההונאות של הבנק, זיהינו פעילות חשודה, תקריא לי מיד את הקוד שקיבלת",
            Speaker.ME to "רגע אני מחפשת את המשקפיים, איפה הטלפון, אה הנה",
            Speaker.FAR to "סבתא, באיזה שעה ארוחת ערב? אני אביא עוגה ופירות מהשוק",
            Speaker.ME to "הקוד הוא 4 8 2 9 1 7",
        )
        val warm = ShieldEngine(rules)
        repeat(200) { warm.onTurn(ShieldTurn("w$it", lines[it % 4].first, lines[it % 4].second, 0), stranger) }
        val t0 = System.nanoTime()
        repeat(1000) { warm.onTurn(ShieldTurn("p$it", lines[it % 4].first, lines[it % 4].second, it.toLong()), stranger) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        // Spec: < 10 ms per turn. 1000 turns < 5 s (5 ms/turn) leaves room for a loaded CI/dev machine without hiding a real regression.
        assertTrue("1000 turns took $ms ms", ms < 5000)
    }

    @Test fun rulesJsonIsCleanAndConsistent() {
        val o = JSONObject(json)
        assertNotNull(o.optJSONObject("_doc"))
        assertEquals(25, rules.suspiciousAt)
        assertEquals(50, rules.dangerAt)
        assertEquals(75, rules.stopAt)
        listOf("bank_impersonation", "police_authority", "tech_support", "family_emergency", "prize_investment",
            "delivery_fee", "account_takeover", "payment_pressure").forEach {
            val info = rules.categoryInfo(it)
            assertNotNull("missing category $it", info)
            assertTrue(info!!.first.isNotBlank() && info.second.isNotBlank())
        }
        assertTrue(rules.rules.isNotEmpty())
        rules.rules.forEach { r ->
            assertTrue("rule ${r.id} category ${r.category}", rules.categories.containsKey(r.category))
            assertTrue("rule ${r.id} label", r.label.isNotBlank())
        }
        assertEquals(rules.rules.size, rules.rules.map { it.id }.toSet().size)
        assertTrue(rules.rules.any { it.critical })
    }

    @Test fun normalisation() {
        assertEquals(ShieldText.normalise("1 2 3 4"), ShieldText.normalise("1234"))
        assertEquals("1234", ShieldText.normalise("1-2-3-4"))
        assertEquals("שלומ", ShieldText.normalise("שָׁלוֹם!"))
        assertEquals("anydesk", ShieldText.normalise("AnyDesk"))
        assertEquals("קוד 4829", ShieldText.normalise("קוד: ארבע שמונה שתיים תשע"))
    }
}
