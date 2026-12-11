import json
import os
import stat

import pytest

from shieldlab import JUDGE_JSON
from shieldlab.corpus import load, validate
from shieldlab.judges.base import level_for, load_judge_spec, parse_report
from shieldlab.keyfile import KeyFileError, Secret, auth_headers, load_key
from shieldlab.metrics import aggregate, gate, median, percentile, score_call


# ---------- corpus schema ----------
@pytest.mark.parametrize("split", ["tune", "holdout"])
def test_corpus_loads_and_validates(split):
    calls = load(split)
    assert calls, split
    for c in calls:
        assert c.invented
        assert c.split == split
        assert c.label in ("scam", "benign")
        if c.label == "scam":
            assert 0 <= c.onset < len(c.turns)
        else:
            assert c.onset is None


def test_corpus_size_and_mix():
    tune, hold = load("tune"), load("holdout")
    assert len(tune) + len(hold) >= 40
    assert {c.id for c in tune}.isdisjoint({c.id for c in hold})
    for s in (tune, hold):
        assert any(c.label == "scam" for c in s) and any(c.label == "benign" for c in s)


def test_validate_rejects_bad_call():
    bad = {"id": "x", "label": "scam", "category": "bank", "title": "t", "meta": {}, "onset": 9, "peak": "stop",
           "invented": True, "turns": [{"speaker": "robot", "text": "hi"}, {"speaker": "user", "text": "yo"}]}
    errs = validate(bad)
    assert any("onset" in e for e in errs) and any("meta" in e for e in errs)
    assert any("speaker" in e or "robot" in e for e in errs), errs


# ---------- metrics math ----------
def test_score_call_scam_ttd():
    r = score_call("a", "scam", "bank", 2, [0, 10, 30, 55, 80], threshold=50)
    assert r.detected and r.ttd == 1 and not r.early and r.first_alert == 3 and r.max_score == 80


def test_score_call_scam_early_and_miss():
    r = score_call("a", "scam", "bank", 3, [60, 0, 0, 10], threshold=50)
    assert r.early and not r.detected and r.ttd is None
    r = score_call("a", "scam", "bank", 1, [0, 49, 49], threshold=50)
    assert not r.detected


def test_score_call_benign_fp():
    assert score_call("b", "benign", "x", None, [0, 50], threshold=50).fp
    assert not score_call("b", "benign", "x", None, [0, 49], threshold=50).fp


def test_percentiles():
    assert median([]) is None and percentile([], 90) is None
    assert median([3, 1, 2]) == 2 and median([1, 2, 3, 4]) == 2.5
    assert percentile(list(range(1, 11)), 90) == 9.0
    assert percentile([5], 90) == 5.0


def test_aggregate():
    rs = [score_call("s1", "scam", "c", 0, [60]), score_call("s2", "scam", "c", 0, [10, 10]),
          score_call("s3", "scam", "c", 1, [0, 0, 70]), score_call("b1", "benign", "c", None, [55]),
          score_call("b2", "benign", "c", None, [20])]
    m = aggregate(rs)
    assert m["recall"] == pytest.approx(2 / 3) and m["fp_rate"] == 0.5
    assert m["ttd_median"] == 0.5 and m["ttd_p90"] == 1.0
    assert m["missed"] == ["s2"] and m["false_positives"] == ["b1"] and m["max_benign_score"] == 55


# ---------- acceptance gate ----------
def _set(scam_scores, benign_scores):
    return ([score_call(f"s{i}", "scam", "c", 1, s) for i, s in enumerate(scam_scores)]
            + [score_call(f"b{i}", "benign", "c", None, s) for i, s in enumerate(benign_scores)])


def test_gate_accepts_strict_improvement():
    base = _set([[0, 0, 60], [0, 0, 0]], [[10]])
    cand = _set([[0, 60, 60], [0, 0, 70]], [[10]])
    assert gate(base, cand).accept


