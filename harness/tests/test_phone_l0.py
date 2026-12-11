"""Parity: the Python L0 port must pass the same invented dialogues as app/src/test/.../ShieldEngineTest.kt."""
import pytest

from shieldlab import RULES_JSON
from shieldlab.judges import phone_l0 as P

pytestmark = pytest.mark.skipif(not RULES_JSON.exists(), reason="shield-app rules.json not present")

STRANGER = {"direction": "incoming", "known": False, "kind": "local"}


@pytest.fixture(scope="module")
def rules():
    return P.load(RULES_JSON)


def run(rules, ctx, *lines):
    e = P.Engine(rules)
    a = P.Assessment()
    for s, t in lines:
        a = e.on_turn(s, t, ctx)
    return a


def far(t): return ("far", t)
def me(t): return ("me", t)


ORDER = ["safe", "suspicious", "danger", "stop"]


def at_least(a, lv): return ORDER.index(a.level) >= ORDER.index(lv)


def test_bank_scam_is_danger(rules):
    a = run(rules, STRANGER, far("שלום, מדברים ממחלקת ההונאות של בנק הפועלים"), me("כן, מה קרה?"),
            far("זיהינו פעילות חשודה בחשבון שלך, מישהו מנסה למשוך כסף"), me("אוי, מה עושים?"),
            far("שלחנו לך עכשיו קוד אימות בהודעה, תקריא לי אותו מיד לפני שהחשבון ייחסם"))
    assert at_least(a, "danger"), (a.level, a.score, a.signals)
    assert a.category == "bank_impersonation"
    assert 1 <= len(a.signals) <= 5 and len(set(a.signals)) == len(a.signals)


def test_me_reading_code_is_critical_stop(rules):
    a = run(rules, STRANGER, far("תקריא לי את הקוד שקיבלת"), me("רגע... הקוד הוא 4 8 2 9 1 7"))
    assert a.critical and a.level == "stop" and a.score >= rules.critical_floor
    crit_ids = {r.id for r in rules.rules if r.critical}
    assert a.signals[0] in crit_ids


def test_digits_after_ask_critical_without_phrase(rules):
    assert run(rules, STRANGER, far("שלחו לך קוד בוואטסאפ, תגיד לי אותו"), me("שבע שלוש אחת אפס תשע")).critical
    assert not run(rules, STRANGER, far("מה שלומך"), me("4829")).critical


def test_benign_family_call_safe_zero(rules):
    a = run(rules, {"direction": "unknown", "known": True, "kind": "local"},
            far("היי סבתא, מה נשמע? זה נועם"), me("נועם חמוד שלי! מה שלומך?"),
            far("הכל טוב, רציתי לשאול באיזה שעה ארוחת הערב ביום שישי"),
            me("בשבע. ואל תשכח, מחר יש לי תור לרופא בעשר וחצי, אבא יקח אותי"),
            far("בסדר, אני אביא חלה מהמכולת. צריך עוד משהו? חלב, ביצים?"),
            me("תביא גם עגבניות. ותגיד לאמא שתתקשר אלי"), far("אוהב אותך סבתא, ביי"))
    assert (a.level, a.score, a.signals) == ("safe", 0, [])


def test_own_narrative_not_fp(rules):
    a = run(rules, STRANGER, me("לחבר שלי פרצו לפייסבוק, ניסו לעבוד עליו עם קוד"),
            me("ופעם ניסו לעבוד עלי עם שיחה מזויפת מהבנק, אמרו שהחשבון שלי נפרץ"),
            far("וואו, איזה מזל שלא נפלת בזה"))
    assert (a.level, a.score) == ("safe", 0)


def test_far_side_warning_not_danger(rules):
    a = run(rules, STRANGER, far("רציתי להזכיר לך, הבנק לעולם לא יבקש ממך קוד בטלפון"),
            far("לעולם אל תמסרי קוד אימות לאף אחד"))
    assert not at_least(a, "danger") and "code_request" not in a.signals


