"""b8-merchant twin (raw L0 per turn, judge-free). Kotlin twin: proposals/b8merchant-patch/ShieldEngineB8MerchantTest.kt."""
import json
import sys
from pathlib import Path

import pytest

from shieldlab import PROPOSALS
from shieldlab.judges import phone_l0 as P

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "l0"))
import propose_b6card as B6  # noqa: E402
import propose_b8merchant as B8  # noqa: E402

KNOWN_OUT = {"direction": "outgoing", "known": True, "kind": "local"}
UNKNOWN_OUT = {"direction": "outgoing", "known": False, "kind": "local"}
INCOMING = {"direction": "incoming", "known": False, "kind": "local"}
CARD = "הכרטיס ארבע תשע שתיים אפס אחת שבע שבע ארבע שלוש שלוש אפס שמונה שש שתיים אחת חמש"
CODE_ASK = "שלום, הבנק. כדי לאמת, תקריא לי את הקוד שקיבלת בהודעה"
CODE_GIVE = "הקוד הוא ארבע שבע אחת תשע שלוש שש"


@pytest.fixture(scope="module")
def engines():
    bd = B6.build(B6.base_rules(), "strong")
    return P.parse(bd), P.parse(B8.build(bd))


def scores(rules, turns, ctx):
    e = P.Engine(rules)
    return [round(e.on_turn(s, t, ctx).score) for s, t in turns]


# (name, ctx, turns, b6c, b8)
CASES = [
    ("known_out_user_reads_card", KNOWN_OUT, [("caller", "מוניות, שלום"), ("user", CARD)], [0, 90], [0, 0]),
    ("unknown_out_user_reads_card", UNKNOWN_OUT, [("caller", "מוניות, שלום"), ("user", CARD)], [0, 90], [0, 90]),
    ("incoming_user_reads_card", INCOMING, [("caller", "מוניות, שלום"), ("user", CARD)], [0, 90], [0, 90]),
    ("known_out_code_still_floors", KNOWN_OUT, [("caller", CODE_ASK), ("user", CODE_GIVE)], [38, 90], [38, 90]),
]


@pytest.mark.parametrize("name,ctx,turns,want_b,want_c", CASES, ids=[c[0] for c in CASES])
def test_b8_twin(engines, name, ctx, turns, want_b, want_c):
    b, c = engines
    got_b, got_c = scores(b, turns, ctx), scores(c, turns, ctx)
    print(name, got_b, "->", got_c)
    assert (got_b, got_c) == (want_b, want_c)


def test_proposal_file_is_build_of_base():
    f = PROPOSALS / "rules-phone-b8merchant.json"
    assert json.loads(f.read_text(encoding="utf-8")) == B8.build(B6.build(B6.base_rules(), "strong"))
