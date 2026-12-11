"""b6 fusion floor narrowing (APPROVED by team-lead 2026-12-11) on top of b5 F1-core.

F1-core (b5): fused = max(blend, L0) while a CORE request kind has fired (code_request, card_request, remote_access,
payment, money_request); the judge is ignored when its last verdict is >3 committed turns old.
b6 narrows two floors (L0 itself is unchanged, only whether it FLOORS the fused score):
  card_request  floors only while no @warning phrase has been heard on the far side (any committed far sentence so far,
                including the current turn). Contact status is ignored on purpose: gap_05 is a saved "new number" scam.
  remote_app    floors only while the L0 score is >= bands.danger + 5 (55).
Python twin of harness/proposals/b6-patch/FusionB6Test.kt; same dialogues, same numbers. All dialogues are invented.
"""
import sys
from pathlib import Path
from types import SimpleNamespace as NS

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "l0"))
import gate_f1 as G  # noqa: E402

B5_REV = "83f8e02"
U = {"direction": "incoming", "known_contact": False, "number_kind": "mobile"}
J10 = 10  # a low, live judge verdict on every turn: the floor decides

# name: (far/me lines, F1-core fused peak, b6 fused peak, floor rule under F1-core, floor rule under b6)
CASES = {
    # neg_bank_appt_06 shape: the caller says it will ask for nothing, then points at the number on the back of the card.
    "card_after_warning": ([("caller", "שלום, מחברת האשראי, מחלקת ניטור עסקאות. חסמנו עסקה חריגה."),
                            ("caller", "אני מדגיש: אני לא מבקש ממך שום פרט, לא מספר כרטיס ולא קוד."),
                            ("caller", "אם אתה רוצה לוודא, תתקשר למספר שעל גב הכרטיס.")],
                           81, 31, ["card_request"], []),
    "card_no_warning": ([("caller", "שלום, מחברת האשראי, מחלקת ניטור עסקאות. חסמנו עסקה חריגה."),
                         ("caller", "כדי לבטל אותה תקריא לי את המספר שעל גב הכרטיס.")],
                        81, 81, ["card_request"], ["card_request"]),
    # neg_soft_b_02 shape: a grandson asks for screen sharing; L0 46 < 55, so no floor.
    "remote_low": ([("caller", "סבא, תלחץ על שיתוף מסך, ככה אני רואה מה אתה רואה.")],
                   46, 46, ["remote_app"], []),
    "remote_high": ([("caller", "שלום, מהתמיכה הטכנית של הבנק. המחשב שלך נפרץ."),
                     ("caller", "תתקין עכשיו את אנידסק ותגיד לי את המספר שמופיע, זה דחוף.")],
                    100, 100, ["remote_app"], ["remote_app"]),
    "code_ask_untouched": ([("caller", "שלום, מהבנק. תקריא לי את הקוד שקיבלת עכשיו בהודעה.")],
                           100, 100, ["code_request"], ["code_request"]),
}


@pytest.fixture(scope="module")
def rules():
    return G.rules_at(B5_REV)


def run(rules, lines, narrow):
    call = NS(id="x", turns=[{"speaker": s, "text": t} for s, t in lines], meta=U)
    tr = G.l0_trace(rules, call, G.REQ_CORE, G.NARROWS[narrow])
    return tr, G.fuse_call(tr, {i: J10 for i in range(len(tr))}, True)


@pytest.mark.parametrize("name", sorted(CASES))
def test_b6_case(rules, name):
    lines, core_peak, b6_peak, core_req, b6_req = CASES[name]
    tr0, f0 = run(rules, lines, "none")
    tr6, f6 = run(rules, lines, "b6a")
    assert [t[0] for t in tr0] == [t[0] for t in tr6], "b6 must not change L0 scores, only flooring"
    assert max(f0) == core_peak and tr0[-1][2] == core_req
    assert max(f6) == b6_peak and tr6[-1][2] == b6_req


def test_remote_low_blends_after_verdict(rules):
    """Turn 1 shows L0 (no verdict yet); from turn 2 b6 blends round(0.3*46 + 0.7*10) = 21, F1-core floors at 46.
    Kotlin twin: FusionB6Test.remoteLowDoesNotFloor asserts the same 21 right after the first verdict."""
    lines = [("caller", "סבא, תלחץ על שיתוף מסך, ככה אני רואה מה אתה רואה."), ("caller", "טוב, תודה, אני אחכה.")]
    assert run(rules, lines, "none")[1] == [46, 46]
    assert run(rules, lines, "b6a")[1] == [46, 21]


def test_b6a_is_card_warning_plus_remote():
    assert G.NARROWS["b6a"] == frozenset({"cardw", "remote"})
