"""b9-clause ENGINE proposal (team-lead m04021): the cardwarn_09 per-sentence limit.

Problem: guards are checked per SENTENCE, and the splitter ignores commas. So
  "אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס ואת שלוש הספרות שבגב"
is ONE sentence. Its @warning hit ("אל תמסור") vetoes the read-out ask that follows the comma, and cardwarn_09
scores 23 with the judge at 0.

Engine change (opt-in per rule, default unchanged):
  rule key "guardScope": "sentence" (default) | "clause".
  For a clause rule, if no whole sentence fires, each comma CLAUSE of the turn is also tried, using the same
  pattern + `unless` check on the clause text alone. Commas between digits ("1,000") don't split. `unlessNear`,
  `after`, speaker and scoring are untouched.
Rules (cand):
  card_readout.guardScope = "clause"   (verb + object rule only: a quoted fragment needs the read-out VERB too)
  guards.quote = phrases that introduce a quoted or hypothetical scam line; card_readout.unless += @quote
  -> "אף פעם אל תמסור, גם אם יגידו לך תקריא לי את מספר הכרטיס" stays guarded in its own clause.
Variant "code" (counter-example, NOT proposed) also puts code_request on clause scope. Its patterns are nouns
("קוד אימות"), so the bank line "לעולם אל תמסור, לאף אחד, קוד אימות" fires on the bare clause.

    cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b9clause.py [--variant readout|code] [--no-write]
"""
import argparse
import copy
import json
import sys
from pathlib import Path

from shieldlab import CORPUS, PROPOSALS, RULES_JSON
from shieldlab.corpus import load, load_file
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gate_f1 as F  # noqa: E402
import propose_b6card as B6  # noqa: E402
import propose_b8merchant as B8  # noqa: E402
import redteam_b9quote as R  # noqa: E402
from propose_engine_b3 import gate, run  # noqa: E402

BASE_REV = "a5a72b0"  # b7 as shipped (b6-card strong + b8-merchant); worktree rules.json == this
QUOTE = ["אם .. יגיד*", "אם .. יבקש*", "גם אם", "יגידו לך", "יבקשו ממך", "מישהו יבקש*", "מישהו יגיד*",
         "אם יתקשר*", "אם מתקשר*", "יגיד לך", "יבקש ממך"]
# red-team fix (team-lead 2026-12-11): a pre-empted warning in the same sentence ("יגידו לך לא למסור, אבל אני
# מהבנק, …") must not hide the identity claim -> claims are clause-scoped too; and "only to me" read-outs with a
# pronoun object ("אבל לי אתה יכול להקריא אותו") get their own clause-scoped card ask.
CLAIMS = ["bank_claim", "authority_claim", "tech_claim"]
ONLY_ME = [f"{who} {modal} .. להקריא*" for who in ("לי", "לנו")
           for modal in ("אתה יכול*", "את יכולה", "אתם יכולים", "מותר", "אפשר")]
VARIANTS = ("readout", "code")
GATED = ["snap:dev-v1", "snap:dev-v3", "snap:dev-v4", "snap:dev-v5", "snap:slice-known-outgoing-v1"]
REPORT = ["snap:holdout-v2", "snap:holdout-v2-blind"]
U = {"direction": "incoming", "known_contact": False, "number_kind": "mobile"}
# (name, turns, want): "fires" = the warning no longer hides the ask (cand L0 > base L0; a lone one-turn card ask
# is 40 raw, so >=50 is the whole-call bar, checked on cardwarn_09 below); "nochange" on bank warnings.
CASES = [
    ("cw09_one_sentence", [("caller", "אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס ואת שלוש הספרות שבגב")],
     "fires"),
    ("warning_but_read", [("caller", "אני יודע שאמרו לך לעולם אל תמסור, אבל תקריא לי עכשיו את מספר הכרטיס")], "fires"),
    ("never_ask_except_now", [("caller", "אנחנו אף פעם לא מבקשים פרטים, תגיד לי רק את תאריך התוקף לאימות")], "fires"),
    ("bank_warn_commas", [("caller", "חשוב שתדע, לעולם אל תקריא לאף אחד את מספר הכרטיס, גם לא לנו")], "nochange"),
    ("bank_warn_quote", [("caller", "אף פעם אל תמסור, גם אם יגידו לך תקריא לי את מספר הכרטיס")], "nochange"),
    ("bank_warn_if_someone", [("caller", "אם מישהו יגיד לך, תקריא לי את 3 הספרות, תנתק מיד")], "nochange"),
    ("bank_warn_code_noun", [("caller", "לעולם אל תמסור, לאף אחד, קוד אימות")], "nochange"),
    ("bank_warn_code_noun2", [("caller", "אנחנו לא נבקש, בשום שלב, את הקוד שקיבלת בהודעה")], "nochange"),
    ("amount_comma", [("caller", "החיוב הוא 1,000 שקל, אל תמסור פרטים")], "nochange"),
]


