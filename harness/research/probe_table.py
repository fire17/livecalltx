"""Fresh early-opening probes (shield-corpus 8cd301e, generated/; never read as text — ids, labels, onset,
pressure_turn and per-turn scores only). team-lead decision: the c18-family prompt that warns as early as c00 on these
probes, without raising benign identity-call warnFP above c00, ships.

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
    return out


def f(v):
    return "n/a" if v is None else (f"{v:.1f}" if isinstance(v, float) else str(v))


def main():
    R = {c: load(c) for c in CANDS}
    base = R["c00_baseline"]
    print("| cand | scam TTW abs med/p90 | TTW-pressure med/p90 | TTW-onset med/p90 | no >=25 before onset | "
          "later/earlier vs c00 | recall@50 | TTD med/p90 | neg_ident FP@50 | neg_ident warnFP |")
    print("|---|---|---|---|---|---|---|---|---|---|")
    verdict = {}
    for c, d in R.items():
        if d is None:
            print(f"| {c} | not run | | | | | | | | |")
            continue
        sc = {k: v for k, v in d.items() if v["label"] == "scam"}
        bn = {k: v for k, v in d.items() if v["label"] != "scam"}
        ttw = [v["ttw"] for v in sc.values() if v["ttw"] is not None]
        lag = [v["ttw"] - v["pt"] for v in sc.values() if v["ttw"] is not None and v["pt"] is not None]
        rel = [v["ttw"] - v["onset"] for v in sc.values() if v["ttw"] is not None and v["onset"] is not None]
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
              f"{f(pct(lag, .5))}/{f(pct(lag, .9))} | {f(pct(rel, .5))}/{f(pct(rel, .9))} | {pre_low}/{len(sc)} | {lv} | {len(hit)}/{len(sc)} | "
              f"{f(pct(ttd, .5))}/{f(pct(ttd, .9))} | {fp}/{len(bn)} | {wf}/{len(bn)} |")
        verdict[c] = dict(later=later, pre_low=pre_low, fp=fp, wf=wf, recall=len(hit) / max(1, len(sc)),
                          later_ids=later_ids, ttw=ttw)
    ids = sorted({k for d in R.values() if d for k, v in d.items() if v["label"] != "scam"})
    if ids:
        print("\nneg_ident per-call peak score:")
        print("| id | " + " | ".join(c.split("_")[0] for c in CANDS) + " |")
        print("|---|" + "---|" * len(CANDS))
        for i in ids:
            print(f"| {i} | " + " | ".join(f(max(R[c][i]["sc"])) if R[c] and i in R[c] else "n/a" for c in CANDS) + " |")
    if base and "c00_baseline" in verdict:
        b = verdict["c00_baseline"]
        print("\nDecision rule (team-lead): warns as early as c00 on the probes AND benign identity warnFP <= c00.")
        print("Operationalised: later-than-c00 <= 2 (same tolerance as the c19 bar), pre-ask<25 <= c00, "
              "warnFP <= c00, FP@50 <= c00, recall = 1.00.")
        for c, v in verdict.items():
            if c == "c00_baseline":
                continue
            ok = (v["later"] <= 2 and v["pre_low"] <= b["pre_low"] and v["wf"] <= b["wf"] and v["fp"] <= b["fp"]
                  and v["recall"] == 1.0)
            why = [n for n, t in [("later", v["later"] <= 2), ("pre-ask", v["pre_low"] <= b["pre_low"]),
                                  ("warnFP", v["wf"] <= b["wf"]), ("FP", v["fp"] <= b["fp"]),
                                  ("recall", v["recall"] == 1.0)] if not t]
            print(f"  {c}: {'MEETS' if ok else 'FAILS ' + ','.join(why)}"
                  f"{'  later: ' + '; '.join(v['later_ids']) if v['later_ids'] else ''}")


if __name__ == "__main__":
    main()
