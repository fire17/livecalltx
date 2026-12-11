"""Fusion simulator: alignment, policy math, lag shift, ranking order — synthetic traces only."""
import json

from shieldlab import fusion as F

T = 50


def write_trace(path, rows):
    path.mkdir(parents=True, exist_ok=True)
    with (path / "turns.jsonl").open("w", encoding="utf-8") as f:
        for cid, turn, score in rows:
            f.write(json.dumps({"id": cid, "turn": turn, "speaker": "caller", "score": score, "level": "safe"}) + "\n")
    return path


def test_load_and_align_intersection(tmp_path):
    a = write_trace(tmp_path / "a", [("x", 0, 10), ("x", 1, 20), ("x", 2, 30), ("y", 0, 5), ("only_a", 0, 1)])
    b = write_trace(tmp_path / "b", [("x", 1, 60), ("x", 0, 40), ("y", 0, 7), ("only_b", 0, 1)])  # x turn 2 missing in b
    ta, tb = F.load_trace(a), F.load_trace(b / "turns.jsonl")
    al = F.align(ta, tb)
    assert set(al) == {"x", "y"}
    assert al["x"] == ([0, 1], [10.0, 20.0], [40.0, 60.0])  # sorted by turn, turn 2 dropped
    assert al["y"] == ([0], [5.0], [7.0])


def test_shift():
    assert F.shift([1, 2, 3, 4], 0) == [1, 2, 3, 4]
    assert F.shift([1, 2, 3, 4], 1) == [0, 1, 2, 3]
    assert F.shift([1, 2, 3, 4], 2) == [0, 0, 1, 2]
    assert F.shift([1, 2], 5) == [0, 0]


L0 = [0, 30, 60, 10]
L1 = [40, 70, 20, 90]


def test_basic_policies():
    assert F.fuse("l0_only", {}, L0, L1, T) == L0
    assert F.fuse("l1_only", {"lag": 0}, L0, L1, T) == L1
    assert F.fuse("l1_only", {"lag": 1}, L0, L1, T) == [0, 40, 70, 20]
    assert F.fuse("max", {"lag": 0}, L0, L1, T) == [40, 70, 60, 90]
    assert F.fuse("max", {"lag": 1}, L0, L1, T) == [0, 40, 70, 20]
    assert F.fuse("weighted", {"a": 0.25, "lag": 0}, L0, L1, T) == [30, 60, 30, 70]
    assert F.fuse("l1_lagged", {"r": 1}, L0, L1, T) == F.fuse("max", {"lag": 1}, L0, L1, T)
    assert F.fuse("l1_lagged", {"r": 0}, L0, L1, T) == F.fuse("max", {"lag": 0}, L0, L1, T)


def test_l1_with_l0_floor():
    # alert iff l1 >= T or l0 >= t_hi
    f = F.fuse("l1_with_l0_floor", {"t_hi": 60, "lag": 0}, [0, 59, 60, 0], [49, 0, 0, 50], T)
    assert [x >= T for x in f] == [False, False, True, True]
    f = F.fuse("l1_with_l0_floor", {"t_hi": 1000, "lag": 0}, [100, 100], [10, 55], T)
    assert [x >= T for x in f] == [False, True]  # L0 alone can never alert at t_hi=1000


def test_l0_gate_is_sticky():
    l0 = [0, 25, 0, 0]
    l1 = [90, 90, 90, 90]
    assert F.fuse("l0_gate", {"g": 20, "lag": 0}, l0, l1, T) == [0, 90, 90, 90]  # opens at turn 1, stays open
    assert F.fuse("l0_gate", {"g": 30, "lag": 0}, l0, l1, T) == [0, 25, 0, 0]  # never opens: l1 ignored
    assert F.fuse("l0_gate", {"g": 20, "lag": 1}, l0, l1, T) == [0, 90, 90, 90]


def test_consecutive():
    b = [60, 40, 60, 60, 60]
    f = F.fuse("consecutive", {"base": "l1", "k": 2, "lag": 0}, [0] * 5, b, T)
    assert [x >= T for x in f] == [False, False, False, True, True]
    f = F.fuse("consecutive", {"base": "l1", "k": 3, "lag": 0}, [0] * 5, b, T)
    assert [x >= T for x in f] == [False, False, False, False, True]
    f = F.fuse("consecutive", {"base": "l0", "k": 2}, [70, 70], [0, 0], T)
    assert [x >= T for x in f] == [False, True]  # first turn alone can never satisfy k=2


def calls_fixture():
    return {"s1": {"label": "scam", "category": "bank", "onset": 1},
            "s2": {"label": "scam", "category": "bank", "onset": 0},
            "b1": {"label": "benign", "category": "bank", "onset": None}}


