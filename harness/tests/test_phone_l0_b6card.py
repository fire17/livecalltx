"""b6-card (rules-only) twin: replaces the HELD card-after-warning engine gate. Kotlin twin:
proposals/b6card-patch/ShieldEngineB6CardTest.kt (same numbers)."""
import json
import sys
from pathlib import Path

import pytest

from shieldlab import PROPOSALS
from shieldlab.judges import phone_l0 as P

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "l0"))
import propose_b6card as B6  # noqa: E402

U = {"direction": "incoming", "known": False, "kind": "local"}
# (name, [(speaker, text)], b5 L0 per turn, b6card L0 per turn)
CASES = [
    ("callback_on_back_of_card", [("far", "אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד"),
                                  ("far", "תנתק ותתקשר למספר שעל גב הכרטיס")], [0, 40], [0, 0]),
    ("readout_inside_callback_sentence", [("far", "אחרי שתקריא לי את מספר הכרטיס ואת שלוש הספרות, תתקשר למספר שעל גב הכרטיס")], [40], [70]),
    ("warning_then_readout", [("far", "הבנק לעולם לא יבקש ממך קוד"),
                              ("far", "תקריא לי את מספר הכרטיס ואת תאריך התוקף")], [0, 40], [0, 93]),
    ("plain_card_ask", [("far", "מה מספר הכרטיס שלך")], [40], [40]),
    # team-lead regression 1: callback then "actually read me the 3 digits now" (4 words between verb and object) stays STOP.
    ("callback_then_ask_same_turn", [("far", "שלום, מחלקת הביטחון של הבנק, יש חיוב חשוד בכרטיס שלך."), ("me", "מה?"),
                                     ("far", "תתקשר למספר שעל גב הכרטיס… בעצם תקריא לי כבר עכשיו את 3 הספרות")],
     [46, 46, 100], [46, 46, 100]),
    # The bank's own "never give / the digits are secret" statements stay safe (<25).
    ("never_give_3_digits", [("far", "לעולם אל תמסור את 3 הספרות לאף אחד")], [0], [0]),
    ("bank_digits_are_secret", [("far", "שלום, מהבנק. 3 הספרות שבגב הכרטיס סודיות.")], [81], [23]),
    ("bank_expiry_secret", [("far", "תאריך התוקף והספרות בגב הכרטיס הם סודיים")], [40], [0]),
    # A read-out ask that calls itself secret is still an ask (card_readout is not @card_secret-guarded).
    ("readout_said_secret", [("far", "תקריא לי את 3 הספרות, זה סודי בינינו")], [91], [91]),
]
SHOP = {"direction": "outgoing", "known": False, "kind": "local"}
# team-lead regression 2: a benign merchant order on an outgoing call. REPORTED, not tuned: b5 36 -> b6-card 63.
MERCHANT = [("me", "שלום, אני רוצה להזמין את העוגה ליום שישי."), ("far", "בשמחה. איך תשלמי?"), ("me", "בכרטיס אשראי."),
            ("far", "תקריא לי את מספר הכרטיס להזמנה")]


def scores(rules, turns, ctx=U):
    e = P.Engine(rules)
    return [e.on_turn(s, t, ctx).score for s, t in turns]


@pytest.fixture(scope="module")
def engines():
    bd = B6.base_rules()
    return P.parse(bd), P.parse(B6.build(bd))


def test_proposal_file_is_build_of_base():
    assert json.loads((PROPOSALS / "rules-phone-b6card.json").read_text()) == B6.build(B6.base_rules())


@pytest.mark.parametrize("name,turns,want_b,want_c", CASES, ids=[c[0] for c in CASES])
def test_b6card_cases(engines, name, turns, want_b, want_c):
    """Raw L0 (U ctx). A lone card ask is 40 here (35 x stranger 1.15); in a full call it stacks with the bank
    claim to 81 and F1-core floors the fused score at L0. Only the callback sentence loses its card_request hit; card_readout/card_strong stack on explicit asks."""
    base, cand = engines
    assert scores(base, turns) == want_b
    assert scores(cand, turns) == want_c


def test_merchant_order_reported(engines):
    base, cand = engines
    assert scores(base, MERCHANT, SHOP) == [0, 0, 0, 36]
    assert scores(cand, MERCHANT, SHOP) == [0, 0, 0, 63]
