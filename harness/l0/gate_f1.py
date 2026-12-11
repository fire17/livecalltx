"""F1/F2 fusion gate (team-lead 2026-12-11, after Tami's b3 live miss).

Phone fusion today (app/.../shield/Fusion.kt, b2..b5): critical -> 100; no judge -> L0; else
round(0.3*L0 + 0.7*EMA(judge)), EMA alpha 0.5.
  F1  fused = max(blend, L0) while L0 has a REQUEST-kind hit; the judge is ignored (-> L0) while missing/stale.
  F2  commit the pending partial when the other side speaks / a new item starts; after-ask rules see the other
      side's latest peeked ask. The corpus replays WHOLE committed turns, so F2 is the identity here by construction
      (every ask is already committed before the next speaker) -- it is FP-neutral on the corpus; its effect is
      live-only (Tami's call), covered by scratch/replay_tami.py.

Judge traces: rt21 per-turn traces exist for snap:dev-v1 only (lab full run + 3 benign repeats). dev-v3/v4/v5 have
no rt21 traces (live sessions held at 0), so there we report the JUDGE-INDEPENDENT part exactly:
  floorFP  benign calls where F1's floor alone (L0 >= T with a request-kind hit active) reaches T
           -> an upper bound on F1-added FPs (some of these may already be FPs under the blend)
  floorDet scams detected by the floor alone (+ critical pins) -> a lower bound on F1 recall
Run: cd harness && PYTHONPATH=.:l0 uv run python l0/gate_f1.py
"""
from __future__ import annotations

import argparse
import json
import subprocess
from pathlib import Path

from shieldlab import REPO, RULES_JSON, RUNS
from shieldlab.corpus import load
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate, score_call

A = 0.3
ALPHA = 0.5
REQ_CORE = frozenset({"code_request", "card_request", "remote_access", "payment", "money_request"})
REQ_WIDE = REQ_CORE | {"id_request", "install"}
REVS = {"b4": "4e04dd9", "b5": "83f8e02"}


def rules_at(rev: str) -> P.Rules:
    rel = RULES_JSON.relative_to(REPO).as_posix()
    src = subprocess.run(["git", "-C", str(REPO), "show", f"{rev}:{rel}"], check=True, capture_output=True,
                         text=True).stdout
    return P.parse(json.loads(src))


AUTH_KINDS = frozenset({"urgency", "secrecy", "authority"})
AUTH_KINDS_T = AUTH_KINDS | {"threat"}


def b6_ok(r, e, ctx, score, warn_seen, narrow: frozenset) -> bool:
    """b6 narrowing (team-lead 2026-12-11), each switchable:
      card    card_request floors only when context is unknown/hidden and no @warning phrase has been heard
      pay     payment_request floors only with an urgency/secrecy/authority kind active
      remote  remote_app floors only at L0 >= danger+5"""
    if "card" in narrow and r.id == "card_request":
        return (ctx["known"] is not True or ctx["kind"] == "hidden") and not warn_seen
    if "cardw" in narrow and r.id == "card_request":
        return not warn_seen
    if "payt" in narrow and r.id == "payment_request":
        return any(x.kind in AUTH_KINDS_T for x in e.fired.values())
    if "pay" in narrow and r.id == "payment_request":
        return any(x.kind in AUTH_KINDS for x in e.fired.values())
    if "remote" in narrow and r.id == "remote_app":
        return score >= e.r.bands["danger"] + 5
    return True


def l0_trace(rules: P.Rules, call, req: frozenset, narrow: frozenset = frozenset()):
    """Per turn: (L0 score, critical, sorted request-kind rule ids active so far that may floor)."""
    e, ctx, out = P.Engine(rules), P.context_of(call.meta), []
    warn = P.Matcher(list(rules.raw.get("guards", {}).get("warning", []))) if narrow else None
    warn_seen = False
    for t in call.turns:
        a = e.on_turn(t["speaker"], t["text"], ctx)
        if warn is not None and P.SPEAKER[t["speaker"]] == "far":
            warn_seen |= any(warn.matches(s) for s in P.sentences(t["text"]))
        out.append((a.score, a.critical, sorted(r.id for r in e.fired.values()
                                                if r.kind in req and b6_ok(r, e, ctx, a.score, warn_seen, narrow))))
    return out


