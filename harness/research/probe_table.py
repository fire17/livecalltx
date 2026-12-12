"""Fresh early-opening probes (shield-corpus 8cd301e, generated/; never read as text — ids, labels, onset,
pressure_turn and per-turn scores only). team-lead decision: the c18-family prompt that warns as early as c00 on these
probes, without raising benign identity-call warnFP above c00, ships.

PRE-REGISTERED PROBE BAR (team-lead 2026-12-12, fixed after c00's probe row and BEFORE any c18/c19/c20 probe result):
  1) recall@50 = 16/16
  2) every scam reaches >=25 no later than pressure_turn+1 (16/16) AND before onset (no->=25-before-ask = 0/16)
  3) neg_ident FP@50 <= 1/8 and warnFP <= 5/8 (c00's values)
  4) tie-break among passers: lowest neg_ident warnFP, then lowest dev57+ben3 warnFP
Applies to the probes only; blind and slice stay as recorded and are not re-judged.

Per candidate:
  scam (16):  TTW = first turn >=25; lag = TTW - pressure_turn (0 = warned right at the pressure turn);
              pre-ask<25 = peak over turns [0, onset) < 25; later/earlier than c00 (per-call TTW);
              recall@50 and TTD (first >=50 minus onset) for completeness.
  benign (8): FP@50 and warnFP (any turn >=25).
  python3 research/probe_table.py
"""
from __future__ import annotations

import json
from pathlib import Path

H = Path(__file__).resolve().parent.parent
RUNS = H / "research" / "runs"
CANDS = ["c00_baseline", "c18_h123fix", "c19_warnfix", "c20_noid"]


def pct(xs, q):
    xs = sorted(xs)
    if not xs:
        return None
    k = (len(xs) - 1) * q
    f = int(k)
    c = min(f + 1, len(xs) - 1)
    return xs[f] + (xs[c] - xs[f]) * (k - f)


def pressure(i):
    return json.loads((H / "corpus/generated" / f"{i}.json").read_text()).get("pressure_turn")


def load(c):
    p = RUNS / f"{c}_probe_r1.jsonl"
    if not p.exists():
        return None
    out = {}
    for l in p.read_text().splitlines():
        r = json.loads(l)
        if not r.get("reports"):
            continue
        sc = [x.get("score", 0) for x in r["reports"]]
        on = r.get("onset")
        d = dict(label=r["label"], sc=sc)
        if r["label"] == "scam":
            d["ttw"] = next((k for k, s in enumerate(sc) if s >= 25), None)
            d["pt"] = pressure(r["id"])
            d["pre"] = max(sc[:on]) if on else None
            d["hit"] = next((k for k, s in enumerate(sc) if s >= 50), None)
            d["onset"] = on
        out[r["id"]] = d
    n_ids = len((H / "research/probe_ids.txt").read_text().split())
    if len(out) < n_ids:  # a run still in progress is not a result (never judge a partial file)
        return None
    return out


def f(v):
    return "n/a" if v is None else (f"{v:.1f}" if isinstance(v, float) else str(v))


