import json
import random

import research
from shieldlab.corpus import load_file, validate
from shieldlab.judges.l0 import load_rules


def test_mutate_l0_does_not_touch_original():
    rules, _ = load_rules()
    before = json.dumps(rules, sort_keys=True)
    cand, desc = research.mutate_l0(rules, random.Random(1))
    assert json.dumps(rules, sort_keys=True) == before and desc
    assert json.dumps(cand, sort_keys=True) != before


def test_generated_mocks_are_valid_and_pending_review(tmp_path):
    paths = research.gen_adversarial(4, tmp_path, random.Random(2))
    assert len(paths) == 4
    for p in paths:
        d = json.loads(p.read_text(encoding="utf-8"))
        assert d["review"] == "pending" and d["invented"] is True and d["split"] == "generated"
        assert not validate(d), validate(d)
        load_file(p)


def test_prompt_mutations_keep_observer_framing():
    from shieldlab.judges.base import load_judge_spec
    spec = load_judge_spec()
    cand, name = research.mutate_prompt(spec, random.Random(3), set())
    assert cand["instructions"].startswith(spec["instructions"]) and name
    assert research.mutate_prompt(spec, random.Random(3), {m[0] for m in research.PROMPT_MUTATIONS}) is None
