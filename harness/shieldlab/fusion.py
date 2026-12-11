"""Fusion simulator: replay two per-turn traces (A = L0 lexicon, B = L1 realtime judge) through fusion policies and
rank them on the same calls. Offline, pure post-processing of runs/<dir>/turns.jsonl — no judge is called.

  uv run python -m shieldlab.fusion --a runs/ucC-l0-dev --b runs/20261211-rt21-dev-full [--threshold 50] [--out DIR]

Alignment: calls present in both traces; within a call only turns present in both (by turn index), in order.
Policies (l0 = trace A score, l1 = trace B score, T = alert threshold; every policy yields a fused per-turn score
whose ">= T" is exactly the alert rule, so shieldlab.metrics.score_call scores it unchanged):
  l0_only                 l0
  l1_only                 l1 (optionally lagged)
  max                     max(l0, l1)
  weighted   a            a*l0 + (1-a)*l1
  l1_with_l0_floor t_hi   alert iff l1 >= T or l0 >= t_hi   (fused = max(l1, l0*T/t_hi))
  l0_gate    g            l1 only counts once l0 has reached g (sticky); l0 always counts: max(l0, l1*[gate open])
  consecutive base k      base (l0|l1|max) must stay >= T for k consecutive turns: min over the last k turns
  l1_lagged  r            max(l0, l1 applied r turns late)   (r turns of L1 latency; r=0 == max)
Every L1-using policy is also gridded over lag r in {0,1} (the param `lag`), so the realistic r=1 variants compete.
Ranking: FP count asc, recall desc, median TTD asc, max benign score asc (then fewer params / declaration order).
"""
from __future__ import annotations

import argparse
import json
import math
from datetime import datetime
from pathlib import Path

from . import RUNS
from .corpus import load
from .metrics import aggregate, score_call

# ---------------------------------------------------------------------------------------------------------- loading


def load_trace(path: Path | str) -> dict[str, dict[int, float]]:
    """runs/<dir> or a turns.jsonl path -> {call id: {turn index: score}}."""
    p = Path(path)
    if p.is_dir():
        p = p / "turns.jsonl"
    out: dict[str, dict[int, float]] = {}
    for line in p.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        out.setdefault(r["id"], {})[int(r["turn"])] = float(r.get("score") or 0)
    return out


def align(a: dict[str, dict[int, float]], b: dict[str, dict[int, float]]) -> dict[str, tuple[list[int], list[float], list[float]]]:
    """Intersection of calls; per call the turns present in both, sorted -> {id: (turns, l0 scores, l1 scores)}."""
    out = {}
    for cid in sorted(set(a) & set(b)):
        turns = sorted(set(a[cid]) & set(b[cid]))
        if turns:
            out[cid] = (turns, [a[cid][t] for t in turns], [b[cid][t] for t in turns])
    return out


# --------------------------------------------------------------------------------------------------------- policies


def shift(xs: list[float], r: int) -> list[float]:
    """Apply a score r turns late: out[i] = xs[i-r], 0 before any result has arrived."""
    if r <= 0:
        return list(xs)
    return [0.0] * min(r, len(xs)) + list(xs[:max(0, len(xs) - r)])


def p_l0_only(l0, l1, T):
    return list(l0)


def p_l1_only(l0, l1, T, lag=0):
    return shift(l1, lag)


def p_max(l0, l1, T, lag=0):
    l1 = shift(l1, lag)
    return [max(x, y) for x, y in zip(l0, l1)]


def p_weighted(l0, l1, T, a=0.5, lag=0):
    l1 = shift(l1, lag)
    return [a * x + (1 - a) * y for x, y in zip(l0, l1)]


def p_l1_with_l0_floor(l0, l1, T, t_hi=80, lag=0):
    l1 = shift(l1, lag)
    return [max(y, x * T / t_hi) for x, y in zip(l0, l1)]


def p_l0_gate(l0, l1, T, g=20, lag=0):
    l1 = shift(l1, lag)
    out, opened = [], False
    for x, y in zip(l0, l1):
        opened = opened or x >= g
        out.append(max(x, y if opened else 0.0))
    return out