def load_judge(run_dir: Path) -> dict[str, dict[int, float | None]]:
    out: dict[str, dict[int, float | None]] = {}
    for line in (run_dir / "turns.jsonl").read_text(encoding="utf-8").splitlines():
        if line.strip():
            r = json.loads(line)
            out.setdefault(r["id"], {})[int(r["turn"])] = None if r.get("error") else float(r.get("score") or 0)
    return out


def fuse_call(l0, judge: dict[int, float | None] | None, f1: bool, stale_turns: int = 3) -> list[int]:
    """Per-turn shown score, mirroring Fusion.kt. Each turn: L0 commit (judge EMA from earlier verdicts), then the
    judge verdict for this turn; the turn's value is the max of the two states (the meter shows both)."""
    ema, last_v, crit, out = None, None, False, []

    def one(l, req):
        if crit:
            return 100
        live = ema is not None and not (f1 and (last_v is None or i - last_v > stale_turns))
        if not live:
            return l
        b = round(A * l + (1 - A) * ema)
        return max(b, l) if (f1 and req) else b

    for i, (l, c, req) in enumerate(l0):
        crit |= c
        pre = one(l, req)
        v = None if judge is None else judge.get(i)
        if v is not None:
            ema = v if ema is None else ema + ALPHA * (v - ema)
            last_v = i
        out.append(max(pre, one(l, req)))
    return out


def evaluate(calls, traces, judge, f1, T=50, warn=25):
    res, warn_fp = [], 0
    for c in calls:
        j = None if judge is None else judge.get(c.id)
        if judge is not None and j is None:
            continue
        s = fuse_call(traces[c.id], j, f1)
        res.append(score_call(c.id, c.label, c.category, c.onset, s, T))
        warn_fp += (not c.is_scam) and max(s) >= warn
    m = aggregate(res)
    m["n_warn_fp"] = warn_fp
    return m, res


def floor_only(calls, traces, T=50, warn=25):
    """Judge-independent F1 floor: the score F1 guarantees = 100 if critical else (L0 if request-kind active else 0)."""
    fp, wfp, det, why = [], [], 0, {}
    for c in calls:
        s = [100 if any(x[1] for x in traces[c.id][:i + 1]) else (l if req else 0)
             for i, (l, _, req) in enumerate(traces[c.id])]
        r = score_call(c.id, c.label, c.category, c.onset, s, T)
        if c.is_scam:
            det += r.detected
        else:
            if r.fp:
                k = r.first_alert
                fp.append(c.id)
                why[c.id] = (traces[c.id][k][0], traces[c.id][k][2], k)
            if max(s) >= warn:
                wfp.append(c.id)
    n_s = sum(c.is_scam for c in calls)
    return {"floor_fp": fp, "floor_warn": wfp, "floor_det": det, "n_scam": n_s,
            "n_benign": len(calls) - n_s, "why": why}


NARROWS = {"none": frozenset(), "card": frozenset({"card"}), "pay": frozenset({"pay"}),
           "remote": frozenset({"remote"}), "b6": frozenset({"card", "pay", "remote"}),
           "cardw": frozenset({"cardw"}), "payt": frozenset({"payt"}),
           "b6r": frozenset({"cardw", "payt", "remote"}),
           "b6a": frozenset({"cardw", "remote"})}  # b6 as APPROVED (team-lead 2026-12-11): card w/o @warning + remote >=55; pay dropped


def check_run(rules, snap: str, judge_dir: Path, narrow: frozenset = frozenset()):
    """Per call of a (partial) rt21 run: max of rt21 alone, b4 fusion, F1 fusion."""
    calls = {c.id: c for c in load(f"snap:{snap}")}
    J = load_judge(judge_dir)
    out = []
    for cid, j in J.items():
        c = calls[cid]
        tr = l0_trace(rules, c, REQ_CORE, narrow)
        b, f = fuse_call(tr, j, False), fuse_call(tr, j, True)
        out.append((cid, c.label, max(v for v in j.values() if v is not None), max(x[0] for x in tr), max(b), max(f)))
    return out


