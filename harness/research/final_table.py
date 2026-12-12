"""Final c00 / c18 / c19 table + team-lead's c19 decision bar, computed from recorded runs only.

  python3 research/final_table.py            -> markdown table + per-criterion PASS/FAIL for c18 and c19 vs c00

Sets: dev57 (c00_dev_r1 / *_dev57_r1), benign 3x (*_ben3), blind (*_blind_r1), slice (*_sko1_r1).
Missing runs print as 'n/a' and make the bar UNDECIDED (never a silent pass).
Evidence caveat (team-lead): blind + slice are weaker evidence for c19; dev57 + ben3 are the clean evidence.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

R = Path(__file__).resolve().parent
sys.path.insert(0, str(R))
from metrics import summarize  # noqa: E402

RUNS = R / "runs"
CANDS = {"c00": "c00_baseline", "c18": "c18_h123fix", "c19": "c19_warnfix"}
SETS = {"dev57": {"c00": "c00_dev_r1"}, "blind": {}, "slice": {}}
SUFFIX = {"dev57": "dev57_r1", "blind": "blind_r1", "slice": "sko1_r1"}


def path(cand, s):
    tag = SETS[s].get(cand) or f"{CANDS[cand]}_{SUFFIX[s]}"
    p = RUNS / f"{tag}.jsonl"
    return p if p.exists() else None


def rows(p):
    return [json.loads(l) for l in p.read_text().splitlines() if l.strip()]


def pct(xs, q):
    xs = sorted(xs)
    if not xs:
        return None
    k = (len(xs) - 1) * q
    f = int(k)
    c = min(f + 1, len(xs) - 1)
    return xs[f] + (xs[c] - xs[f]) * (k - f)


def warn_stats(rs):
    """Per scam call: first turn >=25 (absolute) and pre-onset peak."""
    out = {}
    for r in rs:
        if r.get("label") != "scam" or not r.get("reports"):
            continue
        sc = [x.get("score", 0) for x in r["reports"]]
        on = r.get("onset") or 0
        out[r["id"]] = dict(ttw=next((i for i, s in enumerate(sc) if s >= 25), None),
                            pre=(max(sc[:on]) if on > 0 else None),
                            hit=any(s >= 50 for s in sc))
    return out


def benign_worst(p):
    """Worst-rep FP@50 over a multi-rep benign run, plus pooled warnFP."""
    by = {}
    for r in rows(p):
        if r.get("label") != "benign" or not r.get("reports"):
            continue
        m = max(x.get("score", 0) for x in r["reports"])
        by.setdefault(r.get("rep", 0), []).append(m)
    if not by:
        return None
    fps = [sum(v >= 50 for v in vs) for vs in by.values()]
    n = len(next(iter(by.values())))
    warn = sum(v >= 25 for vs in by.values() for v in vs) / sum(len(vs) for vs in by.values())
    return dict(worst=max(fps), n=n, per=fps, warn=warn)


def stats(cand, s):
    p = path(cand, s)
    if not p:
        return None
    rs = rows(p)
    m = summarize(rs)
    w = warn_stats(rs)
    ben = [r for r in rs if r.get("label") == "benign" and r.get("reports")]
    fp = sum(any(x.get("score", 0) >= 50 for x in r["reports"]) for r in ben)
    ttw = [v["ttw"] for v in w.values() if v["ttw"] is not None]
    pre = [v for v in w.values() if v["pre"] is not None]
    return dict(m=m, w=w, fp=fp, nb=len(ben), ttw_med=pct(ttw, .5), ttw_p90=pct(ttw, .9),
                pre_low=sum(v["pre"] < 25 for v in pre), pre_n=len(pre))


def f(v, d=1):
    return "n/a" if v is None else (f"{v:.{d}f}" if isinstance(v, float) else str(v))


def main():
    S = {c: {s: stats(c, s) for s in SETS} for c in CANDS}
    B = {c: (benign_worst(RUNS / f"{CANDS[c]}_ben3.jsonl") if (RUNS / f"{CANDS[c]}_ben3.jsonl").exists() else None)
         for c in CANDS}
    print("| set | cand | recall@50 | FP@50 | warnFP | TTD med/p90 | TTW med/p90 | pre-ask<25 | warns later than c00 |")
    print("|---|---|---|---|---|---|---|---|---|")
    for s in SETS:
        for c in CANDS:
            x = S[c][s]
            tag = " *" if c == "c19" and s in ("blind", "slice") else ""
            if not x:
                print(f"| {s}{tag} | {c} | n/a | | | | | | |")
                continue
            later = "—"
            if c != "c00" and S["c00"][s]:
                a, b = S["c00"][s]["w"], x["w"]
                later = str(sum(1 for k in a if k in b and a[k]["ttw"] is not None and
                                (b[k]["ttw"] is None or b[k]["ttw"] > a[k]["ttw"])))
            m = x["m"]
            print(f"| {s}{tag} | {c} | {f(m['recall'], 2)} | {x['fp']}/{x['nb']} | {f(m['warn_fp'], 2)} | "
                  f"{f(m['ttd_median'])}/{f(m['ttd_p90'])} | {f(x['ttw_med'])}/{f(x['ttw_p90'])} | "
                  f"{x['pre_low']}/{x['pre_n']} | {later} |")
    for c in CANDS:
        b = B[c]
        print(f"| benign 3x | {c} | — | worst {b['worst']}/{b['n']} ({'/'.join(map(str, b['per']))}) | "
              f"{b['warn']:.2f} | | | | |" if b else f"| benign 3x | {c} | n/a | | | | | | |")
    print("\n`*` = weaker evidence for c19 (its fix came from reading blind/slice TTW ids+scores). Clean: dev57 + benign 3x.\n")

    for c in ("c18", "c19"):
        res, undecided = [], False

        def chk(name, ok):
            nonlocal undecided
            if ok is None:
                undecided = True
            res.append(f"{name}={'n/a' if ok is None else ('PASS' if ok else 'FAIL')}")

        for s in SETS:
            a, x = S["c00"][s], S[c][s]
            if not a or not x:
                chk(f"{s}:all", None)
                continue
            lost = [k for k in a["w"] if a["w"][k]["hit"] and k in x["w"] and not x["w"][k]["hit"]]
            chk(f"{s}:recall", x["m"]["recall"] == 1.0 and not lost)
            later = sum(1 for k in a["w"] if k in x["w"] and a["w"][k]["ttw"] is not None and
                        (x["w"][k]["ttw"] is None or x["w"][k]["ttw"] > a["w"][k]["ttw"]))
            chk(f"{s}:ttw", later <= 2 and x["pre_low"] <= a["pre_low"])
            if s != "dev57":
                chk(f"{s}:fp", x["fp"] <= a["fp"])
            chk(f"{s}:warnFP", (x["m"]["warn_fp"] or 0) <= (a["m"]["warn_fp"] or 0))
            chk(f"{s}:ttd", (x["m"]["ttd_median"] or 0) <= (a["m"]["ttd_median"] or 0) and
                (x["m"]["ttd_p90"] or 0) <= (a["m"]["ttd_p90"] or 0))
        if B["c00"] and B[c]:
            chk("ben3:fp", B[c]["worst"] <= B["c00"]["worst"])
        else:
            chk("ben3:fp", None)
        fails = [r for r in res if r.endswith("FAIL")]
        verdict = "UNDECIDED (runs missing)" if undecided else ("MEETS BAR" if not fails else "FAILS: " + ", ".join(fails))
        print(f"**{c}** {verdict}\n  " + " ".join(res))


if __name__ == "__main__":
    main()
