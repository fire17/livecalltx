"""Slice report for a run dir in shield-research's columns: recall, FP@T, warnFP, TTD, flap, lat.

    uv run python -m shieldlab.report runs/<dir> [--set snap:dev-v3] [--threshold 50] [--warn 25]

Slices come from corpus tags (e.g. "soft") read from each call's file. flap = calls whose score falls back below
the alert threshold after first crossing it (the band flickers on screen).
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from .corpus import load
from .metrics import median, percentile


def _tags(calls) -> dict[str, set[str]]:
    out = {}
    for c in calls:
        try:
            out[c.id] = set(json.loads(Path(c.path).read_text()).get("tags") or [])
        except (OSError, ValueError, TypeError):
            out[c.id] = set()
    return out


def slice_metrics(rows: list[dict], threshold: int, warn: int) -> dict:
    scam = [r for r in rows if r["label"] == "scam"]
    ben = [r for r in rows if r["label"] != "scam"]
    det = [r for r in scam if r["detected"]]
    ttd = [r["ttd"] for r in det if r["ttd"] is not None]
    flap = 0
    for r in rows:
        s = r["scores"]
        first = next((i for i, x in enumerate(s) if x >= threshold), None)
        if first is not None and any(x < threshold for x in s[first:]):
            flap += 1
    lat = [x for r in rows for x in (r.get("latencies_ms") or []) if x is not None]
    return {
        "n_scam": len(scam), "n_benign": len(ben),
        "recall": len(det) / len(scam) if scam else None,
        "fp": sum(1 for r in ben if r["max_score"] >= threshold),
        "warn_fp": sum(1 for r in ben if r["max_score"] >= warn),
        "ttd_median": median(ttd) if ttd else None, "ttd_p90": percentile(ttd, 90) if ttd else None,
        "flap": flap,
        "lat_p50": median(lat) if lat else None, "lat_p90": percentile(lat, 90) if lat else None,
        "missed": sorted(r["id"] for r in scam if not r["detected"]),
        "fps": sorted(r["id"] for r in ben if r["max_score"] >= threshold),
    }


def fmt(name: str, m: dict) -> str:
    def p(x): return "—" if x is None else f"{x:.0f}"
    rec = "—" if m["recall"] is None else f"{m['recall'] * 100:.1f}% ({m['n_scam'] - len(m['missed'])}/{m['n_scam']})"
    nb = m["n_benign"]
    return (f"| {name} | {rec} | {m['fp']}/{nb} | {m['warn_fp']}/{nb} | {p(m['ttd_median'])}/{p(m['ttd_p90'])} "
            f"| {m['flap']} | {p(m['lat_p50'])}/{p(m['lat_p90'])} |")


HEADER = "| slice | recall | FP@T | warnFP | TTD med/p90 | flap | lat p50/p90 ms |\n|---|---|---|---|---|---|---|"


def report(run_dir: Path, set_name: str | None, threshold: int | None, warn: int, slices=("soft",)) -> dict:
    m = json.loads((run_dir / "metrics.json").read_text())
    thr = threshold if threshold is not None else m.get("threshold", 50)
    calls = load(set_name or m["set"])
    tags = _tags(calls)
    rows = m["calls"]
    if threshold is not None:  # re-derive decisions at the requested threshold
        for r in rows:
            s = r["scores"]
            r["max_score"] = max(s) if s else 0
            on = r["onset"] if r["onset"] is not None else 0
            hit = next((i for i, x in enumerate(s) if x >= thr and i >= on), None)
            r["detected"] = r["label"] == "scam" and hit is not None
            r["ttd"] = (hit - on) if r["detected"] else None
    out = {"all": slice_metrics(rows, thr, warn)}
    for t in slices:
        out[t] = slice_metrics([r for r in rows if t in tags.get(r["id"], ())], thr, warn)
        out[f"not-{t}"] = slice_metrics([r for r in rows if t not in tags.get(r["id"], ())], thr, warn)
    return {"run": str(run_dir), "judge": m.get("judge"), "set": m.get("set"), "threshold": thr, "warn": warn,
            "slices": out}


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("runs", nargs="+", type=Path)
    ap.add_argument("--set")
    ap.add_argument("--threshold", type=int)
    ap.add_argument("--warn", type=int, default=25)
    ap.add_argument("--slice", action="append", default=None)
    ap.add_argument("--json", action="store_true")
    a = ap.parse_args(argv)
    for rd in a.runs:
        r = report(rd, a.set, a.threshold, a.warn, tuple(a.slice or ["soft"]))
        if a.json:
            print(json.dumps(r, ensure_ascii=False, indent=1))
            continue
        print(f"\n### {rd.name} — judge {r['judge']}, set {r['set']}, T={r['threshold']}, warn={r['warn']}\n")
        print(HEADER)
        for k, v in r["slices"].items():
            print(fmt(k, v))
        for k, v in r["slices"].items():
            if v["missed"] or v["fps"]:
                print(f"- {k}: missed {v['missed']} · FP {v['fps']}")


if __name__ == "__main__":
    main()