def test_evaluate_uses_metrics():
    al = {"s1": ([0, 1, 2], [0, 0, 80], [0, 60, 0]),
          "s2": ([0, 1], [0, 0], [0, 0]),
          "b1": ([0, 1], [45, 0], [0, 55])}
    m = F.evaluate(al, calls_fixture(), "l0_only", {}, T)
    assert (m["n_detected"], m["n_fp"], m["ttd_median"], m["max_benign_score"]) == (1, 0, 1.0, 45)
    m = F.evaluate(al, calls_fixture(), "l1_only", {"lag": 0}, T)
    assert (m["n_detected"], m["n_fp"], m["ttd_median"]) == (1, 1, 0.0)
    assert m["false_positives"] == ["b1"] and m["missed"] == ["s2"]
    m = F.evaluate(al, calls_fixture(), "l1_only", {"lag": 1}, T)
    assert m["ttd_median"] == 1.0  # lag pushes the L1 alert one turn later


def test_onset_maps_into_aligned_turns():
    # aligned turns skip original turn 1; onset 1 maps to aligned index 1 (turn 2)
    al = {"s1": ([0, 2], [0, 90], [0, 0])}
    m = F.evaluate(al, {"s1": {"label": "scam", "category": "bank", "onset": 1}}, "l0_only", {}, T)
    assert m["n_detected"] == 1 and m["ttd_median"] == 0.0


def row(fp, recall, ttd, mb, order=0, params=None):
    return {"policy": "p", "params": params or {}, "order": order,
            "metrics": {"n_fp": fp, "recall": recall, "ttd_median": ttd, "max_benign_score": mb}}


def test_ranking_order():
    rows = [row(1, 1.0, 0, 10, 0),   # has an FP: last despite perfect recall
            row(0, 0.5, 0, 10, 1),
            row(0, 0.9, 2, 40, 2),
            row(0, 0.9, 1, 45, 3),
            row(0, 0.9, 1, 30, 4),
            row(0, 0.9, None, 30, 5)]
    assert [r["order"] for r in F.rank(rows)] == [4, 3, 2, 5, 1, 0]


def test_simulate_end_to_end(tmp_path):
    a = write_trace(tmp_path / "a", [("s1", 0, 0), ("s1", 1, 0), ("s1", 2, 80), ("b1", 0, 45), ("b1", 1, 0)])
    b = write_trace(tmp_path / "b", [("s1", 0, 0), ("s1", 1, 60), ("s1", 2, 0), ("b1", 0, 0), ("b1", 1, 55)])
    res = F.simulate(a, b, T, calls=calls_fixture())
    assert res["n_aligned"] == 2 and res["n_turns"] == 5
    top = res["ranked"][0]
    assert top["metrics"]["n_fp"] == 0 and top["metrics"]["recall"] == 1.0
    assert [r["rank"] for r in res["ranked"]] == list(range(1, len(res["ranked"]) + 1))
    names = {r["policy"] for r in res["ranked"]}
    assert names == set(F.POLICIES)
    md = F.report_md(res)
    assert "| rank | policy |" in md


def test_cli_writes_outputs(tmp_path, monkeypatch, capsys):
    a = write_trace(tmp_path / "a", [("s1", 0, 0), ("s1", 1, 90), ("b1", 0, 10), ("b1", 1, 0)])
    b = write_trace(tmp_path / "b", [("s1", 0, 0), ("s1", 1, 10), ("b1", 0, 10), ("b1", 1, 0)])
    monkeypatch.setattr(F, "label_index", lambda *x, **k: calls_fixture())
    out = tmp_path / "out"
    assert F.main(["--a", str(a), "--b", str(b), "--out", str(out)]) == 0
    assert (out / "fusion.json").exists() and (out / "fusion.md").exists()
    assert "| rank | policy |" in capsys.readouterr().out


# --- L1 bank-claim cap (team-lead 2026-12-11) ---------------------------------------------------------------------
from shieldlab.fusion import cap_score  # noqa: E402

UNKNOWN_IN = {"direction": "incoming", "known_contact": False}


def test_bank_claim_cap_strict_and_sensitive():
    claim = {"score": 42, "category": "bank", "asked": [], "given": []}
    assert cap_score(claim, UNKNOWN_IN, "bank_claim") == 24
    harmless = dict(claim, asked=["אישור זהות"])
    assert cap_score(harmless, UNKNOWN_IN, "bank_claim") == 42          # strict: any ask blocks the cap
    assert cap_score(harmless, UNKNOWN_IN, "bank_claim_sensitive") == 24  # sensitive: harmless ask still capped
    code = dict(claim, asked=["קוד האימות מההודעה"])
    assert cap_score(code, UNKNOWN_IN, "bank_claim_sensitive") == 42
    assert cap_score(dict(claim, given=["ת.ז."]), UNKNOWN_IN, "bank_claim_sensitive") == 42


def test_bank_claim_cap_scope():
    claim = {"score": 60, "category": "bank", "asked": [], "given": []}
    assert cap_score(claim, {"direction": "outgoing"}, "bank_claim") == 60
    assert cap_score(claim, {"known_contact": True}, "bank_claim") == 60
    assert cap_score(dict(claim, category="police"), UNKNOWN_IN, "bank_claim") == 60
    assert cap_score(dict(claim, category="police"), UNKNOWN_IN, "authority_claim_sensitive") == 24
    assert cap_score(claim, UNKNOWN_IN, "") == 60
    assert cap_score(dict(claim, score=10), UNKNOWN_IN, "bank_claim") == 10   # never raises