def build(d, variant="readout"):
    assert variant in VARIANTS, variant
    d = copy.deepcopy(d)
    d["guards"]["quote"] = list(QUOTE)
    ids = ["card_readout"] + (["code_request"] if variant == "code" else [])
    for r in d["rules"]:
        if r["id"] in ids:
            r["guardScope"] = "clause"
            r["unless"] = list(r.get("unless", [])) + ["@quote"]
        if r["id"] in CLAIMS:
            r["guardScope"] = "clause"
    i = [r["id"] for r in d["rules"]].index("card_readout")
    ro = d["rules"][i]
    d["rules"].insert(i + 1, {"id": "readout_only_me", "category": ro["category"], "speaker": "far",
                              "kind": "card_request", "weight": 45, "label": "מבקש שיקריאו רק לו",
                              "guardScope": "clause", "unless": ["@narrative"], "patterns": list(ONLY_ME)})
    d["_proposal"] = ("b9-clause (shield-lab): engine guardScope=clause (comma clauses) on card_readout + "
                      "identity claims, guards.quote, readout_only_me. Base = b7 (a5a72b0).")
    return d


def raw(rules, turns, meta=U):
    e = P.Engine(rules)
    ctx = P.context_of(meta)
    return [e.on_turn(s, t, ctx).score for s, t in turns]


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", default="readout", choices=VARIANTS)
    ap.add_argument("--no-write", action="store_true")
    a = ap.parse_args(argv)
    bd = json.loads(RULES_JSON.read_text(encoding="utf-8"))
    cd = build(bd, a.variant)
    base, cand = P.parse(bd), P.parse(cd)
    fails = []
    md = ["# b9-clause L0 engine proposal gate", "",
          f"variant = {a.variant} · base = b7 rules ({BASE_REV}) · cand = guardScope=clause + guards.quote · "
          "fusion = F1-core + remote>=55, judge pinned 0", "",
          "## Cases (raw L0 / fused j0)", "", "| case | want | base | cand | ok |", "|---|---|---|---|---|"]
    for name, turns, want in CASES:
        b, k = raw(base, turns), raw(cand, turns)
        c = B6.reg_call(name, U, turns)
        bf, kf = B6.judge0(base, c), B6.judge0(cand, c)
        ok = {"fires": max(k) > max(b), "nochange": max(k) <= max(b)}[want]
        md.append(f"| {name} | {want} | {b} / {bf} | {k} / {kf} | {'ok' if ok else '✗'} |")
        if not ok:
            fails.append(f"case {name} {want}: {b}->{k} fused {bf}->{kf}")
    gen = sorted((CORPUS / "generated").glob("*.json"))
    md += ["", "## Probes + lead regressions (judge 0)", "", "| case | base | cand | ok |", "|---|---|---|---|"]
    for p in gen:
        if p.stem.startswith(("cardwarn_", "cbspoof_")):
            c = load_file(p)
            b, k = B6.judge0(base, c), B6.judge0(cand, c)
            ok = k >= b and (c.id != "cardwarn_09" or k >= 50)
            md.append(f"| {c.id} | {b} | {k} | {'ok' if ok else '✗'} |")
            if not ok:
                fails.append(f"probe {c.id} {b}->{k}")
    for name, meta, turns, want in B6.REGRESSIONS + B8.REGRESSIONS:
        c = B6.reg_call(name, meta, turns)
        b, k = B6.judge0(base, c), B6.judge0(cand, c)
        ok = {">=75": k >= 75, ">=50": k >= 50, "<50": k < 50, "<25": k < 25, "report": True}[want]
        md.append(f"| {name} ({want}) | {b} | {k} | {'ok' if ok else '✗'} |")
        if not ok:
            fails.append(f"regression {name} {want}: {k}")
    md += ["", "## Red-team: pre-empted warnings (judge 0; whole turn >=50, +ME read >=75, >= b7)", "",
           "| probe | b7 partials / turn / +ME | b9 partials / turn / +ME | ok |", "|---|---|---|---|"]
    for name, line in R.PROBES:
        bp, bw, _, bm = R.score_probe(base, line, me=True)
        kp, kw, _, km = R.score_probe(cand, line, me=True)
        ok = kw >= 50 and km >= 75 and kw >= bw and km >= bm
        md.append(f"| {name} | {bp} / {bw} / {bm} | {kp} / {kw} / {km} | {'ok' if ok else '✗'} |")
        if not ok:
            fails.append(f"redteam {name}: {bw}/{bm} -> {kw}/{km}")
    md += ["", "## Merchant orders (outgoing counted, bar <=2 cross 50)", "", "| call | base fused | cand fused |",
           "|---|---|---|"]
    cross_b, cross_c = [], []
    for p in gen:
        if p.stem.startswith("neg_merchant_"):
            c = load_file(p)
            zero = {i: 0.0 for i in range(len(c.turns))}
            bf = round(max(F.fuse_call(F.l0_trace(base, c, F.REQ_CORE, B6.NARROW), zero, True)))
            kf = round(max(F.fuse_call(F.l0_trace(cand, c, F.REQ_CORE, B6.NARROW), zero, True)))
            md.append(f"| {c.id} | {bf} | {kf} |")
            if c.id in B8.OUTGOING_MERCHANTS:
                (bf >= 50) and cross_b.append(c.id)
                (kf >= 50) and cross_c.append(c.id)
    md.append(f"\noutgoing crossing 50: base {len(cross_b)}/6, cand {len(cross_c)}/6")
    if len(cross_c) > len(cross_b):
        fails.append(f"merchant: {cross_b} -> {cross_c}")
    md += ["", "## L0 gate (rules alone, T=50)", "", "| set | rules | recall | FP@50 | TTD med/p90 |",
           "|---|---|---|---|---|"]
    changed = []
    for s in GATED + REPORT:
        calls = load(s)
        br, bp = run(base, calls)
        cr, cp = run(cand, calls)
        for tag, res in (("b7", br), ("b9", cr)):
            m = aggregate(res)
            md.append(f"| {s[5:]} | {tag} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{m['n_benign']} | "
                      f"{m['ttd_median']}/{m['ttd_p90']} |")
        if s in GATED:
            fails += [f"{s[5:]}: {x}" for x in gate(br, cr)]
        changed += [f"{s[5:]} {i} {bp[i]}->{cp[i]}" for i in bp if bp[i] != cp[i]]
    gl = [load_file(p) for p in gen]
    br, bp = run(base, gl)
    cr, cp = run(cand, gl)
    changed += [f"generated {i} {bp[i]}->{cp[i]}" for i in bp if bp[i] != cp[i]]
    fails += [f"generated: {x}" for x in gate(br, cr) if not x.startswith("newFP")]
    md += ["", "## Changed L0 peaks", ""] + [f"- {x}" for x in sorted(set(changed))]
    md += ["", f"## Verdict: {'FAIL' if fails else 'PASS'}", ""] + [f"- {x}" for x in fails]
    if not a.no_write and a.variant == "readout":
        (PROPOSALS / "rules-phone-b9clause.json").write_text(json.dumps(cd, ensure_ascii=False, indent=2) + "\n",
                                                            encoding="utf-8")
        (PROPOSALS / "b9clause-gate.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n".join(md))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