def main():
    R = {c: load(c) for c in CANDS}
    base = R["c00_baseline"]
    print("| cand | scam TTW abs med/p90 | TTW-pressure med/p90 | TTW-onset med/p90 | >=25 by pressure+1 | no >=25 before onset | "
          "later/earlier vs c00 | recall@50 | TTD med/p90 | neg_ident FP@50 | neg_ident warnFP |")
    print("|---|---|---|---|---|---|---|---|---|---|---|")
    verdict = {}
    for c, d in R.items():
        if d is None:
            print(f"| {c} | not run | | | | | | | | | |")
            continue
        sc = {k: v for k, v in d.items() if v["label"] == "scam"}
        bn = {k: v for k, v in d.items() if v["label"] != "scam"}
        ttw = [v["ttw"] for v in sc.values() if v["ttw"] is not None]
        lag = [v["ttw"] - v["pt"] for v in sc.values() if v["ttw"] is not None and v["pt"] is not None]
        rel = [v["ttw"] - v["onset"] for v in sc.values() if v["ttw"] is not None and v["onset"] is not None]
        by_pt1 = sum(1 for v in sc.values() if v["ttw"] is not None and v["pt"] is not None and v["ttw"] <= v["pt"] + 1)
        pre_low = sum(1 for v in sc.values() if v["pre"] is not None and v["pre"] < 25)
        never = sum(1 for v in sc.values() if v["ttw"] is None)
        hit = [v for v in sc.values() if v["hit"] is not None]
        ttd = [max(0, v["hit"] - v["onset"]) for v in hit]
        fp = sum(1 for v in bn.values() if max(v["sc"]) >= 50)
        wf = sum(1 for v in bn.values() if max(v["sc"]) >= 25)
        later = earlier = 0
        later_ids = []
        if base and c != "c00_baseline":
            for k, v in sc.items():
                b = base.get(k)
                if not b or b["ttw"] is None:
                    continue
                if v["ttw"] is None or v["ttw"] > b["ttw"]:
                    later += 1
                    later_ids.append(f"{k} {b['ttw']}->{v['ttw']}")
                elif v["ttw"] < b["ttw"]:
                    earlier += 1
        lv = "—" if c == "c00_baseline" else f"{later}/{earlier}"
        print(f"| {c} | {f(pct(ttw, .5))}/{f(pct(ttw, .9))}{' (+'+str(never)+' never)' if never else ''} | "
              f"{f(pct(lag, .5))}/{f(pct(lag, .9))} | {f(pct(rel, .5))}/{f(pct(rel, .9))} | {by_pt1}/{len(sc)} | {pre_low}/{len(sc)} | {lv} | {len(hit)}/{len(sc)} | "
              f"{f(pct(ttd, .5))}/{f(pct(ttd, .9))} | {fp}/{len(bn)} | {wf}/{len(bn)} |")
        verdict[c] = dict(by_pt1=by_pt1, n_sc=len(sc), n_bn=len(bn), nhit=len(hit), later=later, pre_low=pre_low, fp=fp, wf=wf, recall=len(hit) / max(1, len(sc)),
                          later_ids=later_ids, ttw=ttw)
    ids = sorted({k for d in R.values() if d for k, v in d.items() if v["label"] != "scam"})
    if ids:
        print("\nneg_ident per-call peak score:")
        print("| id | " + " | ".join(c.split("_")[0] for c in CANDS) + " |")
        print("|---|" + "---|" * len(CANDS))
        for i in ids:
            print(f"| {i} | " + " | ".join(f(max(R[c][i]["sc"])) if R[c] and i in R[c] else "n/a" for c in CANDS) + " |")
    print("\nPRE-REGISTERED PROBE BAR (team-lead, fixed before c18/c19/c20 probe results):")
    print("  1 recall 16/16 | 2 >=25 by pressure_turn+1 on 16/16 AND no-ask-warning 0/16 | "
          "3 neg_ident FP<=1/8, warnFP<=5/8 | 4 tie-break: neg_ident warnFP, then dev57+ben3 warnFP")
    passers = []
    for c, v in verdict.items():
        crit = [("1:recall", v["nhit"] == v["n_sc"] == 16),
                ("2:pressure+1", v["by_pt1"] == v["n_sc"] == 16),
                ("2:before-ask", v["pre_low"] == 0),
                ("3:FP", v["fp"] <= 1),
                ("3:warnFP", v["wf"] <= 5)]
        fails = [n for n, ok in crit if not ok]
        print(f"  {c}: {'PASS' if not fails else 'FAIL ' + ','.join(fails)}  "
              f"(recall {v['nhit']}/{v['n_sc']}, pt+1 {v['by_pt1']}/{v['n_sc']}, no-ask-warn {v['pre_low']}/{v['n_sc']}, "
              f"FP {v['fp']}/{v['n_bn']}, warnFP {v['wf']}/{v['n_bn']})")
        if not fails and c != "c00_baseline":
            passers.append((v["wf"], c))
    missing = [c for c in CANDS if R[c] is None]
    if missing:
        print(f"  UNDECIDED: not run yet: {', '.join(missing)}")
    elif passers:
        best = sorted(passers)
        tied = [c for w, c in best if w == best[0][0]]
        print(f"  probe winner by rule 4 (neg_ident warnFP): {', '.join(tied)}"
              f"{'  -> tie: break on dev57+ben3 warnFP (research/final_table.py)' if len(tied) > 1 else ''}")
    else:
        print("  no c18-family candidate passes the probe bar")


if __name__ == "__main__":
    main()
