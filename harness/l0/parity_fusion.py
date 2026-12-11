"""Parity check: the phone's Fusion.kt (as shipped) vs the gate model gate_f1.fuse_call(f1=True) (F1-core + stale guard).

KFusion below is a line-by-line Python mirror of app/src/main/java/com/fire17/livecalltx/shield/Fusion.kt (b5):
  - l0(a): critical latches; L0 kept as the call PEAK (`a.critical || a.score >= l0.score`), kinds from that assessment
  - judge(v): EMA alpha 0.5, verdictTurn = turns;  committed(): turns++  (Shield.kt: committed() before fusion.l0(a))
  - judgeLive = ema != null && turns - verdictTurn <= STALE_TURNS (3)
  - blended = 100 if critical; L0 if !live; else round(0.3*L0 + 0.7*round(ema))
  - score = max(blended, L0) if !critical && l0.kinds ∩ CORE_REQUESTS else blended
Kinds = kinds of the engine's ACTIVE rules (ShieldEngine.assess: boosters only with a primary; outgoingKnown-ignored kinds out).
The gate model uses per-turn L0 (not peak) and every fired CORE rule; this script measures where that matters.

Run: cd harness && PYTHONPATH=.:l0 uv run python l0/parity_fusion.py [--rev 83f8e02] [--kotlin REV_OR_PATH]
  --kotlin: also static-check that Fusion.kt at that git rev (or path) still has the F1-core line, the stale guard and
            no general STOP floor; prints the facts it found.
"""
from __future__ import annotations

import argparse
import math
import re
import subprocess
import sys
from pathlib import Path

import gate_f1 as G
from shieldlab import REPO, RUNS
from shieldlab.corpus import load
from shieldlab.judges import phone_l0 as P

FUSION_KT = "app/src/main/java/com/fire17/livecalltx/shield/Fusion.kt"
CORE = {"code_request", "card_request", "remote_access", "payment", "money_request"}
STALE, A, ALPHA = 3, 0.3, 0.5


def kround(x: float) -> int:
    """Kotlin Double.roundToInt() = Math.round = floor(x + 0.5) (Python round() is banker's)."""
    return math.floor(x + 0.5)


class KFusion:
    def __init__(self):
        self.l0s, self.l0k, self.ema, self.crit, self.turns, self.vturn = 0, frozenset(), None, False, 0, 0

    def committed(self):
        self.turns += 1

    def l0(self, score: int, critical: bool, kinds: frozenset) -> int:
        if critical:
            self.crit = True
        if critical or score >= self.l0s:
            self.l0s, self.l0k = score, kinds
        return self.fuse()

    def judge(self, s: float) -> int:
        s = min(max(s, 0), 100)
        self.ema = s if self.ema is None else self.ema + ALPHA * (s - self.ema)
        self.vturn = self.turns
        return self.fuse()

    def live(self):
        return self.ema is not None and self.turns - self.vturn <= STALE

    def fuse(self) -> int:
        live = self.live()
        js = kround(self.ema) if live else 0
        if self.crit:
            b = 100
        elif not live:
            b = min(max(self.l0s, 0), 100)
        else:
            b = min(max(kround(A * self.l0s + (1 - A) * js), 0), 100)
        return max(b, self.l0s) if (not self.crit and self.l0k & CORE) else b


def active_kinds(e: P.Engine, ctx: dict) -> frozenset:
    """Kinds of ShieldEngine.assess's `active` list (mirrors phone_l0.Engine.assess)."""
    ok = e.r.outgoing_known if (ctx.get("direction") == "outgoing" and ctx.get("known") is True) else None
    fired = [r for r in e.fired.values() if not (ok is not None and r.kind in ok.ignore_kinds)]
    prim = any(not r.booster for r in fired)
    return frozenset(r.kind for r in fired if prim or not r.booster)


def k_trace(rules, call, judge: dict | None) -> list[int]:
    e, ctx, f, out = P.Engine(rules), P.context_of(call.meta), KFusion(), []
    for i, t in enumerate(call.turns):
        a = e.on_turn(t["speaker"], t["text"], ctx)
        f.committed()
        pre = f.l0(a.score, a.critical, active_kinds(e, ctx))
        v = None if judge is None else judge.get(i)
        post = f.judge(v) if v is not None else pre
        out.append(max(pre, post))
    return out