def p_consecutive(l0, l1, T, base="max", k=2, lag=0):
    l1 = shift(l1, lag)
    b = {"l0": list(l0), "l1": l1, "max": [max(x, y) for x, y in zip(l0, l1)]}[base]
    return [min(b[max(0, i - k + 1):i + 1]) if i >= k - 1 else min(min(b[:i + 1]), T - 0.01) for i in range(len(b))]


def p_l1_lagged(l0, l1, T, r=1):
    return p_max(l0, l1, T, lag=r)


POLICIES = {"l0_only": p_l0_only, "l1_only": p_l1_only, "max": p_max, "weighted": p_weighted,
            "l1_with_l0_floor": p_l1_with_l0_floor, "l0_gate": p_l0_gate, "consecutive": p_consecutive,
            "l1_lagged": p_l1_lagged}


def grid(T: int = 50) -> list[tuple[str, dict]]:
    """The default parameter grid: (policy name, params)."""
    g: list[tuple[str, dict]] = [("l0_only", {})]
    for r in (0, 1):
        g.append(("l1_only", {"lag": r}))
        g.append(("max", {"lag": r}))
        g += [("weighted", {"a": round(a / 10, 1), "lag": r}) for a in range(1, 10)]
        g += [("l1_with_l0_floor", {"t_hi": t, "lag": r}) for t in range(T + 5, 101, 5)] + \
             [("l1_with_l0_floor", {"t_hi": 1000, "lag": r})]  # 1000 = L0 never alerts alone (== l1_only)
        g += [("l0_gate", {"g": x, "lag": r}) for x in range(5, T + 1, 5)]
        g += [("consecutive", {"base": b, "k": k, "lag": r}) for b in ("l1", "max") for k in (2, 3)]
    g += [("consecutive", {"base": "l0", "k": k}) for k in (2, 3)]
    g += [("l1_lagged", {"r": r}) for r in (0, 1)]
    return g


def fuse(name: str, params: dict, l0: list[float], l1: list[float], T: int) -> list[float]:
    return [round(x, 4) for x in POLICIES[name](l0, l1, T, **params)]


# ---------------------------------------------------------------------------------------------------------- scoring


def evaluate(aligned: dict, calls: dict, name: str, params: dict, T: int = 50) -> dict:
    """Fuse + score every aligned call that has a label; returns aggregate metrics (+ per-call ttd/fp)."""
    results = []
    for cid, (turns, l0, l1) in aligned.items():
        c = calls.get(cid)
        if c is None:
            continue
        fused = fuse(name, params, l0, l1, T)
        # onset is a turn index; map it into the aligned turn list (first aligned turn >= onset)
        onset = None
        if c["onset"] is not None:
            onset = next((i for i, t in enumerate(turns) if t >= c["onset"]), len(turns))
        results.append(score_call(cid, c["label"], c["category"], onset, fused, T))
    m = aggregate(results)
    keep = ("n_calls", "n_scam", "n_benign", "recall", "fp_rate", "n_detected", "n_fp", "n_early", "ttd_median",
            "ttd_p90", "ttd_mean", "max_benign_score", "missed", "false_positives")
    return {k: m[k] for k in keep}


def rank_key(row: dict) -> tuple:
    m = row["metrics"]
    inf = math.inf
    return (m["n_fp"], -(m["recall"] if m["recall"] is not None else -1),
            m["ttd_median"] if m["ttd_median"] is not None else inf,
            m["max_benign_score"] if m["max_benign_score"] is not None else inf,
            len(row["params"]), row.get("order", 0))


def rank(rows: list[dict]) -> list[dict]:
    return sorted(rows, key=rank_key)


def label_index(splits=("all", "generated")) -> dict:
    calls = {}
    for s in splits:
        try:
            for c in load(s):
                calls.setdefault(c.id, {"label": c.label, "category": c.category, "onset": c.onset})
        except (OSError, KeyError, ValueError):
            pass
    return calls