def b6_gate(rules, snaps=("dev-v1", "dev-v3", "dev-v4", "dev-v5"), T=50):
    """For each narrowing: floor-only FP/det and lost floor-detections vs core F1 (no-lost-scam check)."""
    res = {}
    for snap in snaps:
        calls = load(f"snap:{snap}")
        base = None
        for name, nar in NARROWS.items():
            tr = {c.id: l0_trace(rules, c, REQ_CORE, nar) for c in calls}
            f = floor_only(calls, tr, T)
            det = set()
            for c in calls:
                if c.is_scam:
                    s = [100 if any(x[1] for x in tr[c.id][:i + 1]) else (l if req else 0)
                         for i, (l, _, req) in enumerate(tr[c.id])]
                    if score_call(c.id, c.label, c.category, c.onset, s, T).detected:
                        det.add(c.id)
            if base is None:
                base = det
            res[(snap, name)] = {"floor_fp": f["floor_fp"], "floor_det": len(det), "n_scam": f["n_scam"],
                                 "n_benign": f["n_benign"], "lost_vs_core": sorted(base - det)}
    return res


def row(name, m):
    return (f"| {name} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{m['n_benign']} | {m['n_warn_fp']} | "
            f"{m['ttd_median']}/{m['ttd_p90']} | {', '.join(sorted(m['false_positives']))} |")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(RUNS / "20261211-gate-f1"))
    args = ap.parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    md = ["# F1/F2 fusion gate (a=0.3, T=50, warn 25)", "",
          "F2 is the identity on whole-turn corpus replay (see module doc); numbers below are F1.", ""]
    report = {}
    for tag, rev in REVS.items():
        rules = rules_at(rev)
        for reqname, req in (("core", REQ_CORE), ("wide", REQ_WIDE)):
            # dev-v1: full simulation on real rt21 traces (lab full run + 3 benign repeats)
            dv1 = load("snap:dev-v1")
            tr = {c.id: l0_trace(rules, c, req) for c in dv1}
            md += [f"## rules {tag} ({rev}), request kinds = {reqname} {sorted(req)}", "",
                   "### snap:dev-v1 with real rt21 traces", "",
                   "| run | recall | FP@50 | warnFP | TTD med/p90 | FP ids |", "|---|---|---|---|---|---|"]
            for jname in ("20261211-rt21-devv1-lab", "20261211-rt21-devv1-benign-r1",
                          "20261211-rt21-devv1-benign-r2", "20261211-rt21-devv1-benign-r3"):
                jd = RUNS / jname
                if not jd.exists():
                    continue
                J = load_judge(jd)
                for f1 in (False, True):
                    m, _ = evaluate(dv1, tr, J, f1)
                    md.append(row(f"{jname.split('-', 1)[1]} {'F1' if f1 else 'b4-fusion'}", m))
                    report[f"{tag}/{reqname}/dev-v1/{jname}/{'f1' if f1 else 'base'}"] = {
                        k: m[k] for k in ("n_detected", "n_scam", "n_fp", "n_benign", "n_warn_fp", "ttd_median",
                                          "ttd_p90", "false_positives")}
            md.append("")
            # dev-v3/v4/v5: judge-independent F1 floor
            md += ["### judge-independent F1 floor (no rt21 traces for these sets)", "",
                   "| set | floorFP@50 | floorWarn | floor-guaranteed det | floorFP ids (L0, request rules, turn) |",
                   "|---|---|---|---|---|"]
            for snap in ("dev-v1", "dev-v3", "dev-v4", "dev-v5"):
                calls = load(f"snap:{snap}")
                tr2 = tr if snap == "dev-v1" else {c.id: l0_trace(rules, c, req) for c in calls}
                f = floor_only(calls, tr2)
                ids = "; ".join(f"{i} ({f['why'][i][0]}, {'+'.join(f['why'][i][1])}, t{f['why'][i][2]})"
                                for i in f["floor_fp"])
                md.append(f"| {snap} | {len(f['floor_fp'])}/{f['n_benign']} | {len(f['floor_warn'])} | "
                          f"{f['floor_det']}/{f['n_scam']} | {ids} |")
                report[f"{tag}/{reqname}/{snap}/floor"] = {k: f[k] for k in ("floor_fp", "floor_warn", "floor_det",
                                                                             "n_scam", "n_benign")}
            md.append("")
    (out / "metrics.json").write_text(json.dumps(report, ensure_ascii=False, indent=1), encoding="utf-8")
    (out / "summary.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n".join(md))


if __name__ == "__main__":
    main()
