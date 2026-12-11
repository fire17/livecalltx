"""b5 L0 proposal: Python twin of harness/proposals/b5-patch/ShieldEngineB5Test.kt (same dialogues, same numbers).

base = b4 rules.json as shipped (4e04dd9), cand = harness/proposals/rules-phone-b5.json. All dialogues are invented.
"""
import json
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "l0"))
import propose_b5 as B  # noqa: E402
from shieldlab import PROPOSALS  # noqa: E402
from shieldlab.judges import phone_l0 as P  # noqa: E402

U = {"direction": "incoming", "known": False, "kind": "local"}
DIGITS = ("me", "אחת אחת שש שלוש שמונה שתיים.")

# name: (dialogue, b4 score, b5 score, b5 critical)
CASES = {
    "login_entry_code": ([("far", "שלום, מהאזור האישי של קופת החולים. חסמנו את הכספת הרפואית שלך."),
                          ("far", "עכשיו תקבלי קוד כניסה. תקריאי לי אותו."), DIGITS], 0, 100, True),
    "read_what_appeared": ([("far", "מדברים מהבנק, מחלקת אבטחה. הכניסה שלך לחשבון נחסמה."),
                            ("far", "עכשיו יופיע לך משהו על המסך. תקריא לי רק את מה שהופיע שם."), DIGITS],
                           32, 100, True),
    "read_what_arrived_sms": ([("far", "שלום, מהבנק. תקריא לי את מה שהגיע לך עכשיו בהודעה."), DIGITS], 32, 100, True),
    "building_entry_code": ([("far", "אני השליח, מה קוד הכניסה לבניין?"), ("me", "אחת שתיים שלוש ארבע.")], 23, 23, False),
    "door_entry_code": ([("far", "אני ליד הדלת למטה. מה קוד הכניסה?"), ("me", "אחת שתיים שלוש ארבע.")], 23, 23, False),
    "read_letter_arrived": ([("far", "שלום, מהעירייה. תקריא לי את המכתב שהגיע אליך, יש שם מספר תיק."),
                             ("me", "מספר תיק ארבע חמש שש שבע שמונה.")], 0, 0, False),
}


@pytest.fixture(scope="module")
def engines():
    cand = json.loads((PROPOSALS / "rules-phone-b5.json").read_text(encoding="utf-8"))
    return P.parse(B.base_rules()), P.parse(cand)


def score(rules, lines):
    e, a = P.Engine(rules), None
    for s, t in lines:
        a = e.on_turn(s, t, U)
    return a


@pytest.mark.parametrize("name", list(CASES))
def test_b5_case(engines, name):
    lines, want_base, want, crit = CASES[name]
    base, cand = engines
    b, c = score(base, lines), score(cand, lines)
    print(f"{name}: b4 {b.score} -> b5 {c.score}{' crit' if c.critical else ''}")
    assert b.score == want_base
    assert c.score == want
    assert c.critical is crit


def test_b5_proposal_is_build_of_base():
    built = B.build(B.base_rules())
    on_disk = json.loads((PROPOSALS / "rules-phone-b5.json").read_text(encoding="utf-8"))
    assert built == on_disk
