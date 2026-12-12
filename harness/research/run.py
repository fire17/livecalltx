"""shield-research runner: score a candidate judge config over a corpus split with the realtime client.

  # real (srv2): SHIELD_RT_HOST=<host> uv run python research/run.py --config research/candidates/c00_baseline.json \
  #              --set dev --reps 2 --conc 4 --tag c00_dev
  # plumbing:    SHIELD_RT_URL=ws://127.0.0.1:8799/v1/realtime uv run python research/run.py ... --stub

Resumable: re-running with the same --tag skips (call, rep) pairs already in research/runs/<tag>.jsonl without error.
Concurrent: --conc sessions at once (3-4 is the agreed ceiling); 429/close/timeout -> exponential back-off.
Usage: per-run totals (sessions, responses, input/output tokens from response.done.usage) appended to USAGE.md
(skipped for --stub runs, which cost nothing).
"""
from __future__ import annotations

import argparse
import asyncio
import glob
import json
import os
import random
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from rtjudge import JudgeErr, Session  # noqa: E402
from metrics import fmt, summarize  # noqa: E402

H = Path(__file__).resolve().parent.parent
R = H / "research"
SPLITS = {"dev": "corpus/*.json", "holdout": "corpus/holdout/*.json", "generated": "corpus/generated/**/*.json"}
FATAL = ("http_401", "http_403", "SHIELD_RT_HOST", "refusing", "key file")
# HOLD guard (team-lead 2026-12-12): checked before EVERY session open (incl. retries). If present, in-flight calls
# finish, no new session opens, the resume point is written and the runner exits 3.
HOLD = Path(os.environ.get("SHIELD_HOLD_FILE", "/Users/magic/Creations/livecalltxb-lab/scratch/HOLD"))


def load_calls(split):
    if split.startswith("snap:"):  # frozen corpus snapshot: corpus/snapshots/<name>.json, sha256-verified
        import hashlib
        snap = json.loads((H / "corpus/snapshots" / f"{split[5:]}.json").read_text())
        out = []
        for c in snap["calls"]:
            b = (H / "corpus" / c["path"]).read_bytes()
            if hashlib.sha256(b).hexdigest() != c["sha256"]:
                raise SystemExit(f"snapshot {split}: sha256 mismatch for {c['path']}")
            out.append(json.loads(b))
        return out
    return [json.loads(Path(f).read_text()) for f in sorted(glob.glob(str(H / SPLITS[split]), recursive=True))]


class Fatal(Exception):
    pass


async def run_call(spec, call, rep, args, sem, usage):
    rs = spec.get("_research", {})
    every, on = rs.get("report_every", 1), rs.get("report_on", "all")
    async with sem:
        for attempt in range(6):
            if HOLD.exists():
                return None  # HOLD: never open a new session
            s = Session(spec, model=args.model, reasoning=args.reasoning)
            try:
                async with s:
                    usage["sessions"] += 1
                    await s.context(call["meta"])
                    reports, last, n = [], None, len(call["turns"])
                    for i, t in enumerate(call["turns"]):
                        await s.turn(t["speaker"], t["text"])
                        due = ((i + 1) % every == 0) or i == n - 1
                        if on == "caller" and t["speaker"] != "caller" and i != n - 1:
                            due = False
                        if due:
                            last = await s.report()
                            last["turn"] = i
                            reports.append(dict(last))
                        else:  # no request this turn: the screen keeps the last verdict
                            carry = dict(last) if last else {"score": 0, "level": "safe"}
                            carry.update(turn=i, carried=True)
                            reports.append(carry)
                    return {"id": call["id"], "rep": rep, "label": call["label"], "onset": call.get("onset"),
                            "meta": call["meta"], "reports": reports, "usage": dict(s.usage)}
            except Exception as e:
                msg = f"{type(e).__name__}: {str(e)[:200]}"
                h = os.environ.get("SHIELD_RT_HOST")
                if h:  # never let the plaintext host reach logs/results
                    msg = msg.replace(h, "<host>")
                if any(f in msg for f in FATAL):
                    raise Fatal(msg) from None
                wait = min(90, 4 * 2 ** attempt) + random.random() * 3
                print(f"  ! {call['id']}#{rep} attempt {attempt + 1}: {msg} -> retry in {wait:.0f}s",
                      file=sys.stderr, flush=True)
                await asyncio.sleep(wait)
            finally:
                for k in ("responses", "input_tokens", "output_tokens", "cached_tokens"):
                    usage[k] += s.usage[k]
        return {"id": call["id"], "rep": rep, "label": call["label"], "onset": call.get("onset"),
                "meta": call["meta"], "reports": [], "error": "gave_up"}


def log_usage(tag, args, usage, n_runs, secs):
    p = R / "USAGE.md"
    if not p.exists():
        p.write_text("# Shield research: judge usage per run\n\nCounts come from the realtime client; tokens are summed "
                     "from `response.done.usage` (failed or retried sessions included).\n\n"
                     "| time | tag | set | reasoning | call-runs | sessions | responses | input tok | cached | "
                     "output tok | wall s |\n|---|---|---|---|---|---|---|---|---|---|---|\n")
    with p.open("a") as f:
        f.write(f"| {time.strftime('%Y-%m-%d %H:%M')} | {tag} | {args.set} | {args.reasoning} | {n_runs} | "
                f"{usage['sessions']} | {usage['responses']} | {usage['input_tokens']} | {usage['cached_tokens']} | "
                f"{usage['output_tokens']} | {secs:.0f} |\n")


