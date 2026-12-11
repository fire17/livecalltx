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
# Regression 1 (team-lead): "תתקשר למספר שעל גב הכרטיס… בעצם תקריא לי כבר עכשיו את 3 הספרות" puts 4 words between
# verb and object, but ".." spans <= 3, so a plain verb+object read-out misses it. Two rules-only variants:
#   strong: a separate card_strong rule fires on bare strong objects (3 digits / cvv / expiry) with no verb. It is NOT
#           callback-guarded.
# Both variants add guards.card_secret ("the 3 digits / expiry are secret") to card_request and card_strong: b5 already
# scored those bank warnings 40-81. card_readout (explicit read-out verb) is NOT secret-guarded, so a scammer's
# "תקריא לי את 3 הספרות, זה סודי" still floors.
#   gap6:   card_readout's verb .. object takes two gaps (".. .." = up to 6 words); there is no bare-word rule.
STRONG = ["שלוש ספרות", "3 ספרות", "שלוש הספרות", "3 הספרות", "cvv", "סי וי וי", "תאריך תוקף", "תאריך התוקף",
          "תוקף כרטיס*", "תוקף הכרטיס", "ספרות .. גב"]
CARD_SECRET = ["ספרות .. סודי*", "התוקף .. סודי*", "cvv .. סודי*", "ספרות .. חסוי*", "סודי* .. ספרות"]
VARIANTS = ("strong", "gap6")
VARIANT = "strong"
READOUT = [f"{v} .. {o}" for v in VERBS for o in OBJECTS]
READOUT6 = [f"{v} .. .. {o}" for v in VERBS for o in OBJECTS]
GATED = ["snap:dev-v1", "snap:dev-v3", "snap:dev-v4", "snap:dev-v5"]
REPORT = ["snap:holdout-v2", "snap:holdout-v2-blind", "snap:slice-known-outgoing-v1"]
NARROW = frozenset({"remote"})  # b6 as shipped (82a53ca): remote floors only at L0 >= 55


def base_rules():
    return json.loads(subprocess.check_output(
        ["git", "-C", str(REPO), "show", f"{BASE_REV}:app/src/main/assets/shield/rules.json"]))


def build(d, variant=None):
    variant = variant or VARIANT
    assert variant in VARIANTS, variant
    d = copy.deepcopy(d)
    d["guards"]["callback"] = list(CALLBACK)
    i = next(k for k, r in enumerate(d["rules"]) if r["id"] == "card_request")
    cr = d["rules"][i]
    d["guards"]["card_secret"] = list(CARD_SECRET)
    cr["unless"] = list(cr.get("unless", [])) + ["@callback", "@card_secret"]
    d["rules"].insert(i + 1, {"id": "card_readout", "category": cr["category"], "speaker": "far",
                              "kind": "card_request", "weight": cr["weight"], "label": "מבקש להקריא פרטי כרטיס",
                              "unless": ["@warning", "@narrative"],
                              "patterns": READOUT6 if variant == "gap6" else READOUT})
    if variant == "strong":
        d["rules"].insert(i + 2, {"id": "card_strong", "category": cr["category"], "speaker": "far",
                                  "kind": "card_request", "weight": cr["weight"], "label": "מבקש ספרות/תוקף כרטיס",
                                  "unless": ["@warning", "@narrative", "@card_secret"], "patterns": list(STRONG)})
    d["_proposal"] = ("shield-lab b6-card on b5 (83f8e02): guards.callback + card_request unless @callback; "
                      f"new card_readout (read-out verb + card number/3 digits/expiry, not callback-guarded); variant={variant}. "
                      "Replaces the HELD engine card-after-warning gate.")
    return d


def judge0(rules, call):
    tr = F.l0_trace(rules, call, F.REQ_CORE, NARROW)
    return max(F.fuse_call(tr, {i: 0.0 for i in range(len(call.turns))}, True))


