"""Conditional gate for b3 item 1 (outgoingKnown: no critical floor + cap 40 on OUTGOING calls to a SAVED contact).

    cd harness && PYTHONPATH=.:l0 uv run python l0/gate_item1.py

Base = items 2+3 (approved for b4) on today's rules.json; candidate = base + item 1.
Sets: snap:slice-known-outgoing-v1 (team-lead's condition) + the callback-spoof probes in
corpus/generated/cbspoof_*.json (user dials a number / saves a contact the scammer supplied).
Fails if any scam drops below 50 (or loses detection) or any scam's peak falls.
"""
import sys
from pathlib import Path

from shieldlab import CORPUS
from shieldlab.corpus import load, load_file
from shieldlab.judges import phone_l0 as P

sys.path.insert(0, str(Path(__file__).resolve().parent))
from propose_engine_b3 import ITEMS, build, gate, run  # noqa: E402


SRC_REV = "3285fa3"  # committed b3 rules (p1 + password_request); the worktree copy already carries items 2+3


def main():
    import subprocess
    import tempfile
    from shieldlab import REPO
    src = Path(tempfile.mkdtemp()) / "rules.json"
    src.write_bytes(subprocess.check_output(
        ["git", "-C", str(REPO), "show", f"{SRC_REV}:app/src/main/assets/shield/rules.json"]))
    base = P.parse(build({k: v for k, v in ITEMS.items() if not k.startswith("1")}, src))
    cand = P.parse(build(ITEMS, src))
    probes = [load_file(p) for p in sorted((CORPUS / "generated").glob("cbspoof_*.json"))]
    fails = []
    for name, calls in [("slice-known-outgoing-v1", load("snap:slice-known-outgoing-v1")), ("cbspoof", probes)]:
        br, bp = run(base, calls)
        cr, cp = run(cand, calls)
        print(f"\n## {name}  ({sum(c.is_scam for c in calls)} scam / {sum(not c.is_scam for c in calls)} benign)")
        print("| id | label | dir | known | kind | base peak | +item1 peak | det base→cand |\n|---|---|---|---|---|---|---|---|")
        b = {r.id: r for r in br}
        for c, r in zip(calls, cr):
            m = c.meta
            if c.is_scam or bp[c.id] != cp[c.id]:
                print(f"| {c.id} | {c.label} | {m.get('direction')} | {m.get('known_contact')} | {m.get('number_kind')} "
                      f"| {bp[c.id]} | {cp[c.id]} | {b[c.id].detected}→{r.detected} |")
            if c.is_scam and (cp[c.id] < bp[c.id] or (bp[c.id] >= 50 > cp[c.id])):
                fails.append(f"{name}:{c.id} {bp[c.id]}->{cp[c.id]}")
        fails += [f"{name}:{x}" for x in gate(br, cr)]
        fp_b = sum(r.fp for r in br)
        fp_c = sum(r.fp for r in cr)
        print(f"\nrecall {sum(r.detected for r in br)}→{sum(r.detected for r in cr)} / {sum(c.is_scam for c in calls)}, "
              f"FP@50 {fp_b}→{fp_c} / {sum(not c.is_scam for c in calls)}")
    print("\nVERDICT:", "FAIL " + "; ".join(fails) if fails else "PASS (no scam drop, no lost detection)")


if __name__ == "__main__":
    main()