async def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--config", required=True)
    ap.add_argument("--set", default="dev", help="dev | holdout | snap:<snapshot name>")
    ap.add_argument("--reps", type=int, default=1)
    ap.add_argument("--conc", type=int, default=4)
    ap.add_argument("--model", default="gpt-realtime-2.1")
    ap.add_argument("--reasoning", default=None, help="override; default: config _research.reasoning or minimal")
    ap.add_argument("--tag", default=None)
    ap.add_argument("--only", default=None, help="comma list of call ids")
    ap.add_argument("--ids-file", default=None, help="file with one call id per line (pinned set)")
    ap.add_argument("--stub", action="store_true", help="plumbing run against the local stub (no usage logged)")
    args = ap.parse_args()
    if args.conc > 4:
        sys.exit("conc > 4 not allowed (agreed ceiling)")
    spec = json.loads(Path(args.config).read_text())
    if args.reasoning is None:
        args.reasoning = spec.get("_research", {}).get("reasoning", "minimal")
    if args.reasoning == "none":
        args.reasoning = None
    calls = load_calls(args.set)
    if args.only:
        ids = set(args.only.split(","))
        calls = [c for c in calls if c["id"] in ids]
    if args.ids_file:
        ids = {x.strip() for x in Path(args.ids_file).read_text().split() if x.strip()}
        calls = [c for c in calls if c["id"] in ids]
        missing = ids - {c["id"] for c in calls}
        if missing:
            sys.exit(f"ids-file names calls not in {args.set}: {sorted(missing)[:5]}")
    scope = {c["id"] for c in calls}
    tag = args.tag or f"{Path(args.config).stem}__{args.set}__{time.strftime('%m%d_%H%M%S')}"
    out = R / "runs" / f"{tag}.jsonl"
    out.parent.mkdir(parents=True, exist_ok=True)
    done = []
    if out.exists():
        for line in out.read_text().splitlines():
            r = json.loads(line)
            if not r.get("error") and r.get("reports") and not any(x.get("error") for x in r["reports"]):
                done.append(r)
        out.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in done))
    have = {(r["id"], r.get("rep", 0)) for r in done}
    todo = [(c, k) for k in range(args.reps) for c in calls if (c["id"], k) not in have]
    print(f"[{tag}] {len(done)} done (resumed), {len(todo)} to run, conc={args.conc}, reasoning={args.reasoning}",
          flush=True)
    usage = {"sessions": 0, "responses": 0, "input_tokens": 0, "output_tokens": 0, "cached_tokens": 0}
    sem = asyncio.Semaphore(args.conc)
    t0 = time.time()
    results = [r for r in done if r["id"] in scope]  # resumed rows outside the pinned scope stay on disk only
    if HOLD.exists():
        print(f"HOLD present ({HOLD}) before start: 0 sessions opened; resume with the same command", flush=True)
        sys.exit(3)
    held = 0
    tasks = [asyncio.create_task(run_call(spec, c, k, args, sem, usage)) for c, k in todo]
    try:
        with out.open("a") as f:
            for coro in asyncio.as_completed(tasks):
                r = await coro
                if r is None:
                    held += 1
                    continue
                r["config"], r["set"], r["reasoning"] = Path(args.config).stem, args.set, args.reasoning
                r["t_done"] = time.strftime("%Y-%m-%dT%H:%M:%S")  # wall time the call-run finished (conc=1: exact order)
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
                f.flush()
                results.append(r)
                print(f"  {r['id']:<26}#{r['rep']} {r['label']:<6} onset={r['onset']} "
                      f"scores={[x.get('score', -1) for x in r['reports']]}", flush=True)
    except Fatal as e:
        for t in tasks:
            t.cancel()
        print(f"FATAL (not retried): {e}", flush=True)
        if not args.stub and usage["sessions"]:
            log_usage(tag + " (aborted)", args, usage, usage["sessions"], time.time() - t0)
        sys.exit(2)
    secs = time.time() - t0
    n_new = len(todo) - held
    if held:
        if not args.stub:
            log_usage(tag + " (held)", args, usage, n_new, secs)
        line = (f"{time.strftime('%Y-%m-%d %H:%M:%S')} HELD {tag}: {len(results)} rows on disk, {held} call-runs not "
                f"started; resume = same command (same --tag)\n")
        with (R / "logs" / "HOLD_RESUME.log").open("a") as f:
            f.write(line)
        print("HELD: " + line, flush=True)
        sys.exit(3)
    if not args.stub:
        log_usage(tag, args, usage, n_new, secs)
    m = summarize(results)
    print(f"\n== {tag}  ({secs:.0f}s, reasoning={args.reasoning}, runs={len(results)})")
    print(fmt(m))
    print(f"usage this invocation: {usage}")
    (R / "runs" / f"{tag}.metrics.json").write_text(json.dumps(m, indent=1))
    print(f"-> {out.relative_to(H)}")


if __name__ == "__main__":
    asyncio.run(main())
