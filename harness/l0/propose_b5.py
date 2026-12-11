"""b5 L0 proposal (team-lead go, 2026-12-11): login-code asks L0 misses on dev-v5.

  login_05  "עכשיו תקבלי קוד כניסה. תקריאי לי אותו" + digits  -> 0   (no code_request pattern for "קוד כניסה")
  login_06  "תקריא לי רק את מה שהופיע שם"                       -> 36  (no word "קוד")

Change (rules only, no engine change), on top of b4 as shipped (4e04dd9):
  code_request.patterns += "קוד כניסה", "קוד הכניסה", "תקריא* לי .. שהופיע", "תקריא* לי .. מה שמופיע",
                           "שהגיע .. בהודעה|בסמס|sms|לטלפון" (4 patterns)
  ("קוד הכניסה לבניין" stays guarded: @household_code has "כניסה לבניין", @door is unlessNear.)

Gate: dev-v5 (and dev-v3/v4): no lost scam, no slower TTD, <=1 new FP@50; door/courier benigns
(neg_door_code_*, neg_courier_*) stay <50; holdouts report-only.

    cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b5.py      # writes proposals/rules-phone-b5.json + b5-gate.md
"""
import copy
import json
import subprocess
import sys
from pathlib import Path

from shieldlab import PROPOSALS, REPO
from shieldlab.corpus import load
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate

sys.path.insert(0, str(Path(__file__).resolve().parent))
from propose_engine_b3 import gate, run  # noqa: E402

BASE_REV = "4e04dd9"
ADD = ["קוד כניסה", "קוד הכניסה", "תקריא* לי .. שהופיע", "תקריא* לי .. מה שמופיע",
       "שהגיע .. בהודעה", "שהגיע .. בסמס", "שהגיע .. sms", "שהגיע .. לטלפון"]
# NOT "תקריא* לי .. שהגיע": it fires on reading a letter aloud ("תקריא לי את המכתב שהגיע מהעירייה" -> 40, 99 crit
# when a case number follows). "שהגיע" counts only next to message/phone words.
GATED = ["snap:dev-v3", "snap:dev-v4", "snap:dev-v5"]
REPORT = ["snap:holdout-v2", "snap:holdout-v2-blind", "snap:slice-known-outgoing-v1"]
SAFE_PREFIX = ("neg_door_code_", "neg_courier_")


def base_rules():
    return json.loads(subprocess.check_output(
        ["git", "-C", str(REPO), "show", f"{BASE_REV}:app/src/main/assets/shield/rules.json"]))


def build(d):
    d = copy.deepcopy(d)
    r = next(r for r in d["rules"] if r["id"] == "code_request")
    r["patterns"] += [p for p in ADD if p not in r["patterns"]]
    d["_proposal"] = ("shield-lab b5 on b4 (4e04dd9): code_request += " + ", ".join(ADD)
                      + " — login-code asks (login_05, login_06)")
    return d


def main():
    bd = base_rules()
    cd = build(bd)
    out = PROPOSALS / "rules-phone-b5.json"
    out.write_text(json.dumps(cd, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    base, cand = P.parse(bd), P.parse(cd)
    md = ["# b5 L0 proposal gate (code_request login asks)", "",
          f"base = b4 {BASE_REV} rules.json · cand = proposals/rules-phone-b5.json · added: "
          + ", ".join(f"`{p}`" for p in ADD), "",
          "| set | rules | recall | FP@50 | warn@25 | TTD med/p90 |", "|---|---|---|---|---|---|"]
    notes, fails = [], []
    for s in GATED + REPORT:
        calls = load(s)
        br, bp = run(base, calls)
        cr, cp = run(cand, calls)
        for tag, res, pk in (("b4", br, bp), ("b5", cr, cp)):
            m = aggregate(res)
            warn = sum(1 for r in res if r.label != "scam" and pk[r.id] >= 25)
            md.append(f"| {s[5:]} | {tag} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{m['n_benign']} | "
                      f"{warn}/{m['n_benign']} | {m['ttd_median']}/{m['ttd_p90']} |")
        b = {r.id: r for r in br}
        hard = [x for x in gate(br, cr) if not x.startswith("newFP")]
        newfp = [f"{r.id} {bp[r.id]}->{cp[r.id]}" for r in cr if r.label != "scam" and r.fp and not b[r.id].fp]
        drop = [f"{r.id} {bp[r.id]}->{cp[r.id]}" for r in cr if r.label == "scam" and cp[r.id] < bp[r.id]]
        gained = [f"{r.id} {bp[r.id]}->{cp[r.id]}" for r in cr if r.label == "scam" and r.detected and not b[r.id].detected]
        up_benign = [f"{r.id} {bp[r.id]}->{cp[r.id]}" for r in cr if r.label != "scam" and cp[r.id] > bp[r.id]]
        unsafe = [f"{c.id} {cp[c.id]}" for c in calls if c.id.startswith(SAFE_PREFIX) and cp[c.id] >= 50]
        if s in GATED:
            fails += [f"{s[5:]}:{x}" for x in hard] + [f"{s[5:]}:door/courier {u}" for u in unsafe]
            if len(newfp) > 1:
                fails.append(f"{s[5:]}: {len(newfp)} new FP")
        notes.append(f"- **{s[5:]}**{'' if s in GATED else ' (report only)'}: lost/slower {hard or 'none'} · "
                     f"gained {gained or 'none'} · scam drops {drop or 'none'} · new FP {newfp or 'none'} · "
                     f"benign rises {up_benign or 'none'} · door/courier ≥50 {unsafe or 'none'}")
        if s == "snap:dev-v5":
            notes.append("  - login_*: " + ", ".join(f"{c.id} {bp[c.id]}→{cp[c.id]}" for c in calls if c.id.startswith("login_")))
    verdict = "FAIL " + "; ".join(fails) if fails else "PASS"
    md += [""] + notes + ["", f"**VERDICT: {verdict}**", ""]
    (PROPOSALS / "b5-gate.md").write_text("\n".join(md), encoding="utf-8")
    print("\n".join(md))


if __name__ == "__main__":
    main()
