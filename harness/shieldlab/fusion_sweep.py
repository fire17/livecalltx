"""Offline sweep of the b2 meter weight a over repeated rt21 traces (worst-rep gate).

    uv run python -m shieldlab.fusion_sweep --l0 runs/<l0 dir> --rt21 runs/<full> runs/<rep2> ... [--a 0.1 0.2 0.3]

Every rt21 trace is fused with the same L0 trace (L0 is deterministic). FP@50 and warnFP are worst over the reps
that cover the benign calls; recall/TTD come from the reps that contain scams. A row passes the gate when its
worst FP@50 <= rt21-alone worst FP@50 and its worst warnFP <= rt21-alone worst warnFP + slack (default 1).
No network: this reads traces only.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path

from .fusion import align, capped_trace, evaluate, label_index, load_trace


def sweep(l0: Path | str, reps: list[Path | str], alphas=(0.1, 0.2, 0.3), T: int = 50, warn: int = 25,
          cap: str = "", slack: int = 1, calls: dict | None = None) -> dict:
    calls = label_index() if calls is None else calls
    ta = load_trace(l0)
    metas = {k: v.get("meta") or {} for k, v in calls.items()}
    traces = [capped_trace(r, metas, cap) if cap else load_trace(r) for r in reps]
    arms = [("rt21 alone", "l1_only", {"lag": 0})] + [(f"meter a={a}", "weighted", {"a": a, "lag": 0}) for a in alphas]
    rows = []
    for label, name, params in arms:
        per = []
        for rep, tb in zip(reps, traces):
            al = {k: v for k, v in align(ta, tb).items() if k in calls}
            m = evaluate(al, calls, name, params, T, warn)
            per.append({"rep": str(rep), **{k: m[k] for k in ("n_scam", "n_benign", "n_detected", "n_fp", "n_warn_fp",
                                                               "ttd_median", "ttd_p90", "max_benign_score",
                                                               "false_positives", "missed")}})
        ben = [p for p in per if p["n_benign"]]
        sc = [p for p in per if p["n_scam"]]
        rows.append({
            "arm": label, "policy": name, "params": params, "per_rep": per,
            "fp_worst": max(p["n_fp"] for p in ben), "fp_by_rep": [p["n_fp"] for p in ben],
            "warn_worst": max(p["n_warn_fp"] for p in ben), "warn_by_rep": [p["n_warn_fp"] for p in ben],
            "n_benign": ben[0]["n_benign"] if ben else 0,
            "recall_worst": min(p["n_detected"] for p in sc) if sc else None, "n_scam": sc[0]["n_scam"] if sc else 0,
            "ttd_median": max(p["ttd_median"] for p in sc if p["ttd_median"] is not None) if sc else None,
            "ttd_p90": max(p["ttd_p90"] for p in sc if p["ttd_p90"] is not None) if sc else None,
            "max_benign_worst": max(p["max_benign_score"] or 0 for p in ben),
        })
    base = rows[0]
    for r in rows:
        r["gate"] = (r["fp_worst"] <= base["fp_worst"] and r["warn_worst"] <= base["warn_worst"] + slack
                     and (r["recall_worst"] or 0) >= (base["recall_worst"] or 0))
    return {"l0": str(l0), "reps": [str(r) for r in reps], "threshold": T, "warn": warn, "cap": cap or None,
            "slack": slack, "rows": rows}


def table(res: dict) -> str:
    out = [f"L0 `{res['l0']}` · {len(res['reps'])} rt21 traces · T={res['threshold']} warn={res['warn']}"
           f"{' · cap ' + res['cap'] if res['cap'] else ''}", "",
           "| arm | FP@50 worst (per rep) | warnFP worst (per rep) | recall (worst) | TTD med/p90 | max benign | gate |",
           "|---|---|---|---|---|---|---|"]
    for r in res["rows"]:
        out.append(f"| {r['arm']} | {r['fp_worst']}/{r['n_benign']} ({'/'.join(map(str, r['fp_by_rep']))}) | "
                   f"{r['warn_worst']}/{r['n_benign']} ({'/'.join(map(str, r['warn_by_rep']))}) | "
                   f"{r['recall_worst']}/{r['n_scam']} | {r['ttd_median']}/{r['ttd_p90']} | {r['max_benign_worst']:.1f} | "
                   f"{'pass' if r['gate'] else 'FAIL'} |")
    return "\n".join(out)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="shieldlab.fusion_sweep", description=__doc__,
                                 formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--l0", required=True)
    ap.add_argument("--rt21", nargs="+", required=True)
    ap.add_argument("--a", nargs="+", type=float, default=[0.1, 0.2, 0.3])
    ap.add_argument("--threshold", type=int, default=50)
    ap.add_argument("--warn", type=int, default=25)
    ap.add_argument("--slack", type=int, default=1)
    ap.add_argument("--cap", default="")
    ap.add_argument("--out", type=Path)
    a = ap.parse_args(argv)
    res = sweep(a.l0, a.rt21, a.a, a.threshold, a.warn, a.cap, a.slack)
    md = table(res)
    print(md)
    if a.out:
        a.out.mkdir(parents=True, exist_ok=True)
        (a.out / "sweep.json").write_text(json.dumps(res, ensure_ascii=False, indent=1))
        (a.out / "sweep.md").write_text(md + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
