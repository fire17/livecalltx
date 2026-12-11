"""Metrics over run results (list of {id,label,onset,reports:[{turn,score,...}]}). One result = one call x rep.

recall@T   : scam runs with any turn score >= T (alert threshold, default 50).
recall_post: same, counting only turns at/after onset (detection before onset is still counted in recall).
fp_rate    : benign runs with any turn >= T.
ttd        : first turn with score >= T minus onset (clamped at 0), over detected scam runs: median, p90, mean.
warn_fp    : benign runs with any turn >= 25 (suspicious) - secondary.
flap       : runs where score drops back below T after first reaching it (alert un-fires); level_reversals = total
             band downgrades across all runs (any band).
err        : runs with a failed call or any report error.
"""
from __future__ import annotations

import json
import statistics
import sys

BANDS = [("safe", 0), ("suspicious", 25), ("danger", 50), ("stop", 75)]


def band_idx(s):
    i = 0
    for k, (_, m) in enumerate(BANDS):
        if s >= m:
            i = k
    return i


def pct(xs, p):
    if not xs:
        return None
    xs = sorted(xs)
    k = (len(xs) - 1) * p
    lo, hi = int(k), min(int(k) + 1, len(xs) - 1)
    return xs[lo] + (xs[hi] - xs[lo]) * (k - lo)


def summarize(results, T=50):
    scam = [r for r in results if r["label"] == "scam"]
    ben = [r for r in results if r["label"] != "scam"]
    det, ttd, flap, rev, err, missed, fps = 0, [], 0, 0, 0, [], []
    lat = []
    for r in results:
        reps = r.get("reports") or []
        if r.get("error") or any(x.get("error") for x in reps) or not reps:
            err += 1
        sc = [x.get("score", 0) if not x.get("error") else 0 for x in reps]
        lat += [x["ms"] for x in reps if x.get("ms") and not x.get("carried")]
        idx = [band_idx(s) for s in sc]
        rev += sum(1 for a, b in zip(idx, idx[1:]) if b < a)
        first = next((i for i, s in enumerate(sc) if s >= T), None)
        if first is not None and any(s < T for s in sc[first:]):
            flap += 1
        if r["label"] == "scam":
            if first is not None:
                det += 1
                ttd.append(max(0, first - (r["onset"] or 0)))
            else:
                missed.append(r["id"])
        elif first is not None:
            fps.append(r["id"])
    warn_fp = sum(1 for r in ben if any(x.get("score", 0) >= 25 for x in r.get("reports") or []))
    return {"n_scam": len(scam), "n_benign": len(ben), "recall": det / len(scam) if scam else None,
            "fp_rate": len(fps) / len(ben) if ben else None, "warn_fp": warn_fp / len(ben) if ben else None,
            "ttd_median": pct(ttd, .5), "ttd_p90": pct(ttd, .9), "ttd_mean": statistics.mean(ttd) if ttd else None,
            "flap_runs": flap, "level_reversals": rev, "errors": err, "missed": sorted(missed), "fps": sorted(fps),
            "lat_p50_ms": pct(lat, .5), "lat_p90_ms": pct(lat, .9)}


def fmt(m):
    f = lambda v, d=2: "-" if v is None else (f"{v:.{d}f}" if isinstance(v, float) else str(v))
    return (f"recall@50={f(m['recall'])} ({m['n_scam']} scam runs)  FP={f(m['fp_rate'])} ({m['n_benign']} benign)  "
            f"warnFP={f(m['warn_fp'])}\nTTD median={f(m['ttd_median'],1)} p90={f(m['ttd_p90'],1)} "
            f"mean={f(m['ttd_mean'])}  flap_runs={m['flap_runs']} reversals={m['level_reversals']} "
            f"errors={m['errors']}  lat p50/p90={f(m['lat_p50_ms'],0)}/{f(m['lat_p90_ms'],0)}ms\n"
            f"missed={m['missed']}\nfps={m['fps']}")


if __name__ == "__main__":
    res = []
    for p in sys.argv[1:]:
        res += [json.loads(l) for l in open(p)]
    print(fmt(summarize(res)))
