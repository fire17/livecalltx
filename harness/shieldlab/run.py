"""Runner: replay corpus calls turn by turn through a judge, score after every turn, print metrics.

  uv run python -m shieldlab.run --judge l0 --set dev
  uv run python -m shieldlab.run --judge rt21 --set dev            # keyless Mac serve at 127.0.0.1:8787
  uv run python -m shieldlab.run --judge chat --model gpt-5.5 --set holdout
Options: --concurrency N (default 4; l0 default 16), --limit N, --ids a,b, --threshold N, --out DIR, --quiet.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import sys
import time
from datetime import datetime
from pathlib import Path

from . import JUDGE_JSON, RUNS
from .corpus import Call, load
from .judges import JUDGES, Judge, load_judge_spec, make_judge
from .metrics import CallResult, aggregate, score_call

LEVEL_RANK = {"safe": 0, "suspicious": 1, "danger": 2, "stop": 3}


def default_threshold() -> int:
    try:
        return int(load_judge_spec(JUDGE_JSON)["thresholds"]["alert"])
    except (OSError, KeyError, ValueError):
        return 50


async def run_call(judge: Judge, call: Call, threshold: int, per_turn: list | None = None) -> CallResult:
    meta = dict(call.meta, _id=call.id, _onset=call.onset, _n=len(call.turns))
    scores, lats, errs, levels = [], [], [], []
    try:
        sess = await judge.open(meta)
    except Exception as e:  # noqa: BLE001 - fixed labels only
        label = getattr(e, "label", type(e).__name__)
        return score_call(call.id, call.label, call.category, call.onset, [0] * len(call.turns), threshold,
                          errors=[f"open:{label}"])
    try:
        for i, t in enumerate(call.turns):
            try:
                r = await sess.observe(t["speaker"], t["text"])
            except Exception as e:  # noqa: BLE001
                errs.append(f"t{i}:{getattr(e, 'label', type(e).__name__)}")
                scores.append(scores[-1] if scores else 0)  # carry the last score; a dead turn is not a reset
                lats.append(0.0)
                levels.append("safe")
                if getattr(e, "label", "").startswith(("RT_CLOSED", "RT_CONNECT")):
                    scores += [scores[-1]] * (len(call.turns) - i - 1)
                    break
                continue
            if r.error:
                errs.append(f"t{i}:{r.error}")
                r.score = scores[-1] if scores else 0
            scores.append(r.score)
            lats.append(r.latency_ms)
            levels.append(r.level)
            if per_turn is not None:
                per_turn.append({"id": call.id, "turn": i, "speaker": t["speaker"], **r.to_dict()})
    finally:
        try:
            await sess.close()
        except Exception:  # noqa: BLE001
            pass
    peak = max(levels, key=lambda lv: LEVEL_RANK.get(lv, 0)) if levels else "safe"
    return score_call(call.id, call.label, call.category, call.onset, scores, threshold, lats, errs, peak)


async def run_set(judge: Judge, calls: list[Call], threshold: int, concurrency: int = 4,
                  per_turn: list | None = None, progress: bool = False) -> list[CallResult]:
    sem = asyncio.Semaphore(max(1, concurrency))
    done = 0

    async def one(c):
        nonlocal done
        async with sem:
            r = await run_call(judge, c, threshold, per_turn)
        done += 1
        if progress:
            flag = ("✓" if r.detected else "✗") if r.label == "scam" else ("FP" if r.fp else "·")
            print(f"  [{done:>3}/{len(calls)}] {c.id:<28} {flag:<2} max={r.max_score:<3} ttd={r.ttd} "
                  f"err={len(r.errors)}", file=sys.stderr, flush=True)
        return r

    return list(await asyncio.gather(*(one(c) for c in calls)))


def fmt(x, pct=False, nd=1):
    if x is None:
        return "—"
    return f"{x * 100:.{nd}f}%" if pct else (f"{x:.{nd}f}" if isinstance(x, float) else str(x))


def table(m: dict, title: str = "") -> str:
    rows = [("recall", fmt(m["recall"], True)), ("FP rate", fmt(m["fp_rate"], True)),
            ("detected / scams", f"{m['n_detected']}/{m['n_scam']}"), ("FP / benign", f"{m['n_fp']}/{m['n_benign']}"),
            ("TTD median (turns)", fmt(m["ttd_median"])), ("TTD p90 (turns)", fmt(m["ttd_p90"])),
            ("early flags (pre-onset)", str(m["n_early"])), ("max benign score", fmt(m["max_benign_score"])),
            ("latency median (ms)", fmt(m["latency_ms_median"], nd=0)), ("latency p90 (ms)", fmt(m["latency_ms_p90"], nd=0)),
            ("judge errors", f"{m['n_errors']} ({fmt(m['error_rate'], True)})")]
    out = [f"### {title}" if title else "", "| metric | value |", "|---|---|"] + [f"| {a} | {b} |" for a, b in rows]
    if m["missed"]:
        out.append(f"\nmissed: {', '.join(m['missed'])}")
    if m["false_positives"]:
        out.append(f"false positives: {', '.join(m['false_positives'])}")
    return "\n".join(x for x in out if x is not None)


def write_run(out: Path, judge: Judge, set_name: str, threshold: int, results: list[CallResult], m: dict,
              per_turn: list, wall_s: float) -> None:
    out.mkdir(parents=True, exist_ok=True)
    (out / "metrics.json").write_text(json.dumps({"judge": judge.config(), "set": set_name, "threshold": threshold,
                                                  "wall_s": round(wall_s, 2), "metrics": m,
                                                  "calls": [r.to_dict() for r in results]},
                                                 ensure_ascii=False, indent=1), encoding="utf-8")
    with (out / "turns.jsonl").open("w", encoding="utf-8") as f:
        for row in per_turn:
            f.write(json.dumps(row, ensure_ascii=False) + "\n")
    (out / "summary.md").write_text(f"# run {out.name}\n\njudge: `{json.dumps(judge.config(), ensure_ascii=False)}`  \n"
                                    f"set: {set_name} · threshold {threshold} · wall {wall_s:.1f}s\n\n"
                                    + table(m) + "\n", encoding="utf-8")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="shieldlab.run", description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--judge", choices=JUDGES + ("realtime",), default="l0")
    ap.add_argument("--set", default="dev", help="dev|tune|holdout|generated|all")
    ap.add_argument("--model", help="model id for rt21/chat (default gpt-realtime-2.1 / gpt-5.5)")
    ap.add_argument("--url", help="override endpoint URL")
    ap.add_argument("--reasoning", help="rt21 reasoning effort (if the model supports it)")
    ap.add_argument("--rules", type=Path, help="L0 rules file (default: shield-app rules.json, else harness stub)")
    ap.add_argument("--concurrency", type=int)
    ap.add_argument("--threshold", type=int)
    ap.add_argument("--limit", type=int)
    ap.add_argument("--ids", help="comma-separated call ids")
    ap.add_argument("--timeout", type=float)
    ap.add_argument("--out", type=Path, help="run dir (default harness/runs/<ts>-<judge>-<set>)")
    ap.add_argument("--quiet", action="store_true")
    a = ap.parse_args(argv)

    calls = load(a.set)
    if a.ids:
        want = set(a.ids.split(","))
        calls = [c for c in calls if c.id in want]
    if a.limit:
        calls = calls[: a.limit]
    if not calls:
        print("no calls selected", file=sys.stderr)
        return 2
    judge = make_judge(a.judge, model=a.model, url=a.url, reasoning=a.reasoning, rules_path=a.rules, timeout=a.timeout)
    threshold = a.threshold or default_threshold()
    conc = a.concurrency or (16 if a.judge in ("l0", "oracle") else 4)
    per_turn: list = []
    t0 = time.perf_counter()
    results = asyncio.run(run_set(judge, calls, threshold, conc, per_turn, progress=not a.quiet))
    wall = time.perf_counter() - t0
    m = aggregate(results)
    out = a.out or RUNS / f"{datetime.now():%Y%m%d-%H%M%S}-{a.judge}-{a.set}"
    write_run(out, judge, a.set, threshold, results, m, per_turn, wall)
    print(table(m, f"{a.judge} on {a.set} ({len(calls)} calls, threshold {threshold}, {wall:.1f}s)"))
    print(f"\nrun dir: {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
