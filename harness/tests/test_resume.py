"""A killed live run must not lose finished calls: partial.jsonl checkpoint + --resume."""
import json

from shieldlab import run


def test_checkpoint_and_resume(tmp_path, capsys):
    out = tmp_path / "r"
    args = ["--judge", "oracle", "--set", "snap:dev-v1", "--limit", "4", "--out", str(out), "--quiet"]
    assert run.main(args) == 0
    full = json.loads((out / "metrics.json").read_text())
    lines = (out / "partial.jsonl").read_text().splitlines()
    assert len(lines) == 4

    # simulate a kill after 1 finished call, mid-write of the 2nd
    (out / "partial.jsonl").write_text(lines[0] + "\n" + lines[1][:40])
    (out / "metrics.json").unlink()
    assert run.main(args + ["--resume"]) == 0
    assert "resume: 1 calls" in capsys.readouterr().err
    resumed = json.loads((out / "metrics.json").read_text())
    assert [c["id"] for c in resumed["calls"]] == [c["id"] for c in full["calls"]]
    assert resumed["metrics"]["recall"] == full["metrics"]["recall"]
    n_turns = sum(len(c["scores"]) for c in full["calls"])
    assert len((out / "turns.jsonl").read_text().splitlines()) == n_turns


def test_fresh_run_discards_stale_checkpoint(tmp_path):
    out = tmp_path / "r"
    out.mkdir()
    (out / "partial.jsonl").write_text('{"result": {"id": "ghost"}, "turns": []}\n')
    assert run.main(["--judge", "oracle", "--set", "snap:dev-v1", "--limit", "2", "--out", str(out), "--quiet"]) == 0
    ids = [c["id"] for c in json.loads((out / "metrics.json").read_text())["calls"]]
    assert "ghost" not in ids and len(ids) == 2