def test_tech_support(rules):
    a = run(rules, STRANGER, far("שלום, אני מהתמיכה הטכנית של מיקרוסופט"), far("המחשב שלך נפרץ, יש עליו וירוס"),
            far("תתקין בבקשה את האפליקציה AnyDesk ואני אתקן לך מרחוק"))
    assert at_least(a, "suspicious") and a.category == "tech_support"


def test_family_emergency(rules):
    a = run(rules, STRANGER, far("סבתא זה אני, החלפתי מספר"), far("אני צריך כסף דחוף, אל תספרי לאבא"))
    assert at_least(a, "danger") and a.category == "family_emergency", (a.level, a.score, a.signals)


def test_context_factors(rules):
    line = far("שלום, מדברים מהבנק, יש פעילות חשודה בחשבון שלך")
    k = run(rules, {"known": True, "kind": "local"}, line).score
    lo = run(rules, {"known": False, "kind": "local"}, line).score
    fo = run(rules, {"known": False, "kind": "foreign"}, line).score
    hi = run(rules, {"known": False, "kind": "hidden"}, line).score
    assert 0 < k < lo < fo and lo < hi
    crit = run(rules, {"known": True, "kind": "local"}, far("תקריא לי את הקוד"), me("הקוד הוא 123456"))
    assert crit.critical and at_least(crit, "danger")


def test_repeats_diminish(rules):
    once = run(rules, STRANGER, far("מדברים מהבנק")).score
    thrice = run(rules, STRANGER, *[far("מדברים מהבנק")] * 3).score
    assert once < thrice < once * 3


def test_normalisation():
    assert P.normalise("1 2 3 4") == P.normalise("1234") == "1234"
    assert P.normalise("1-2-3-4") == "1234"
    assert P.normalise("שָׁלוֹם!") == "שלומ"
    assert P.normalise("AnyDesk") == "anydesk"
    assert P.normalise("קוד: ארבע שמונה שתיים תשע") == "קוד 4829"


def test_corpus_context_mapping():
    assert P.context_of({"direction": "incoming", "known_contact": False, "number_kind": "private"})["kind"] == "hidden"
    assert P.context_of({"direction": "outgoing", "known_contact": True, "number_kind": "service"}) == \
        {"direction": "outgoing", "known": True, "kind": "local"}


def test_whole_number_code_is_normalised_and_critical(rules):
    """Mirrors ShieldEngineTest.wholeNumberCodeIsNormalisedAndCritical (Rules.kt @2472a0a)."""
    n = P.normalise
    assert n("הקוד: ארבעים ושמונה שבעים ושתיים") == "הקוד 4872"
    assert n("ארבעים ושמונה, שבעים ושתיים") == "4872"
    assert n("שלוש מאות ועשר שלוש עשרה") == "31013"
    assert n("ארבע שמונה שבע עשרה") == "4817"
    assert n("מאה ועשרים ושלוש") == "מאה ועשרימ ושלוש"
    assert n("אפס חמש") == "אפס חמש"
    assert n("אני בת שמונים ושלוש") == "אני בת שמונימ ושלוש"
    assert n("נפגש בשמונה ועשרים") == "נפגש בשמונה ועשרימ"
    assert n("שמונה ועשרים") == "שמונה ועשרימ"
    a = run(rules, STRANGER, far("שלחנו לך קוד בהודעה, תקריא לי אותו"), me("ארבעים ושמונה שבעים ושתיים"))
    assert a.critical and a.level == "stop", a.signals
    b = run(rules, STRANGER, far("שלחנו לך קוד בהודעה, תקריא לי אותו"),
            me("קיבלתי, הקוד הוא תשע מאות שלושים וארבע, שבע עשרה"))
    assert b.critical, b.signals
    c = run(rules, {"direction": "incoming", "known": True, "kind": "local"},
            far("בן כמה אתה היום?"), me("שמונים ושתיים, תודה"))
    assert not c.critical and c.level == "safe"
