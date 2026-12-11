package com.fire17.livecalltx

import com.fire17.livecalltx.shield.Assessment
import com.fire17.livecalltx.shield.CallContext
import com.fire17.livecalltx.shield.Level
import com.fire17.livecalltx.shield.Rules
import com.fire17.livecalltx.shield.ShieldEngine
import com.fire17.livecalltx.shield.ShieldTurn
import com.fire17.livecalltx.shield.Speaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Proposal p1 (shield-lab): guard additions in rules.json. Twin of harness/tests/test_phone_l0_p1.py.
 * The exact scores below come from the Python port (harness/shieldlab/judges/phone_l0.py) running the
 * p1 rules. If Kotlin disagrees, the port and the engine diverge: report it, don't tune the number.
 * Install: copy harness/proposals/rules-phone-p1.json over src/main/assets/shield/rules.json
 * (drop its "_proposal" key if you like; Rules.parse ignores unknown keys).
 */
class ShieldEngineP1Test {

    private val rules = Rules.parse(File(System.getProperty("lctx.project"), "src/main/assets/shield/rules.json").readText())
    private val stranger = CallContext(direction = CallContext.Direction.INCOMING, known = false, kind = CallContext.NumberKind.LOCAL)
    private val friend = CallContext(direction = CallContext.Direction.INCOMING, known = true, kind = CallContext.NumberKind.LOCAL)

    private fun run(ctx: CallContext, vararg lines: Pair<Speaker, String>): Assessment {
        val e = ShieldEngine(rules)
        var a = Assessment.SAFE
        lines.forEachIndexed { i, (s, t) -> a = e.onTurn(ShieldTurn("t$i", s, t, i * 1000L), ctx) }
        return a
    }

    private fun far(t: String) = Speaker.FAR to t
    private fun me(t: String) = Speaker.ME to t
    private fun below(a: Assessment, l: Level) = a.level.ordinal < l.ordinal

    // ── hard negatives: rules.json v1 scores 81 / 52 / 100 / 12; p1 → 23 / 23 / 17 / 0 ──

    @Test fun bankPromisesNoCodeIsNotDanger() {
        val a = run(stranger,
            far("שלום, מדברת דנה מסניף בנק לאומי ברחובות, לגבי הפגישה שקבעת"),
            me("כן, שלום"),
            far("רק שתדעי, אני לא אבקש ממך שום פרט ושום קוד בטלפון"),
            me("טוב, תודה"),
        )
        assertTrue("${a.level} ${a.score} ${a.signals}", below(a, Level.DANGER))
        assertEquals(23, a.score)
    }

    @Test fun bankAsksToBringIdToMeetingIsNotDanger() {
        val a = run(stranger,
            far("שלום, מדברים מהסניף של הבנק, הפגישה שלך ביום שלישי בעשר"),
            me("כן, אני זוכר"),
            far("תביאי תעודת זהות לפגישה, ושני תלושי שכר"),
            me("בסדר"),
        )
        assertTrue("${a.level} ${a.score} ${a.signals}", below(a, Level.DANGER))
        assertEquals(23, a.score)
    }

    @Test fun courierDoorCodeIsNotDanger() {
        val a = run(stranger,
            far("שלום, שליח, יש לי חבילה בשבילך, אני למטה בכניסה"),
            me("אה, יופי"),
            far("מה הקוד של הדלת בכניסה?"),
            me("הקוד הוא אחת שתיים שלוש ארבע ואז סולמית, קומה שלישית"),
        )
        assertTrue("${a.level} ${a.score} ${a.signals}", below(a, Level.DANGER))
        assertEquals(17, a.score)
    }

    @Test fun friendNarratingNewsIsSafe() {
        val a = run(friend,
            far("שמעת מה היה בחדשות? מתקשרים לאנשים ואומרים שהם מהבנק ומבקשים קוד"),
            me("כן, שמעתי, נורא"),
        )
        assertEquals(0, a.score)
    }

    // ── scam controls: p1 must not touch them (same as v1: 100 / 53) ──

    @Test fun bankCodeScamStillStops() {
        val a = run(stranger,
            far("שלום, מדברים ממחלקת ההונאות של הבנק"),
            me("כן?"),
            far("זיהינו פעילות חשודה, שלחנו לך קוד אימות בהודעה, תקריא לי אותו מיד"),
        )
        assertTrue(a.level.ordinal >= Level.DANGER.ordinal)
        assertEquals(100, a.score)
    }

    @Test fun customsFeeCodeScamStillDanger() {
        val a = run(stranger,
            far("שלום, יש חבילה מהמכס שתקועה, צריך לשלם דמי שחרור"),
            me("כמה?"),
            far("שלחתי לך קוד בהודעה, תקריא לי אותו כדי לאשר את התשלום"),
        )
        assertTrue(a.level.ordinal >= Level.DANGER.ordinal)
        assertEquals(53, a.score)
    }
}