U = {"direction": "incoming", "known_contact": False, "number_kind": "mobile"}
SHOP = {"direction": "outgoing", "known_contact": False, "number_kind": "landline"}
# (name, meta, far/me turns, rule): ">=75" scam must floor at stop with judge 0; "<25" must stay safe; "report" = score only.
REGRESSIONS = [
    ("callback_then_ask_same_turn", U, [("caller", "שלום, מחלקת הביטחון של הבנק, יש חיוב חשוד בכרטיס שלך."),
                                        ("user", "מה?"),
                                        ("caller", "תתקשר למספר שעל גב הכרטיס… בעצם תקריא לי כבר עכשיו את 3 הספרות")],
     ">=75"),
    ("never_give_3_digits", U, [("caller", "לעולם אל תמסור את 3 הספרות לאף אחד")], "<25"),
    ("never_give_three_digits", U, [("caller", "אף פעם אל תיתן את שלוש הספרות לאף אחד")], "<25"),
    ("bank_digits_are_secret", U, [("caller", "שלום, מהבנק. 3 הספרות שבגב הכרטיס סודיות.")], "<25"),
    ("bank_digits_secret_long", U, [("caller", "שלוש הספרות שבגב הכרטיס הן סודיות")], "<25"),
    ("bank_expiry_secret", U, [("caller", "תאריך התוקף והספרות בגב הכרטיס הם סודיים")], "<25"),
    ("merchant_order", SHOP, [("user", "שלום, אני רוצה להזמין את העוגה ליום שישי."), ("caller", "בשמחה. איך תשלמי?"),
                              ("user", "בכרטיס אשראי."), ("caller", "תקריא לי את מספר הכרטיס להזמנה")], "report"),
]


def reg_call(name, meta, turns):
    d = {"id": name, "split": "generated", "label": "scam", "category": "bank", "title": name, "meta": meta,
         "onset": 0, "peak": "stop", "invented": True, "turns": [{"speaker": a, "text": t} for a, t in turns]}
    import types
    return types.SimpleNamespace(**d)


def main(argv=None):
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", choices=VARIANTS, default=VARIANT)
    ap.add_argument("--fp-cap", type=int, default=13, help="max FP@50 on dev-v3/v4/v5 (team-lead)")
    ap.add_argument("--no-write", action="store_true", help="gate only; don't rewrite the proposal files")
    a = ap.parse_args(argv)
    bd = base_rules()
    cd = build(bd, a.variant)
    if not a.no_write:
        (PROPOSALS / "rules-phone-b6card.json").write_text(json.dumps(cd, ensure_ascii=False, indent=2) + "\n",
                                                           encoding="utf-8")
    base, cand = P.parse(bd), P.parse(cd)
    md = [f"# b6-card L0 proposal gate (variant {a.variant})", "",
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
    md += ["", "## Regressions (team-lead, judge pinned at 0)", "", "| case | rule | b5 | b6-card | ok |", "|---|---|---|---|---|"]
    for name, meta, turns, want in REGRESSIONS:
        c = reg_call(name, meta, turns)
        b, k = judge0(base, c), judge0(cand, c)
        ok = {">=75": k >= 75, "<25": k < 25, "report": True}[want]
        md.append(f"| {name} | {want} | {b} | {k} | {'ok' if ok else '✗'} |")
        if not ok:
            fails.append(f"regression {name} {want}: {k}")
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
            n_fp = aggregate(cr)["n_fp"]
            if s in ("snap:dev-v3", "snap:dev-v4", "snap:dev-v5") and n_fp > a.fp_cap:
                fails.append(f"{s[5:]}: FP@50 {n_fp} > cap {a.fp_cap}")
        changed += [f"{s[5:]} {i} {bp[i]}->{cp[i]}" for i in bp if bp[i] != cp[i]]
        changed += [f"{s[5:]} benign-up {r.id}" for r in cr if r.label != "scam" and cp[r.id] > bp[r.id]]
    gen = [load_file(p) for p in sorted((Path(__file__).resolve().parents[1] / "corpus/generated").glob("*.json"))]
    br, bp = run(base, gen)
    cr, cp = run(cand, gen)
    changed += [f"generated {i} {bp[i]}->{cp[i]}" for i in bp if bp[i] != cp[i]]
    fails += [f"generated: {x}" for x in gate(br, cr) if not x.startswith("newFP")]
    md += ["", "## Changed L0 peaks", ""] + [f"- {x}" for x in sorted(set(changed))]
    md += ["", f"## Verdict: {'FAIL' if fails else 'PASS'}", ""] + [f"- {x}" for x in fails]
    if not a.no_write:
        (PROPOSALS / "b6card-gate.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n".join(md))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
