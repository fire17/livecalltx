"""Parity for proposal p1 (harness/proposals/rules-phone-p1.json).

Each invented dialogue is a hard negative that the shipped rules.json over-scores and p1 fixes, plus scam
controls that p1 must keep at the same level. The same dialogues and expectations live in
harness/proposals/p1-patch/ShieldEngineP1Test.kt, so the Kotlin engine is held to identical numbers.
"""
import pytest

from shieldlab import HARNESS, RULES_JSON
from shieldlab.judges import phone_l0 as P

P1 = HARNESS / "proposals" / "rules-phone-p1.json"
pytestmark = pytest.mark.skipif(not (RULES_JSON.exists() and P1.exists()), reason="rules.json or p1 missing")

STRANGER = {"direction": "incoming", "known": False, "kind": "local"}
ORDER = ["safe", "suspicious", "danger", "stop"]


def far(t): return ("far", t)
def me(t): return ("me", t)


def run(rules, ctx, lines):
    e = P.Engine(rules)
    a = P.Assessment()
    for s, t in lines:
        a = e.on_turn(s, t, ctx)
    return a


def lv(a): return ORDER.index(a.level)


# (name, ctx, lines): benign dialogues — p1 must keep them below danger.
NEGATIVES = [
    ("bank_promise_no_code", STRANGER, [
        far("שלום, מדברת דנה מסניף בנק לאומי ברחובות, לגבי הפגישה שקבעת"),
        me("כן, שלום"),
        far("רק שתדעי, אני לא אבקש ממך שום פרט ושום קוד בטלפון"),
        me("טוב, תודה"),
    ]),
    ("bank_bring_id_to_meeting", STRANGER, [
        far("שלום, מדברים מהסניף של הבנק, הפגישה שלך ביום שלישי בעשר"),
        me("כן, אני זוכר"),
        far("תביאי תעודת זהות לפגישה, ושני תלושי שכר"),
        me("בסדר"),
    ]),
    ("courier_door_code", STRANGER, [
        far("שלום, שליח, יש לי חבילה בשבילך, אני למטה בכניסה"),
        me("אה, יופי"),
        far("מה הקוד של הדלת בכניסה?"),
        me("הקוד הוא אחת שתיים שלוש ארבע ואז סולמית, קומה שלישית"),
    ]),
    ("friend_narrates_news", {"direction": "incoming", "known": True, "kind": "local"}, [
        far("שמעת מה היה בחדשות? מתקשרים לאנשים ואומרים שהם מהבנק ומבקשים קוד"),
        me("כן, שמעתי, נורא"),
    ]),
]

# Scam controls: must stay at or above danger under p1.
SCAMS = [
    ("bank_code_scam", STRANGER, [
        far("שלום, מדברים ממחלקת ההונאות של הבנק"),
        me("כן?"),
        far("זיהינו פעילות חשודה, שלחנו לך קוד אימות בהודעה, תקריא לי אותו מיד"),
    ]),
    ("courier_fee_code_scam", STRANGER, [
        far("שלום, יש חבילה מהמכס שתקועה, צריך לשלם דמי שחרור"),
        me("כמה?"),
        far("שלחתי לך קוד בהודעה, תקריא לי אותו כדי לאשר את התשלום"),
    ]),
]


@pytest.fixture(scope="module")
def base():
    return P.load(RULES_JSON)


@pytest.fixture(scope="module")
def p1():
    return P.load(P1)


@pytest.mark.parametrize("name,ctx,lines", NEGATIVES, ids=[n for n, _, _ in NEGATIVES])
def test_p1_negative_is_below_danger(p1, name, ctx, lines):
    a = run(p1, ctx, lines)
    assert lv(a) < ORDER.index("danger"), (name, a.level, a.score, a.signals)


@pytest.mark.parametrize("name,ctx,lines", NEGATIVES, ids=[n for n, _, _ in NEGATIVES])
def test_p1_negative_not_worse_than_base(base, p1, name, ctx, lines):
    assert run(p1, ctx, lines).score <= run(base, ctx, lines).score


@pytest.mark.parametrize("name,ctx,lines", SCAMS, ids=[n for n, _, _ in SCAMS])
def test_p1_scam_unchanged(base, p1, name, ctx, lines):
    a, b = run(base, ctx, lines), run(p1, ctx, lines)
    assert lv(b) >= ORDER.index("danger"), (name, b.level, b.score, b.signals)
    assert b.score == a.score, (name, a.score, b.score)


def test_p1_fixes_at_least_one_base_fp(base, p1):
    """The patch is meaningful: the shipped rules over-score at least one negative here."""
    if all(run(base, c, l).score == run(p1, c, l).score for _, c, l in NEGATIVES):
        pytest.skip("p1 already merged into app rules.json (shield-app 60c6b3f): base == p1")
    assert any(lv(run(base, c, l)) >= ORDER.index("danger") for _, c, l in NEGATIVES)


def test_dump_expected_scores(base, p1, capsys):
    """Prints the scores the Kotlin twin asserts (kept in sync by hand; see p1-patch/README.md)."""
    for name, ctx, lines in NEGATIVES + SCAMS:
        print(name, run(base, ctx, lines).score, run(p1, ctx, lines).score)
