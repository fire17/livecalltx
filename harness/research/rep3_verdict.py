"""Per-run probe-bar check for the 3-run repeat (c18 vs c00) + team-lead's 2026-12-12 decision rule.

  python3 research/rep3_verdict.py

Per run, against the PRE-REGISTERED probe bar (b4473b5):
  1 recall 16/16 · 2 >=25 by pressure_turn+1 on 16/16 AND no >=25-before-ask 0/16 · 3 neg_ident FP<=1/8, warnFP<=5/8
team-lead's rule (applied mechanically):
  A) c00 has >=1 rule-2 miss in its 3 runs, OR warns late on the same call c18 missed
     -> RUN VARIANCE: accept b9; rule 2 becomes ">=2/3 runs".
  B) c00 passes rule 2 on 3/3 AND c18's misses are only scam_open_16
     -> ask shield-corpus for 4 more openings in that family; run c18 x3 on them; team-lead decides on b10.
  otherwise -> report to team-lead (outside the pre-agreed branches).
Incomplete runs (fewer than 24 calls in a rep) are reported as not run, never judged.
"""
from __future__ import annotations

import json
from pathlib import Path

H = Path(__file__).resolve().parent.parent
G = H / "corpus" / "generated"
N_IDS = len((H / "research" / "probe_ids.txt").read_text().split())
PT = {}


def pressure(i):
    if i not in PT:
        PT[i] = json.loads((G / f"{i}.json").read_text())["pressure_turn"]
    return PT[i]


def runs(tag):
    p = H / "research" / "runs" / f"{tag}.jsonl"
    if not p.exists():
        return {}
    by = {}
    for l in p.read_text().splitlines():
        if l.strip():
            r = json.loads(l)
            if r.get("reports"):
                by.setdefault(r.get("rep", 0), []).append(r)
    out = {}
    for rep in range(3):
        rs = by.get(rep, [])
        if len(rs) < N_IDS:
            out[rep] = None
            continue
        sc = [r for r in rs if r["label"] == "scam"]
        bn = [r for r in rs if r["label"] != "scam"]
        miss, late = [], []
        rec = pre = 0
        for r in sc:
            s = [x.get("score", 0) for x in r["reports"]]
            ttw = next((k for k, v in enumerate(s) if v >= 25), None)
            rec += any(v >= 50 for v in s)
            pre += max(s[:r["onset"]]) < 25
            if ttw is None or ttw > pressure(r["id"]) + 1:
                miss.append(f"{r['id']}(first>=25 t{ttw}, pt {pressure(r['id'])})")
            late.append((r["id"], ttw))
        fp = sum(max(x.get("score", 0) for x in r["reports"]) >= 50 for r in bn)
        wf = sum(max(x.get("score", 0) for x in r["reports"]) >= 25 for r in bn)
        out[rep] = dict(rec=rec, n=len(sc), pt1=len(sc) - len(miss), pre=pre, fp=fp, wf=wf, nb=len(bn),
                        miss=miss, ttw=dict(late),
                        ok=rec == len(sc) == 16 and not miss and pre == 0 and fp <= 1 and wf <= 5)
    return out


def main():
    R = {c: runs(f"{c}_probe_rep3") for c in ("c18_h123fix", "c00_baseline")}
    print("| cand | run | recall | >=25 by pt+1 | no >=25 before ask | FP@50 | warnFP | bar | rule-2 misses |")
    print("|---|---|---|---|---|---|---|---|---|")
    for c, rr in R.items():
        for rep in range(3):
            v = rr.get(rep)
            if not v:
                print(f"| {c} | rep{rep} | not run | | | | | | |")
                continue
            print(f"| {c} | rep{rep} | {v['rec']}/{v['n']} | {v['pt1']}/{v['n']} | {v['pre']}/{v['n']} | "
                  f"{v['fp']}/{v['nb']} | {v['wf']}/{v['nb']} | {'PASS' if v['ok'] else 'FAIL'} | "
                  f"{', '.join(v['miss']) or '—'} |")
    c18, c00 = R["c18_h123fix"], R["c00_baseline"]
    if any(v is None for v in list(c18.values()) + list(c00.values())) or len(c00) < 3:
        print("\nDECISION: UNDECIDED (c00 or c18 runs incomplete)")
        return
    c18_missed = sorted({m.split("(")[0] for v in c18.values() for m in v["miss"]})
    c00_r2_fail = sum(1 for v in c00.values() if v["miss"])
    same_late = []
    for cid in c18_missed:
        for rep, v in c00.items():
            t = v["ttw"].get(cid)
            if t is None or t > pressure(cid) + 1:
                same_late.append(f"{cid} rep{rep}")
    print(f"\nc18 rule-2 misses: {sum(1 for v in c18.values() if v['miss'])}/3 runs on {c18_missed or 'none'}; "
          f"c00 rule-2 failing runs: {c00_r2_fail}/3; c00 late on c18's missed call(s): {same_late or 'none'}")
    if c00_r2_fail >= 1 or same_late:
        print("DECISION (team-lead rule A): RUN VARIANCE -> accept b9; record rule 2 as needing >=2/3 runs.")
    elif c00_r2_fail == 0 and c18_missed == ["scam_open_16"]:
        print("DECISION (team-lead rule B): c00 passes 3/3, c18 misses only scam_open_16 -> request 4 more openings "
              "in that family from shield-corpus; run c18 x3; team-lead decides on b10.")
    else:
        print("DECISION: outside the pre-agreed branches -> report to team-lead.")


if __name__ == "__main__":
    main()
