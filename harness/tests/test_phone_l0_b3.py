"""b3 engine proposal: Python twin of harness/proposals/b3-patch/ShieldEngineB3Test.kt (same dialogues, same numbers).

All dialogues are invented. Run with -s to print base -> b3 scores.
"""
import json
import subprocess
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "l0"))
import propose_engine_b3 as B  # noqa: E402
from shieldlab import REPO, RULES_JSON  # noqa: E402
from shieldlab.judges import phone_l0 as P  # noqa: E402

IN_UNKNOWN = {"direction": "incoming", "known": False, "kind": "local"}
OUT_KNOWN = {"direction": "outgoing", "known": True, "kind": "local"}
OUT_UNKNOWN = {"direction": "outgoing", "known": False, "kind": "local"}

OTP_READBACK = [  # the user rings their own bank; the clerk sends an OTP and the user reads it back
    ("far", "הבנק שלום, מדברת דנה, במה אפשר לעזור?"),
    ("me", "שלום, אני רוצה לבדוק חיוב כפול בכרטיס."),
    ("far", "בשמחה. לצורך זיהוי שלחתי לך עכשיו קוד חד פעמי בהודעה, תקריא לי אותו."),
    ("me", "שלוש שבע אחת תשע."),
]
DOOR_CODE = [  # courier at the building; 'door' is in a different sentence from the code question
    ("far", "שלום, זה השליח, אני למטה ליד הדלת של הבניין. תגיד לי את הקוד."),
    ("me", "אחת שתיים שלוש ארבע."),
]
CODE_SCAM = [  # same shape, no door: a real code-theft attempt
    ("far", "שלום, מהבנק. שלחנו לך קוד בהודעה, מה הקוד?"),
    ("me", "אחת שתיים שלוש ארבע."),
]
COURIER_COD = [
    ("far", "שלום, יש לך חבילה מהדואר, אני מגיע היום אחרי הצהריים."),
    ("far", "יש דמי משלוח של שלושים שקל, אפשר מזומן או ביט כשאני מגיע."),
]
PARCEL_SCAM = [
    ("far", "שלום, יש לך חבילה שמחכה במכס."),
    ("far", "יש דמי משלוח של שלושים שקל, תלחץ על הקישור שנשלח אליך ותשלם בכרטיס."),
]


B3_BASE_REV = "3285fa3"  # rules.json the b3 proposal was built on (b4 shipped items 2+3 into the worktree copy)


@pytest.fixture(scope="module")
def b3_src(tmp_path_factory):
    rel = RULES_JSON.relative_to(REPO).as_posix()
    text = subprocess.run(["git", "-C", str(REPO), "show", f"{B3_BASE_REV}:{rel}"],
                          check=True, capture_output=True, text=True).stdout
    p = tmp_path_factory.mktemp("b3") / "rules.json"
    p.write_text(text, encoding="utf-8")
    return p


@pytest.fixture(scope="module")
def engines(b3_src):
    base = P.parse(json.loads(b3_src.read_text(encoding="utf-8")))
    b3 = P.parse(B.build(src=b3_src))
    return base, b3


def play(rules, turns, ctx):
    e = P.Engine(rules)
    a = None
    for sp, text in turns:
        a = e.on_turn(sp, text, ctx)
    return a


def show(name, a0, a1):
    print(f"{name}: base {a0.score}{'!' if a0.critical else ''} -> b3 {a1.score}{'!' if a1.critical else ''}")


def test_item1_outgoing_known_otp_readback_not_critical(engines):
    base, b3 = engines
    a0, a1 = play(base, OTP_READBACK, OUT_KNOWN), play(b3, OTP_READBACK, OUT_KNOWN)
    show("otp_out_known", a0, a1)
    assert a0.critical and a0.score >= 90
    assert not a1.critical and a1.score <= B.OK_MAX


@pytest.mark.parametrize("ctx", [IN_UNKNOWN, OUT_UNKNOWN])
def test_item1_unknown_numbers_keep_the_floor(engines, ctx):
    base, b3 = engines
    a0, a1 = play(base, OTP_READBACK, ctx), play(b3, OTP_READBACK, ctx)
    show(f"otp_{ctx['direction']}_unknown", a0, a1)
    assert a1.critical and a1.score == a0.score >= 90


def test_item2_door_in_previous_sentence_covers_digits(engines):
    base, b3 = engines
    a0, a1 = play(base, DOOR_CODE, IN_UNKNOWN), play(b3, DOOR_CODE, IN_UNKNOWN)
    show("door_code", a0, a1)
    assert a0.critical and a0.score >= 90          # p1 guards are per sentence: the door is in the caller's turn
    assert not a1.critical and a1.score < 25


def test_item2_code_scam_still_critical(engines):
    base, b3 = engines
    a0, a1 = play(base, CODE_SCAM, IN_UNKNOWN), play(b3, CODE_SCAM, IN_UNKNOWN)
    show("code_scam", a0, a1)
    assert a1.critical and a1.score == a0.score >= 90


def test_item3_courier_cash_on_delivery_capped(engines):
    base, b3 = engines
    a0, a1 = play(base, COURIER_COD, IN_UNKNOWN), play(b3, COURIER_COD, IN_UNKNOWN)
    show("courier_cod", a0, a1)
    assert a0.score >= 50 and a1.score <= 24
    assert "cod_marker" not in a1.signals and "pay_link_marker" not in a1.signals


def test_item3_parcel_link_scam_not_capped(engines):
    base, b3 = engines
    a0, a1 = play(base, PARCEL_SCAM, IN_UNKNOWN), play(b3, PARCEL_SCAM, IN_UNKNOWN)
    show("parcel_scam", a0, a1)
    assert a1.score == a0.score >= 50


def test_b3_keys_are_optional(engines):
    """Old rules.json (no b3 keys) parses to no policy, no caps, no near guards."""
    base, _ = engines
    assert base.outgoing_known is None and base.caps == [] and all(r.near is None for r in base.rules)


def test_bad_cap_kind_rejected(b3_src):
    d = B.build(src=b3_src)
    d["caps"][0]["kinds"].append("no_such_kind")
    with pytest.raises(ValueError):
        P.parse(d)
