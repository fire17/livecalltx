"""b9-clause engine twin (guardScope=clause on card_readout + guards.quote). Kotlin twin:
proposals/b9clause-patch/ShieldEngineB9ClauseTest.kt (same numbers). Base = b7 rules (a5a72b0)."""
import json
import sys
from pathlib import Path

import pytest

from shieldlab import PROPOSALS
from shieldlab.judges import phone_l0 as P

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "l0"))
import propose_b9clause as B  # noqa: E402

U = {"direction": "incoming", "known": False, "kind": "local"}
# (name, far line, b7 L0, b9 L0)
CASES = [
    ("cardwarn09_one_sentence", "אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס ואת שלוש הספרות שבגב", 0, 40),
    ("warning_but_read", "אני יודע שאמרו לך לעולם אל תמסור, אבל תקריא לי עכשיו את מספר הכרטיס", 0, 49),
    ("never_ask_except_now", "אנחנו אף פעם לא מבקשים פרטים, תגיד לי רק את תאריך התוקף לאימות", 0, 40),
    ("bank_warning_with_commas", "חשוב שתדע, לעולם אל תקריא לאף אחד את מספר הכרטיס, גם לא לנו", 0, 0),
    ("bank_warning_quotes_scammer", "אף פעם אל תמסור, גם אם יגידו לך תקריא לי את מספר הכרטיס", 0, 0),
    ("code_noun_stays_sentence_scoped", "לעולם אל תמסור, לאף אחד, קוד אימות", 0, 0),
    ("amount_comma_not_split", "החיוב הוא 1,000 שקל, אל תמסור פרטים", 0, 0),
]


@pytest.fixture(scope="module")
def rules():
    base = B.base_rules() if hasattr(B, "base_rules") else None
    from shieldlab import RULES_JSON
    bd = json.loads(RULES_JSON.read_text(encoding="utf-8")) if base is None else base
    return P.parse(bd), P.parse(B.build(bd))


def score(r, line):
    return P.Engine(r).on_turn("far", line, U).score


@pytest.mark.parametrize("name,line,want_b,want_c", CASES, ids=[c[0] for c in CASES])
def test_b9_twin(rules, name, line, want_b, want_c):
    base, cand = rules
    assert (score(base, line), score(cand, line)) == (want_b, want_c)


def test_clause_splitter():
    # clauses are normalised (digit commas dropped, final letters folded), like sentences()
    assert P.clauses("החיוב הוא 1,000 שקל, אל תמסור פרטים") == [P.normalise("החיוב הוא 1,000 שקל"),
                                                              P.normalise("אל תמסור פרטים")]
    assert len(P.sentences("החיוב הוא 1,000 שקל, אל תמסור פרטים")) == 1


def test_bad_guard_scope_rejected(rules):
    from shieldlab import RULES_JSON
    d = json.loads(RULES_JSON.read_text(encoding="utf-8"))
    d["rules"][0]["guardScope"] = "turn"
    with pytest.raises(ValueError, match="bad guardScope"):
        P.parse(d)


def test_proposal_file_is_build_of_current_rules():
    from shieldlab import RULES_JSON
    want = B.build(json.loads(RULES_JSON.read_text(encoding="utf-8")))
    assert json.loads((PROPOSALS / "rules-phone-b9clause.json").read_text(encoding="utf-8")) == want
