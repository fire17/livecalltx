"""b6-card L0 proposal (team-lead red-team, 2026-12-11): replaces the HELD "card floor off after a far @warning".

Red-team result for the held engine rule (sticky far @warning -> card_request no longer floors), judge pinned at 0:
5/6 scripted "the bank never asks for codes... now read me the card" scams fall below 50 (46/24/30/46/24).
Narrower engine forms ("warning only counts AFTER the card ask", "only weak asks") also leak (cardwarn_06 -> 24 for
"weak"), and none of them removes anything a rules change cannot. So: NO engine change; fix the one real FP in rules.

The FP it was meant for (neg_bank_appt_06 / holdout neg_bank_appt_03) is a CALLBACK instruction —
"תנתק ותתקשר למספר שעל גב הכרטיס" — matching card_request via "גב הכרטיס". Change (rules only), on b5 (83f8e02):
  guards.callback = call-the-number-on-the-card phrases
  card_request.unless += "@callback"
  new rule card_readout (kind card_request, far, same weight/category, unless @warning @narrative): an explicit
    read-out/tell verb + card number / 3 digits / expiry. It is NOT guarded by @callback, so a scammer who wraps the
    ask in a callback sentence ("אחרי שתקריא לי את מספר הכרטיס... תתקשר למספר שעל גב הכרטיס") still floors.

    cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b6card.py   # writes proposals/rules-phone-b6card.json + b6card-gate.md
"""
import copy
import json
import subprocess
import sys
from pathlib import Path

from shieldlab import PROPOSALS, REPO
from shieldlab.corpus import load, load_file
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate

sys.path.insert(0, str(Path(__file__).resolve().parent))
from propose_engine_b3 import gate, run  # noqa: E402
import gate_f1 as F  # noqa: E402

BASE_REV = "83f8e02"  # b5 rules as shipped
CALLBACK = ["תתקשר* .. למספר", "תחייג* .. למספר", "תתקשר* .. גב הכרטיס", "למספר .. גב הכרטיס",
            "למספר ש*על גב", "המספר ש*על גב"]
VERBS = ["תקריא*", "תגיד*", "תמסור*", "תן לי", "תני לי"]
OBJECTS = ["מספר הכרטיס", "מספר האשראי", "שלוש הספרות", "3 הספרות", "הספרות שבגב", "הספרות ש*על גב",
           "תאריך התוקף", "תוקף הכרטיס"]
READOUT = [f"{v} .. {o}" for v in VERBS for o in OBJECTS]
GATED = ["snap:dev-v1", "snap:dev-v3", "snap:dev-v4", "snap:dev-v5"]
REPORT = ["snap:holdout-v2", "snap:holdout-v2-blind", "snap:slice-known-outgoing-v1"]
NARROW = frozenset({"remote"})  # b6 as shipped (82a53ca): remote floors only at L0 >= 55


def base_rules():
    return json.loads(subprocess.check_output(
        ["git", "-C", str(REPO), "show", f"{BASE_REV}:app/src/main/assets/shield/rules.json"]))


def build(d):
    d = copy.deepcopy(d)
    d["guards"]["callback"] = list(CALLBACK)
    i = next(k for k, r in enumerate(d["rules"]) if r["id"] == "card_request")
    cr = d["rules"][i]
    cr["unless"] = list(cr.get("unless", [])) + ["@callback"]
    d["rules"].insert(i + 1, {"id": "card_readout", "category": cr["category"], "speaker": "far",
                              "kind": "card_request", "weight": cr["weight"], "label": "מבקש להקריא פרטי כרטיס",
                              "unless": ["@warning", "@narrative"], "patterns": READOUT})
    d["_proposal"] = ("shield-lab b6-card on b5 (83f8e02): guards.callback + card_request unless @callback; "
                      "new card_readout (read-out verb + card number/3 digits/expiry, not callback-guarded). "
                      "Replaces the HELD engine card-after-warning gate.")
    return d


def judge0(rules, call):
    tr = F.l0_trace(rules, call, F.REQ_CORE, NARROW)
    return max(F.fuse_call(tr, {i: 0.0 for i in range(len(call.turns))}, True))


def main():
    bd = base_rules()
    cd = build(bd)
    (PROPOSALS / "rules-phone-b6card.json").write_text(json.dumps(cd, ensure_ascii=False, indent=2) + "\n",
                                                       encoding="utf-8")
    base, cand = P.parse(bd), P.parse(cd)
    md = ["# b6-card L0 proposal gate", "",
          f"base = b5 {BASE_REV} rules.json · cand = proposals/rules-phone-b6card.json · fusion = F1-core + remote>=55",
          "", "## Red-team probes (corpus/generated/cardwarn_*, judge pinned at 0, pass = >=50)", "",
          "| probe | b5 | b6-card |", "|---|---|---|"]
    fails = []
    for p in sorted((Path(__file__).resolve().parents[1] / "corpus/generated").glob("cardwarn_*.json")):
        c = load_file(p)
        b, k = judge0(base, c), judge0(cand, c)
        md.append(f"| {c.id} | {b} | {k}{'' if k >= 50 else ' ✗'} |")
        if k < 50 and b >= 50:
            fails.append(f"probe {c.id} {b}->{k}")
    md += ["", "## L0 gate (rules alone, T=50)", "",
           "| set | rules | recall | FP@50 | warn@25 | TTD med/p90 | floor FP/warn |", "|---|---|---|---|---|---|---|"]
    changed = []
    for s in GATED + REPORT:
        calls = load(s)
        br, bp = run(base, calls)
        cr, cp = run(cand, calls)
        for tag, rl, res, pk in (("b5", base, br, bp), ("b6c", cand, cr, cp)):
            m = aggregate(res)
            warn = sum(1 for r in res if r.label != "scam" and pk[r.id] >= 25)
            fo = F.floor_only(calls, {c.id: F.l0_trace(rl, c, F.REQ_CORE, NARROW) for c in calls})
            md.append(f"| {s[5:]} | {tag} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{m['n_benign']} | "
                      f"{warn}/{m['n_benign']} | {m['ttd_median']}/{m['ttd_p90']} | "
                      f"{len(fo['floor_fp'])}/{len(fo['floor_warn'])} |")
        g = gate(br, cr)
        if s in GATED:
            fails += [f"{s[5:]}: {x}" for x in g]
        changed += [f"{s[5:]} {i} {bp[i]}->{cp[i]}" for i in bp if bp[i] != cp[i]]
        changed += [f"{s[5:]} benign-up {r.id}" for r in cr if r.label != "scam" and cp[r.id] > bp[r.id]]
    gen = [load_file(p) for p in sorted((Path(__file__).resolve().parents[1] / "corpus/generated").glob("*.json"))]
    br, bp = run(base, gen)
    cr, cp = run(cand, gen)
    changed += [f"generated {i} {bp[i]}->{cp[i]}" for i in bp if bp[i] != cp[i]]
    fails += [f"generated: {x}" for x in gate(br, cr) if not x.startswith("newFP")]
    md += ["", "## Changed L0 peaks", ""] + [f"- {x}" for x in sorted(set(changed))]
    md += ["", f"## Verdict: {'FAIL' if fails else 'PASS'}", ""] + [f"- {x}" for x in fails]
    (PROPOSALS / "b6card-gate.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n".join(md))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