def compare(rules, calls, judge_all: dict | None, T=50):
    diffs, fp_k, fp_g, det_k, det_g = [], 0, 0, 0, 0
    for c in calls:
        j = None if judge_all is None else judge_all.get(c.id)
        if judge_all is not None and j is None:
            continue
        g = G.fuse_call(G.l0_trace(rules, c, G.REQ_CORE), j, True)
        k = k_trace(rules, c, j)
        if g != k:
            diffs.append((c.id, c.label, max(g), max(k), next(i for i, (x, y) in enumerate(zip(g, k)) if x != y)))
        hit = lambda tr: any(x >= T for x in tr[c.onset:]) if c.is_scam else any(x >= T for x in tr)  # noqa: E731
        if c.is_scam:
            det_g += hit(g); det_k += hit(k)
        else:
            fp_g += hit(g); fp_k += hit(k)
    return diffs, (det_g, fp_g), (det_k, fp_k)


def static_check(src: str) -> dict:
    return {
        "f1_core_floor": bool(re.search(r"kinds\.any\s*\{\s*it in CORE_REQUESTS\s*\}\)\s*max\(blended", src)),
        "core_set": sorted(re.findall(r'"(\w+)"', (re.search(r"CORE_REQUESTS\s*=\s*setOf\(([^)]*)\)", src) or [None, ""])[1])),
        "stale_guard": bool(re.search(r"turns\s*-\s*verdictTurn\s*<=\s*STALE_TURNS", src)) and "STALE_TURNS = 3" in src,
        "stop_floor_present": bool(re.search(r"Level\.STOP\.from\)?\s*\)?\s*max\(blended,\s*Level\.STOP\.from", src))
        or "max(blended, Level.STOP.from)" in src,
        "l0_weight_0.3": "L0_WEIGHT = 0.3" in src,
        "peak_l0": "a.critical || a.score >= l0.score" in src,
    }


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--rev", default="83f8e02", help="rules.json rev (b5)")
    ap.add_argument("--kotlin", default="", help="git rev or path of Fusion.kt to static-check")
    a = ap.parse_args(argv)
    if a.kotlin:
        p = Path(a.kotlin)
        src = p.read_text() if p.exists() else subprocess.run(["git", "-C", str(REPO), "show", f"{a.kotlin}:{FUSION_KT}"],
                                                               capture_output=True, text=True, check=True).stdout
        facts = static_check(src)
        ok = facts["f1_core_floor"] and facts["stale_guard"] and not facts["stop_floor_present"] and \
            facts["core_set"] == sorted(CORE) and facts["l0_weight_0.3"]
        print(f"Fusion.kt @ {a.kotlin}: {'PARITY-OK' if ok else 'PARITY-FAIL'} {facts}")
    rules = G.rules_at(a.rev)
    runs = [("full", "20261211-rt21-devv1-lab")] + [(f"r{i}", f"20261211-rt21-devv1-benign-r{i}") for i in (1, 2, 3)]
    dev1 = load("snap:dev-v1")
    for name, d in runs:
        J = G.load_judge(RUNS / d)
        diffs, g, k = compare(rules, dev1, J)
        print(f"dev-v1 {name}: gate det/FP {g}  kotlin-mirror det/FP {k}  per-turn diffs {len(diffs)} {diffs[:6]}")
    J = G.load_judge(RUNS / "20261211-rt21-f1check")
    diffs, g, k = compare(rules, load("snap:dev-v5"), J)
    print(f"f1check (8 benign, rt21): gate FP {g[1]} kotlin FP {k[1]} diffs {diffs}")
    for snap in ("dev-v3", "dev-v4", "dev-v5"):
        diffs, g, k = compare(rules, load(f"snap:{snap}"), None)
        print(f"{snap} no judge: gate det/FP {g} kotlin det/FP {k} diffs {len(diffs)} {diffs[:6]}")


if __name__ == "__main__":
    sys.exit(main())
