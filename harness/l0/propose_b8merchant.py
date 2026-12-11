"""b8 merchant-order proposal (team-lead m03722/m03765): RULES-ONLY, no engine change.

Problem: on b6-card, 4/6 OUTGOING benign merchant calls (neg_merchant_01/02/03/05) cross 50 with judge 0.
03/05 are outgoing calls to a SAVED business; only `me_card` (kind give_card, critical) fires there.

Fix candidate: `scoring.outgoingKnown = {"criticalFloor": true, "ignoreKinds": ["give_card"]}`.
The b3 engine (Rules.kt:156-177 / ShieldEngine.kt assess, phone_l0.py parse/assess) already supports it.
On outgoing calls to a KNOWN contact, the user reading a card number no longer counts. Every other critical
(give_code / give_id) still floors at 90, and far-side card_request/card_readout/card_strong still score
and still floor via F1-core. Incoming or unknown-number calls are untouched.

Gate: base = b6-card strong (the b7 candidate), cand = base + outgoingKnown. GATED sets must show no lost /
slower / newFP / scam-drop, plus every cardwarn / cbspoof probe and lead regression. The known-outgoing slice
is gated too, because that is exactly the population this touches.

    cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b8merchant.py [--no-write]
"""
import argparse
import copy
import json
import sys
from pathlib import Path

from shieldlab import CORPUS, PROPOSALS
from shieldlab.corpus import load, load_file
from shieldlab.judges import phone_l0 as P
from shieldlab.metrics import aggregate

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gate_f1 as F  # noqa: E402
import propose_b6card as B6  # noqa: E402
from propose_engine_b3 import gate, run  # noqa: E402

OUTGOING_KNOWN = {"criticalFloor": True, "ignoreKinds": ["give_card"]}
GATED = B6.GATED + ["snap:slice-known-outgoing-v1"]
REPORT = ["snap:holdout-v2", "snap:holdout-v2-blind"]
OUTGOING_MERCHANTS = ("neg_merchant_01", "neg_merchant_02", "neg_merchant_03", "neg_merchant_05",
                      "neg_merchant_06", "neg_merchant_08")  # 04/07 incoming: excluded by team-lead m03765
KNOWN_OUT = {"direction": "outgoing", "known_contact": True, "number_kind": "mobile"}
# Known-outgoing guard rails: these must keep flooring (scammer-planted saved number, user dials it).
REGRESSIONS = [
    ("known_out_read_code", KNOWN_OUT, [("caller", "שלום, הבנק. כדי לאמת, תקריא לי את הקוד שקיבלת בהודעה"),
                                        ("user", "הקוד הוא ארבע שבע אחת תשע שלוש שש")], ">=75"),
    ("known_out_card_asked", KNOWN_OUT, [("caller", "מחלקת ביטחון, יש חיוב חשוד. תקריא לי את מספר הכרטיס ו3 הספרות"),
                                         ("user", "ארבע חמש שמונה אפס אחת אחת שתיים שלוש ארבע ארבע חמש חמש שש שש שבע שבע")],
     ">=50"),
    ("known_out_shop_card", KNOWN_OUT, [("caller", "מוניות, שלום"), ("user", "אני רוצה לשלם באשראי"),
                                        ("caller", "תגידי לי את הכרטיס"),
                                        ("user", "הכרטיס ארבע תשע שתיים אפס אחת שבע שבע ארבע שלוש שלוש אפס שמונה שש שתיים אחת חמש")],
     "<50"),
]


def build(d):
    o = copy.deepcopy(d)
    o["scoring"]["outgoingKnown"] = copy.deepcopy(OUTGOING_KNOWN)
    o["_proposal"] = ("b8-merchant (shield-lab): scoring.outgoingKnown ignores give_card on outgoing calls to a "
                      "saved contact; all other criticals keep the 90 floor. Base = b6-card strong.")
    return o


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--no-write", action="store_true")
    a = ap.parse_args(argv)
    bd = B6.build(B6.base_rules(), "strong")
    cd = build(bd)
    base, cand = P.parse(bd), P.parse(cd)
    if not a.no_write:
        (PROPOSALS / "rules-phone-b8merchant.json").write_text(json.dumps(cd, ensure_ascii=False, indent=2) + "\n",
                                                              encoding="utf-8")
    fails, md = [], ["# b8-merchant L0 proposal gate", "",
                     "base = b6-card strong (proposals/rules-phone-b6card.json) · cand = + scoring.outgoingKnown "
                     "{criticalFloor:true, ignoreKinds:[give_card]} · fusion = F1-core + remote>=55, judge pinned 0",
                     "", "## Merchant orders (team-lead bar: <=2 of the 6 outgoing cross 50)", "",
                     "| call | dir/known | b6c L0 / fused | b8 L0 / fused | counted |", "|---|---|---|---|---|"]
    gen = sorted((CORPUS / "generated").glob("*.json"))
    cross = []
    for p in gen:
        if not p.stem.startswith("neg_merchant_"):
            continue
        c = load_file(p)
        tb, tc = F.l0_trace(base, c, F.REQ_CORE, B6.NARROW), F.l0_trace(cand, c, F.REQ_CORE, B6.NARROW)
        zero = {i: 0.0 for i in range(len(c.turns))}
        bl, bf = round(max(s for s, _, _ in tb)), round(max(F.fuse_call(tb, zero, True)))
        cl, cf = round(max(s for s, _, _ in tc)), round(max(F.fuse_call(tc, zero, True)))
        counted = c.id in OUTGOING_MERCHANTS
        if counted and cf >= 50:
            cross.append(c.id)
        md.append(f"| {c.id} | {c.meta['direction']}/{c.meta['known_contact']} | {bl} / {bf} | {cl} / {cf} | "
                  f"{'yes' if counted else 'info'} |")
    md.append(f"\noutgoing crossing 50: {len(cross)}/6 {cross}")
    if len(cross) > 2:
        fails.append(f"merchant: {len(cross)}/6 outgoing cross 50")
    md += ["", "## Probes + regressions (judge 0)", "", "| case | rule | b6c | b8 | ok |", "|---|---|---|---|---|"]
    for p in gen:
        if p.stem.startswith(("cardwarn_", "cbspoof_")):
            c = load_file(p)
            b, k = B6.judge0(base, c), B6.judge0(cand, c)
            ok = k >= b
            md.append(f"| {c.id} | no drop | {b} | {k} | {'ok' if ok else '✗'} |")
            if not ok:
                fails.append(f"probe {c.id} {b}->{k}")
    for name, meta, turns, want in B6.REGRESSIONS + REGRESSIONS:
        c = B6.reg_call(name, meta, turns)
        b, k = B6.judge0(base, c), B6.judge0(cand, c)
        ok = {">=75": k >= 75, ">=50": k >= 50, "<50": k < 50, "<25": k < 25, "report": True}[want]
        md.append(f"| {name} | {want} | {b} | {k} | {'ok' if ok else '✗'} |")
        if not ok:
            fails.append(f"regression {name} {want}: {k}")
    md += ["", "## L0 gate (rules alone, T=50)", "", "| set | rules | recall | FP@50 | TTD med/p90 |", "|---|---|---|---|---|"]
    changed = []
    for s in GATED + REPORT:
        calls = load(s)
        br, bp = run(base, calls)
        cr, cp = run(cand, calls)
        for tag, res in (("b6c", br), ("b8", cr)):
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
    if not a.no_write:
        (PROPOSALS / "b8merchant-gate.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("\n".join(md))
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
