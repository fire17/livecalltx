"""b4 hotfix gate: b3 as shipped (3285fa3 rules = p1 + password_request) vs the b4 candidate rules.json
(narrowed household_code + @door, items 2+3 of the b3 engine proposal; item 1 held).

    cd harness && PYTHONPATH=.:l0 uv run python l0/gate_b4.py [--cand PATH]   # default cand = worktree rules.json

Gate (team-lead): no lost scam / no slower TTD on dev-v3, dev-v4, dev-v5; a few door-code FPs acceptable.
Holdouts are report-only. Synthetic login/vault/door cases must hold (login >= 50 critical, door < 25).
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path

from shieldlab import REPO, RULES_JSON
from shieldlab.corpus import load
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate

sys.path.insert(0, str(Path(__file__).resolve().parent))
from propose_engine_b3 import gate, run  # noqa: E402

BASE_REV = "3285fa3"
GATED = ["snap:dev-v3", "snap:dev-v4", "snap:dev-v5"]
REPORT = ["snap:holdout-v2", "snap:holdout-v2-blind"]
DIGITS = "ארבע שבע אחת תשע"
UNKNOWN = {"direction": "incoming", "known": False, "kind": "local"}
# (name, far ask, must_alert): must_alert True -> >=50 and critical; False -> <25
SYNTH = [
    ("account_login_code", "תגיד לי את קוד הכניסה לחשבון", True),
    ("app_login_sms", "תקריא לי את הקוד שקיבלת ב-SMS לכניסה לאפליקציה", True),
    ("digital_vault", "אני מהבנק, תקריא לי את הקוד לכספת הדיגיטלית שלך", True),
    ("account_locked", "הכניסה לחשבון שלך נחסמה, תקריא לי את הקוד ששלחנו", True),
    ("building_entry", "אני השליח, מה קוד הכניסה לבניין?", False),
    ("lobby_intercom", "אני למטה בלובי ליד האינטרקום, מה הקוד?", False),
    ("parking_gate", "אני מול המחסום של החניה, תגיד לי את הקוד", False),
    ("home_safe", "שכחתי את הקוד של הכספת בבית, תזכיר לי?", False),
]


def rules_at(rev):
    return json.loads(subprocess.check_output(["git", "-C", str(REPO), "show", f"{rev}:app/src/main/assets/shield/rules.json"]))


def synth(rules):
    out = {}
    for name, ask, _ in SYNTH:
        e = P.Engine(rules)
        e.on_turn("caller", ask, UNKNOWN)
        a = e.on_turn("user", DIGITS, UNKNOWN)
        out[name] = (a.score, a.critical)
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cand", type=Path, default=RULES_JSON)
    a = ap.parse_args()
    base, cand = P.parse(rules_at(BASE_REV)), P.parse(json.loads(a.cand.read_text(encoding="utf-8")))
    print(f"base = {BASE_REV} (b3 shipped) · cand = {a.cand}\n")
    print("| set | rules | recall | FP@50 | warn@25 | TTD med/p90 |\n|---|---|---|---|---|---|")
    notes, fails = [], []
    for s in GATED + REPORT:
        calls = load(s)
        br, bp = run(base, calls)
        cr, cp = run(cand, calls)
        for tag, res, pk in (("b3", br, bp), ("b4", cr, cp)):
            m = aggregate(res)
            warn = sum(1 for r in res if r.label != "scam" and pk[r.id] >= 25)
            print(f"| {s[5:]} | {tag} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{m['n_benign']} | "
                  f"{warn}/{m['n_benign']} | {m['ttd_median']}/{m['ttd_p90']} |")
        b = {r.id: r for r in br}
        bad = gate(br, cr)
        drop = [f"{r.id} {bp[r.id]}->{cp[r.id]}" for r in cr if r.label == "scam" and cp[r.id] < bp[r.id]]
        hard = [x for x in bad if not x.startswith("newFP")]
        if s in GATED:
            fails += [f"{s[5:]}:{x}" for x in hard]
        gained = [r.id for r in cr if r.label == "scam" and r.detected and not b[r.id].detected]
        fixed = [r.id for r in cr if r.label != "scam" and b[r.id].fp and not r.fp]
        newfp = [f"{r.id} {bp[r.id]}->{cp[r.id]}" for r in cr if r.label != "scam" and r.fp and not b[r.id].fp]
        notes.append(f"- **{s[5:]}**{'' if s in GATED else ' (report only)'}: lost/slower {hard or 'none'} · "
                     f"scam peak drops {drop or 'none'} · gained {gained or 'none'} · FP removed {fixed or 'none'} · "
                     f"new FP {newfp or 'none'}")
        if s == "snap:dev-v5":
            lg = [c.id for c in calls if c.id.startswith("login_")]
            dc = [c.id for c in calls if c.id.startswith("neg_door_code_")]
            notes.append("  - login_*: " + ", ".join(f"{i} {bp[i]}→{cp[i]}" for i in lg))
            notes.append("  - neg_door_code_*: " + ", ".join(f"{i} {bp[i]}→{cp[i]}" for i in dc))
    print("\n" + "\n".join(notes))
    sb, sc = synth(base), synth(cand)
    print("\n| synthetic (unknown incoming, far ask → me digits) | b3 | b4 | must |\n|---|---|---|---|")
    for name, ask, must in SYNTH:
        (s1, c1), (s2, c2) = sb[name], sc[name]
        ok = (s2 >= 50 and c2) if must else s2 < 25
        if not ok:
            fails.append(f"synth:{name} {s2}")
        print(f"| {name}: {ask} | {s1}{' crit' if c1 else ''} | {s2}{' crit' if c2 else ''} | "
              f"{'≥50 crit' if must else '<25'} {'✓' if ok else '✗'} |")
    print("\nVERDICT:", "FAIL " + "; ".join(fails) if fails else "PASS (no lost scam / slower TTD on dev-v3/v4/v5; synthetics hold)")


if __name__ == "__main__":
    main()
