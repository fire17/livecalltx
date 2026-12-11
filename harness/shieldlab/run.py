"""Runner: replay corpus calls turn by turn through a judge, score after every turn, print metrics.

  uv run python -m shieldlab.run --judge l0 --set dev
  SHIELD_RT_HOST=<host> uv run python -m shieldlab.run --judge rt21 --set dev --limit 5
      # srv2 route wss://$SHIELD_RT_HOST/v1/realtime; key read in place from livecalltxb-lab/.apiplan-key
  ... --judge rt21 --judge-config harness/research/candidates/X.json   # candidate judge.json (same shape)
Options: --concurrency N (default 4; l0 default 16), --limit N, --ids a,b, --threshold N, --out DIR, --quiet,
         --usage-log PATH (append a usage line; default harness/research/USAGE.md for rt21/chat).
Outputs runs/<dir>/turns.jsonl: one row per turn {id, turn, speaker, score, level, category, signals, asked,
given, now, latency_ms, error}.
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


USAGE: dict = {"sessions": 0, "responses": 0, "input_tokens": 0, "output_tokens": 0, "cached_tokens": 0}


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
        u = getattr(sess, "usage", None)
        if u:
            USAGE["sessions"] += 1
            for k in u:
                USAGE[k] = USAGE.get(k, 0) + u[k]
        try:
            await sess.close()
        except Exception:  # noqa: BLE001
            pass
    peak = max(levels, key=lambda lv: LEVEL_RANK.get(lv, 0)) if levels else "safe"
    return score_call(call.id, call.label, call.category, call.onset, scores, threshold, lats, errs, peak)


def load_checkpoint(path: Path) -> tuple[list[CallResult], list[dict]]:
    """Read a partial.jsonl checkpoint: one line per finished call {"result": CallResult, "turns": [rows]}.
    A torn last line (killed mid-write) is ignored."""
    results, rows = [], []
    if not path.exists():
        return results, rows
    for line in path.read_text(encoding="utf-8").splitlines():
        try:
            d = json.loads(line)
        except ValueError:
            continue
        results.append(CallResult(**d["result"]))
        rows.extend(d["turns"])
    return results, rows


async def run_set(judge: Judge, calls: list[Call], threshold: int, concurrency: int = 4,
                  per_turn: list | None = None, progress: bool = False,
                  checkpoint: Path | None = None) -> list[CallResult]:
    """Run calls concurrently. With `checkpoint`, every finished call is appended (result + its turn rows) as one
    flushed JSON line, so a killed run loses at most the calls in flight and can be resumed."""
    sem = asyncio.Semaphore(max(1, concurrency))
    done = 0

    async def one(c):
        nonlocal done
        async with sem:
            mine: list = []
            r = await run_call(judge, c, threshold, mine)
        if per_turn is not None:
            per_turn.extend(mine)
        if checkpoint is not None:
            with checkpoint.open("a", encoding="utf-8") as f:
                f.write(json.dumps({"result": r.to_dict(), "turns": mine}, ensure_ascii=False) + "\n")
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
    ap.add_argument("--judge-config", type=Path, help="candidate judge.json (default: app assets shield/judge.json)")
    ap.add_argument("--usage-log", type=Path, help="append usage here (default harness/research/USAGE.md for live)")
    ap.add_argument("--resume", action="store_true",
                    help="with --out DIR: skip calls already finished in DIR/partial.jsonl (a killed run's checkpoint)")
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
    spec = load_judge_spec(a.judge_config) if a.judge_config else None
    judge = make_judge(a.judge, model=a.model, url=a.url, reasoning=a.reasoning, rules_path=a.rules, timeout=a.timeout,
                       spec=spec)
    threshold = a.threshold or (int(spec["thresholds"]["alert"]) if spec and spec.get("thresholds") else
                                default_threshold())
    conc = a.concurrency or (16 if a.judge in ("l0", "oracle") else 4)
    out = a.out or RUNS / f"{datetime.now():%Y%m%d-%H%M%S}-{a.judge}-{a.set}"
    out.mkdir(parents=True, exist_ok=True)
    ckpt = out / "partial.jsonl"
    prior, per_turn = load_checkpoint(ckpt) if a.resume else ([], [])
    if not a.resume and ckpt.exists():
        ckpt.unlink()  # fresh run into an existing dir: never mix old partial results in
    have = {r.id for r in prior}
    todo = [c for c in calls if c.id not in have]
    if prior:
        print(f"resume: {len(prior)} calls from {ckpt}, {len(todo)} to run", file=sys.stderr)
    t0 = time.perf_counter()
    results = prior + asyncio.run(run_set(judge, todo, threshold, conc, per_turn, progress=not a.quiet,
                                          checkpoint=ckpt))
    wall = time.perf_counter() - t0
    order = {c.id: i for i, c in enumerate(calls)}
    results = sorted((r for r in results if r.id in order), key=lambda r: order[r.id])
    m = aggregate(results)
    write_run(out, judge, a.set, threshold, results, m, per_turn, wall)
    print(table(m, f"{a.judge} on {a.set} ({len(calls)} calls, threshold {threshold}, {wall:.1f}s)"))
    print(f"\nrun dir: {out}")
    if USAGE["sessions"]:
        (out / "usage.json").write_text(json.dumps(USAGE), encoding="utf-8")
        log = a.usage_log or (RUNS.parent / "research" / "USAGE.md")
        # shield-research's table format:
        # | time | tag | set | reasoning | call-runs | sessions | responses | input tok | cached | output tok | wall s |
        line = (f"| {datetime.now():%Y-%m-%d %H:%M} | lab:{a.judge}:{out.name} | {a.set} | {a.reasoning or 'default'} "
                f"| {len(calls)} | {USAGE['sessions']} | {USAGE['responses']} | {USAGE['input_tokens']} "
                f"| {USAGE['cached_tokens']} | {USAGE['output_tokens']} | {wall:.0f} |\n")
        with log.open("a", encoding="utf-8") as f:
            f.write(line)
        print("usage: " + line.strip())
    return 0


if __name__ == "__main__":
    sys.exit(main())
