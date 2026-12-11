"""Offline gate for shield-app's b3 `password_request` rule (commit 3285fa3) vs the p1 rules (60c6b3f).

Usage (from harness/):  PYTHONPATH=.:l0 uv run python l0/gate_password.py [--weights 25 20 15 10]
Limit (team-lead): <=1 extra benign FP@50 and no lost scam on dev-v3 and dev-v4; holdouts are report-only.
"""
import argparse
import copy
import json
import subprocess
import sys
from pathlib import Path

from shieldlab import REPO
from shieldlab.corpus import load
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate

sys.path.insert(0, str(Path(__file__).resolve().parent))
from propose_engine_b3 import gate, run  # noqa: E402

BASE_REV, CAND_REV = "60c6b3f", "3285fa3"
RULES_PATH = "app/src/main/assets/shield/rules.json"
SETS = ["snap:dev-v3", "snap:dev-v4", "snap:holdout-v2", "snap:holdout-v2-blind"]
GATED = {"snap:dev-v3", "snap:dev-v4"}


def at(rev):
    return json.loads(subprocess.check_output(["git", "-C", str(REPO), "show", f"{rev}:{RULES_PATH}"]))


def with_weight(d, w):
    d = copy.deepcopy(d)
    for r in d["rules"]:
        if r["id"] == "password_request":
            r["weight"] = w
    return d


def row(name, s, res, warn_n):
    m = aggregate(res)
    return (f"| {name} | {s[5:]} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{m['n_benign']} | "
            f"{warn_n}/{m['n_benign']} | {m['ttd_median']}/{m['ttd_p90']} |")


def warn_count(res, peaks, T=25):
    return sum(1 for r in res if r.label != "scam" and peaks[r.id] >= T)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--weights", nargs="+", type=int, default=[25, 20, 15, 10])
    a = ap.parse_args()
    base_d, cand_d = at(BASE_REV), at(CAND_REV)
    variants = [("base p1 (60c6b3f)", base_d)] + [(f"pw w={w}", with_weight(cand_d, w)) for w in a.weights]
    print("| variant | set | recall | FP@50 | warn@25 | TTD med/p90 |\n|---|---|---|---|---|---|")
    notes = []
    for s in SETS:
        calls = load(s)
        base_res, base_pk = run(P.parse(base_d), calls)
        for name, d in variants:
            res, pk = run(P.parse(d), calls) if d is not base_d else (base_res, base_pk)
            print(row(name, s, res, warn_count(res, pk)))
            if d is base_d:
                continue
            b = {r.id: r for r in base_res}
            bad = gate(base_res, res)
            gained = [r.id for r in res if r.label == "scam" and r.detected and not b[r.id].detected]
            faster = [r.id for r in res if r.label == "scam" and r.detected and b[r.id].detected
                      and r.ttd is not None and b[r.id].ttd is not None and r.ttd < b[r.id].ttd]
            new_fp = [x.split()[1] for x in bad if x.startswith("newFP")]
            hard = [x for x in bad if not x.startswith("newFP")]
            verdict = "-" if s not in GATED else ("PASS" if len(new_fp) <= 1 and not hard else "FAIL")
            moved = {r.id: (base_pk[r.id], pk[r.id]) for r in res if pk[r.id] != base_pk[r.id]}
            notes.append(f"- {name} / {s[5:]} [{verdict}]: newFP {new_fp} · hard {hard} · gained {gained} · "
                         f"faster {faster} · moved {json.dumps(moved, ensure_ascii=False)}")
    print("\n" + "\n".join(notes))


if __name__ == "__main__":
    main()
