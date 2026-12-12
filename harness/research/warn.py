"""Time-to-WARN (team-lead 2026-12-12): for scam calls only.
  ttw        = first turn index with score >= 25 (absolute turn, 0-based); None if never.
  ttw_rel    = ttw - onset (negative = warned BEFORE the first danger/ask turn; that is the early warning we want).
  preask_low = scam calls with onset > 0 whose peak score over turns [0, onset) is < 25 (meter stayed green before the ask).
'onset' = the corpus' first danger turn, recorded in each run row (proxy for the first ask; no call text read).
Usage: python research/warn.py A.jsonl B.jsonl [--names c00,c18]   -> per-set summary + per-call later-warn list."""
import json, statistics, sys

def pct(xs, p):
    xs = sorted(xs)
    if not xs: return None
    k = (len(xs) - 1) * p; f = int(k); c = min(f + 1, len(xs) - 1)
    return xs[f] + (xs[c] - xs[f]) * (k - f)

def load(f):
    out = {}
    for l in open(f):
        r = json.loads(l)
        if r.get("label") != "scam" or not r.get("reports"): continue
        sc = [x.get("score", 0) for x in r["reports"]]
        on = r.get("onset") or 0
        ttw = next((i for i, s in enumerate(sc) if s >= 25), None)
        pre = max(sc[:on]) if on > 0 else None
        out[(r["id"], r.get("rep", 0))] = dict(ttw=ttw, onset=on, pre=pre)
    return out

def summ(d):
    t = [v["ttw"] for v in d.values() if v["ttw"] is not None]
    rel = [v["ttw"] - v["onset"] for v in d.values() if v["ttw"] is not None]
    pre = [v for v in d.values() if v["pre"] is not None]
    return dict(n=len(d), never=sum(v["ttw"] is None for v in d.values()),
                ttw_med=pct(t, .5), ttw_p90=pct(t, .9), rel_med=pct(rel, .5), rel_p90=pct(rel, .9),
                preask_n=len(pre), preask_low=sum(v["pre"] < 25 for v in pre))

args = [a for a in sys.argv[1:] if not a.startswith("--")]
names = (sys.argv[sys.argv.index("--names") + 1].split(",") if "--names" in sys.argv else args)
A, B = load(args[0]), load(args[1])
for n, d in zip(names, (A, B)):
    s = summ(d)
    print(f"{n:8s} scam={s['n']} TTW abs med/p90={s['ttw_med']}/{s['ttw_p90']}  rel-to-onset med/p90={s['rel_med']}/{s['rel_p90']}"
          f"  never>=25={s['never']}  pre-ask peak<25: {s['preask_low']}/{s['preask_n']}")
later = [(k, A[k]["ttw"], B[k]["ttw"]) for k in A if k in B and
         (B[k]["ttw"] is None and A[k]["ttw"] is not None or
          (A[k]["ttw"] is not None and B[k]["ttw"] is not None and B[k]["ttw"] > A[k]["ttw"]))]
earlier = sum(1 for k in A if k in B and A[k]["ttw"] is not None and B[k]["ttw"] is not None and B[k]["ttw"] < A[k]["ttw"])
print(f"{names[1]} warns LATER than {names[0]} on {len(later)} calls; EARLIER on {earlier}")
for k, a, b in sorted(later): print(f"   later: {k[0]} {names[0]}={a} {names[1]}={b}")