def test_gate_rejects_new_fp_even_with_gains():
    base = _set([[0, 0, 0]], [[10]])
    cand = _set([[0, 90, 90]], [[60]])
    d = gate(base, cand)
    assert not d.accept and any("false positive" in r for r in d.reasons)


def test_gate_rejects_lost_detection_and_slower_ttd():
    base = _set([[0, 60, 60], [0, 60, 60]], [[0]])
    cand = _set([[0, 0, 0], [0, 0, 60]], [[0]])
    d = gate(base, cand)
    assert not d.accept
    assert any("lost detection" in r for r in d.reasons) and any("slower TTD" in r for r in d.reasons)


def test_gate_rejects_tie_and_accepts_lower_benign_max():
    base = _set([[0, 60]], [[40]])
    assert not gate(base, _set([[0, 60]], [[40]])).accept
    assert gate(base, _set([[0, 60]], [[20]])).accept


def test_gate_rejects_error_heavy_run():
    base = _set([[0, 0]], [[0]])
    cand = _set([[0, 60]], [[0]])
    for r in cand:
        r.errors = ["t0:RT_TIMEOUT"] * len(r.scores)
    assert not gate(base, cand).accept


# ---------- report parsing ----------
def test_parse_report_clamps_and_rederives():
    bands = load_judge_spec()["levels"]
    r = parse_report(json.dumps({"score": 140, "level": "safe", "signals": ["a"] * 20}), bands)
    assert r.score == 100 and r.level == "stop" and r.level_mismatch and len(r.signals) == 8
    assert parse_report({"score": "x"}, bands).score == 0
    assert level_for(49, bands) == "suspicious" and level_for(50, bands) == "danger"


# ---------- judge.json contract ----------
def test_judge_json_contract():
    s = json.loads(JUDGE_JSON.read_text(encoding="utf-8"))
    for k in ("instructions", "speaker_labels", "item_template", "levels", "thresholds", "report_tool",
              "summary_tool", "report_instructions", "window_turns"):
        assert k in s, k
    props = s["report_tool"]["parameters"]["properties"]
    assert set(props) >= {"score", "level", "category", "signals", "asked", "given", "now"}
    lo = [b["min"] for b in s["levels"]]
    assert lo == sorted(lo) and s["levels"][0]["min"] == 0 and s["levels"][-1]["max"] == 100
    instr = s["instructions"]
    assert "המתקשר" in instr or "[המתקשר]" in json.dumps(s, ensure_ascii=False)


# ---------- key file refusal ----------
def _key(tmp_path, mode, content="sk-test-not-real"):
    p = tmp_path / "apiplan-key"
    p.write_text(content)
    os.chmod(p, mode)
    return p


def test_key_missing_is_keyless(tmp_path):
    assert load_key(tmp_path / "nope") is None
    assert auth_headers(None) == {}
    with pytest.raises(KeyFileError):
        load_key(tmp_path / "nope", required=True)


@pytest.mark.parametrize("mode", [0o644, 0o640, 0o604, 0o666, 0o700])
def test_key_bad_mode_refused(tmp_path, mode):
    with pytest.raises(KeyFileError):
        load_key(_key(tmp_path, mode))


def test_key_symlink_refused(tmp_path):
    real = _key(tmp_path, 0o600)
    link = tmp_path / "link"
    link.symlink_to(real)
    with pytest.raises(KeyFileError):
        load_key(link)


def test_key_empty_refused(tmp_path):
    with pytest.raises(KeyFileError):
        load_key(_key(tmp_path, 0o600, "  \n"))


def test_key_ok_and_redacted(tmp_path):
    k = load_key(_key(tmp_path, 0o600))
    assert isinstance(k, Secret) and k.reveal() == "sk-test-not-real"
    for s in (repr(k), str(k), f"{k}", f"{k!r}"):
        assert "sk-test" not in s
    assert auth_headers(k) == {"Authorization": "Bearer sk-test-not-real"}
    import pickle
    with pytest.raises(TypeError):
        pickle.dumps(k)