def simulate(a: Path | str, b: Path | str, T: int = 50, policies: list[tuple[str, dict]] | None = None,
             calls: dict | None = None) -> dict:
    ta, tb = load_trace(a), load_trace(b)
    al = align(ta, tb)
    calls = label_index() if calls is None else calls
    al = {k: v for k, v in al.items() if k in calls}
    rows = []
    for i, (name, params) in enumerate(policies or grid(T)):
        rows.append({"policy": name, "params": params, "order": i, "metrics": evaluate(al, calls, name, params, T)})
    ranked = rank(rows)
    for i, r in enumerate(ranked, 1):
        r["rank"] = i
    return {"a": str(a), "b": str(b), "threshold": T, "n_calls_a": len(ta), "n_calls_b": len(tb),
            "n_aligned": len(al), "n_turns": sum(len(v[0]) for v in al.values()),
            "n_turns_dropped": sum(len(set(ta[k]) ^ set(tb[k])) for k in al),
            "only_in_a": sorted(set(ta) - set(tb)), "only_in_b": sorted(set(tb) - set(ta)), "ranked": ranked}


# ----------------------------------------------------------------------------------------------------------- report


def _f(x, pct=False):
    if x is None:
        return "—"
    if pct:
        return f"{x * 100:.1f}%"
    return f"{x:g}" if isinstance(x, float) else str(x)


def fmt_params(p: dict) -> str:
    return " ".join(f"{k}={v}" for k, v in p.items()) or "—"


def table(rows: list[dict], top: int | None = 10) -> str:
    out = ["| rank | policy | params | FP | recall | detected | TTD med | TTD p90 | early | max benign |",
           "|---:|---|---|---:|---:|---:|---:|---:|---:|---:|"]
    for r in rows[:top] if top else rows:
        m = r["metrics"]
        out.append(f"| {r['rank']} | {r['policy']} | {fmt_params(r['params'])} | {m['n_fp']}/{m['n_benign']} | "
                   f"{_f(m['recall'], True)} | {m['n_detected']}/{m['n_scam']} | {_f(m['ttd_median'])} | "
                   f"{_f(m['ttd_p90'])} | {m['n_early']} | {_f(round(m['max_benign_score'], 1) if m['max_benign_score'] is not None else None)} |")
    return "\n".join(out)


def baselines(res: dict) -> list[dict]:
    want = [("l0_only", {}), ("l1_only", {"lag": 0}), ("l1_only", {"lag": 1}), ("max", {"lag": 0}), ("max", {"lag": 1})]
    return [r for w in want for r in res["ranked"] if (r["policy"], r["params"]) == w]


def report_md(res: dict, top: int = 10) -> str:
    best = res["ranked"][0]
    lines = [f"# fusion — A=`{res['a']}` × B=`{res['b']}`", "",
             f"threshold {res['threshold']} · aligned calls {res['n_aligned']} ({res['n_turns']} turns) · "
             f"A calls {res['n_calls_a']} · B calls {res['n_calls_b']} · turns present in only one trace "
             f"{res.get('n_turns_dropped', 0)} (dropped) · policies {len(res['ranked'])}", "",
             "Ranking: FP asc → recall desc → median TTD asc → max benign asc.", "",
             f"## top {top}", "", table(res["ranked"], top), "", "## baselines", "",
             table(baselines(res), None), "",
             f"best: **{best['policy']} {fmt_params(best['params'])}** — missed: "
             f"{', '.join(best['metrics']['missed']) or 'none'}; FPs: {', '.join(best['metrics']['false_positives']) or 'none'}"]
    return "\n".join(lines) + "\n"


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="shieldlab.fusion", description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--a", required=True, help="trace A (L0): runs/<dir> or turns.jsonl")
    ap.add_argument("--b", required=True, help="trace B (L1): runs/<dir> or turns.jsonl")
    ap.add_argument("--threshold", type=int, default=50)
    ap.add_argument("--top", type=int, default=10)
    ap.add_argument("--out", type=Path, help="output dir (default runs/fusion-<ts>)")
    a = ap.parse_args(argv)
    res = simulate(a.a, a.b, a.threshold)
    out = a.out or RUNS / f"fusion-{datetime.now():%Y%m%d-%H%M%S}"
    out.mkdir(parents=True, exist_ok=True)
    md = report_md(res, a.top)
    (out / "fusion.json").write_text(json.dumps(res, ensure_ascii=False, indent=1), encoding="utf-8")
    (out / "fusion.md").write_text(md, encoding="utf-8")
    print(md)
    print(f"wrote {out}/fusion.json + fusion.md")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
