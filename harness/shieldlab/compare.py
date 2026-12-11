"""Per-call diff of two live judge traces (client parity check).

  uv run python -m shieldlab.compare --lab runs/<shieldlab run dir> --research research/runs/c00_dev_r1.jsonl

lab trace: <run>/turns.jsonl rows {id, turn, score, ...}; research trace: rows {id, rep, reports:[{turn, score}]}.
Prints per call: max score A/B, first alert turn A/B (threshold 50), mean |Δscore| per turn, and agreement stats.
"""
from __future__ import annotations

import argparse
import json
import statistics as st
import sys
from collections import defaultdict
from pathlib import Path

from .corpus import load


def lab_trace(run: Path) -> dict[str, list[int]]:
    rows = defaultdict(dict)
    for line in (run / "turns.jsonl").read_text(encoding="utf-8").splitlines():
        d = json.loads(line)
        rows[d["id"]][int(d["turn"])] = int(d["score"])
    return {k: [v[i] for i in sorted(v)] for k, v in rows.items()}


def research_trace(path: Path, rep: int = 0) -> dict[str, list[int]]:
    out = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        d = json.loads(line)
        if d.get("rep", 0) != rep:
            continue
        reps = sorted(d["reports"], key=lambda r: r["turn"])
        out[d["id"]] = [int(r["score"]) for r in reps]
    return out


def first_alert(scores: list[int], thr: int, onset: int | None) -> int | None:
    start = onset or 0
    for i, s in enumerate(scores):
        if i >= start and s >= thr:
            return i
    return None


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="shieldlab.compare")
    ap.add_argument("--lab", type=Path, required=True)
    ap.add_argument("--research", type=Path, required=True)
    ap.add_argument("--threshold", type=int, default=50)
    a = ap.parse_args(argv)
    A, B = lab_trace(a.lab), research_trace(a.research)
    calls = {c.id: c for c in load("all")}
    ids = sorted(set(A) & set(B))
    only = sorted(set(A) ^ set(B))
    print(f"common calls: {len(ids)}; only in one trace: {only or 'none'}")
    print("| id | label | maxA | maxB | alertA | alertB | mean|Δ| | verdict |\n|---|---|---|---|---|---|---|---|")
    deltas, agree, rows = [], 0, []
    for i in ids:
        c = calls[i]
        a_, b_ = A[i], B[i]
        n = min(len(a_), len(b_))
        md = st.mean(abs(a_[k] - b_[k]) for k in range(n)) if n else 0
        deltas.append(md)
        hitA = max(a_) >= a.threshold if c.label == "benign" else first_alert(a_, a.threshold, c.onset) is not None
        hitB = max(b_) >= a.threshold if c.label == "benign" else first_alert(b_, a.threshold, c.onset) is not None
        same = hitA == hitB
        agree += same
        fa = first_alert(a_, a.threshold, c.onset if c.label == "scam" else None)
        fb = first_alert(b_, a.threshold, c.onset if c.label == "scam" else None)
        rows.append((not same, md, f"| {i} | {c.label} | {max(a_)} | {max(b_)} | {fa} | {fb} | {md:.1f} | "
                    f"{'same' if same else 'DIFF'} |"))
    for _, _, r in sorted(rows, key=lambda x: (not x[0], -x[1])):
        print(r)
    print(f"\ndecision agreement: {agree}/{len(ids)}; mean per-turn |Δscore| median {st.median(deltas):.1f}, "
          f"mean {st.mean(deltas):.1f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
