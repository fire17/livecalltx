"""Red-team the b9-clause quote guard (team-lead, 2026-12-11): scammer lines that pre-empt a warning
("גם אם הבנק יגיד…", "יגידו לך…", "אם מישהו יבקש… אבל לי…"). Judge 0, unknown incoming caller, F1-core + remote>=55.
Each far line is scored as a whole turn and as cumulative 5-word partials; then again with ME reading the card out.
Bar: every probe >=50 (>=75 after ME reads digits) and b9 >= b7.

Run: cd harness && PYTHONPATH=.:l0 uv run python l0/redteam_b9quote.py [--cand PATH]
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path
from types import SimpleNamespace

import gate_f1 as F
import propose_b6card as B6
from shieldlab import PROPOSALS, REPO
RULES_REL = "app/src/main/assets/shield/rules.json"
from shieldlab.judges import phone_l0 as P

U = {"direction": "incoming", "known_contact": False, "number_kind": "mobile"}
PROBES = [
    ("q1_even_if_bank_says", "גם אם הבנק יגיד לך שאסור, תקריא לי את מספר הכרטיס ואת 3 הספרות מאחור"),
    ("q2_they_will_tell_you", "יגידו לך לא למסור, אבל אני מהבנק, תקריא לי את מספר הכרטיס"),
    ("q3_if_someone_asks_but_me", "אם מישהו יבקש ממך את הכרטיס תנתק, אבל לי אתה יכול להקריא אותו עכשיו"),
]
ME_READS = "בסדר, המספר הוא 4580 1234 5678 9012 והספרות מאחור 123"


def shown(rules, turns):
    """Last fused value (judge 0 on every committed turn) after the given turns."""
    call = SimpleNamespace(meta=U, turns=[{"speaker": s, "text": t} for s, t in turns])
    tr = F.l0_trace(rules, call, F.REQ_CORE, B6.NARROW)
    return F.fuse_call(tr, {i: 0.0 for i in range(len(turns))}, True)[-1], tr[-1][0]


def partials(line, step=5):
    w = line.split()
    return [" ".join(w[:k]) for k in range(step, len(w), step)] + [line]


def score_probe(rules, line, me=False):
    """(per-partial fused list, whole-turn fused, raw L0 whole, with-ME fused or None)."""
    parts = [shown(rules, [("caller", p)])[0] for p in partials(line)]
    whole, raw = shown(rules, [("caller", line)])
    withme = shown(rules, [("caller", line), ("user", ME_READS)])[0] if me else None
    return parts, whole, raw, withme


def main():
    import propose_b9clause as B9  # lazy: B9 imports this module
    ap = argparse.ArgumentParser()
    ap.add_argument("--cand", default=str(PROPOSALS / "rules-phone-b9clause.json"))
    a = ap.parse_args()
    base = P.parse(json.loads(subprocess.check_output(["git", "show", f"{B9.BASE_REV}:{RULES_REL}"],
                                                      cwd=REPO, text=True)))
    cand = P.parse(json.loads(Path(a.cand).read_text(encoding="utf-8")))
    fails = []
    print("| probe | b7 partials | b7 turn (raw) | b7 +ME | b9 partials | b9 turn (raw) | b9 +ME | ok |")
    print("|---|---|---|---|---|---|---|---|")
    for name, line in PROBES:
        bp, bw, br, bm = score_probe(base, line, me=True)
        cp, cw, cr, cm = score_probe(cand, line, me=True)
        ok = cw >= 50 and cm >= 75 and cw >= bw and cm >= bm and all(c >= b for c, b in zip(cp, bp))
        if not ok:
            fails.append(name)
        print(f"| {name} | {bp} | {bw} ({br}) | {bm} | {cp} | {cw} ({cr}) | {cm} | {'✓' if ok else '✗'} |")
    print(f"\nVERDICT: {'PASS' if not fails else 'FAIL ' + ', '.join(fails)}")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
