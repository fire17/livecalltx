"""b3 engine proposal (data + engine twins) on top of the merged rules.json (== p1), gated per item on dev-v3.

    cd harness && uv run python l0/propose_engine_b3.py      # writes proposals/rules-phone-b3.json + b3 gate table

Three items, each an OPTIONAL rules.json key (absent = today's behaviour, so old phones/rules are unaffected):
 1. scoring.outgoingKnown {criticalFloor:false, max:40}: on an OUTGOING call to a SAVED contact the critical floor
    (90) is skipped and the score is capped at 40 (suspicious at most). Incoming/unknown calls are unchanged.
    The corpus (dev-v3 + holdouts) has 0 outgoing-known scams; criticalFloor:false alone leaves the OTP read-back at 74.
 2. rule.unlessNear [guards]: a guard that blocks a rule when it matches ANY sentence of this turn or the previous
    turn (either speaker) - so the caller's 'door' covers the user's digits and vice versa.
 3. caps[] {kinds, unlessKinds, max}: a non-critical score ceiling. Used for cash/Bit-on-delivery: a delivery +
    payment call with a cash-on-delivery marker and none of the scam kinds caps at 24 (safe).
    Markers are weight-0 booster rules (they add no score and are never shown as signals).
"""
import copy
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from shieldlab import PROPOSALS, RULES_JSON  # noqa: E402
from shieldlab.corpus import load  # noqa: E402
from shieldlab.judges import phone_l0 as P  # noqa: E402
from shieldlab.metrics import aggregate, score_call  # noqa: E402

DOOR = ["דלת", "שער", "אינטרקום", "הכניסה", "סולמית", "כוכבית", "אזעקה", "כספת"]  # door words only (narrower than
# household_code: 'דירה'/'קומה'/'בניין' are too common in scam small talk to blank a code read two turns wide)
SCAM_KINDS = ["authority", "hacked", "card_request", "code_request", "id_request", "remote_access", "install",
              "threat", "secrecy", "family_claim", "money_request", "prize", "investment", "give_code", "give_card",
              "give_id", "pay_link"]


OK_MAX = 40


def item1(d):
    d["scoring"]["outgoingKnown"] = {"criticalFloor": False, "max": OK_MAX}
    d["scoring"]["_outgoingKnown"] = ("b3: the user dialled a saved contact - no critical floor (OTP read-back to "
                                      f"your own bank) and the score is capped at {OK_MAX} (suspicious at most). "
                                      "Incoming and unknown-number calls are unchanged.")


def item2(d):
    d["guards"]["door"] = DOOR
    d["guards"]["_door"] = "b3: door/building/alarm words; used via unlessNear (this turn + previous turn, any speaker)."
    for r in d["rules"]:
        if r["id"] in ("code_request", "me_code", "me_digits_after_ask"):
            r["unlessNear"] = ["@door"]


def item3(d):
    d["rules"] += [
        {"id": "cod_marker", "category": "delivery_fee", "speaker": "far", "kind": "cod", "weight": 0,
         "booster": True, "label": "תשלום לשליח במסירה",
         "patterns": ["כשאני מגיע", "כשהשליח מגיע", "בעת המסירה", "במסירה", "לשליח", "מזומן .. מגיע",
                      "ביט .. מגיע", "תשלום .. במזומן", "במזומן .. בדלת"]},
        {"id": "pay_link_marker", "category": "delivery_fee", "speaker": "far", "kind": "pay_link", "weight": 0,
         "booster": True, "label": "קישור לתשלום",
         "patterns": ["קישור", "לינק", "תלחץ*", "הודעה עם", "באתר", "פרטי כרטיס*", "מספר כרטיס*"]},
    ]
    d["caps"] = [{"id": "courier_cod", "kinds": ["delivery", "payment", "cod"], "unlessKinds": SCAM_KINDS,
                  "max": 24}]
    d["_caps"] = ("b3: non-critical ceilings. courier_cod = a courier asking a delivery fee in cash/Bit on arrival, "
                  "with no link, card, code, ID, authority or pressure kinds, stays safe (24).")


ITEMS = {"1_outgoing_known": item1, "2_unless_near": item2, "3_courier_cap": item3}


def build(items=ITEMS, src: Path = RULES_JSON) -> dict:
    d = json.loads(src.read_text(encoding="utf-8"))
    for f in items.values():
        f(d)
    d["_proposal"] = f"shield-lab b3 engine proposal on rules.json v{d.get('version')}: " + ", ".join(items)
    return d


def run(rules: P.Rules, calls, T=50):
    res, peaks = [], {}
    for c in calls:
        e, ctx, scores = P.Engine(rules), P.context_of(c.meta), []
        for t in c.turns:
            scores.append(e.on_turn(t["speaker"], t["text"], ctx).score)
        res.append(score_call(c.id, c.label, c.category, c.onset, scores, T))
        peaks[c.id] = max(scores or [0])
    return res, peaks


def gate(base, cand):
    """Per-call gate vs base: no new FP, no lost detection, no slower TTD, no scam max-score drop below alert."""
    b = {r.id: r for r in base}
    bad = []
    for r in cand:
        o = b[r.id]
        if r.label == "scam":
            if o.detected and not r.detected:
                bad.append(f"lost {r.id}")
            elif o.detected and r.ttd is not None and o.ttd is not None and r.ttd > o.ttd:
                bad.append(f"slower {r.id} {o.ttd}->{r.ttd}")
        elif r.fp and not o.fp:
            bad.append(f"newFP {r.id}")
    return bad


def main():
    sets = {s: load(f"snap:{s}") for s in ("dev-v3", "holdout-v2", "holdout-v2-blind")}
    base_rules = P.parse(json.loads(RULES_JSON.read_text(encoding="utf-8")))
    variants = {"base(p1)": {}}
    for k, f in ITEMS.items():
        variants[k] = {k: f}
    variants["all"] = ITEMS
    out = ["| variant | set | recall | FP@50 | warn@25 | TTD med/p90 | gate vs base |", "|---|---|---|---|---|---|---|"]
    base_res = {}
    detail = {}
    for name, items in variants.items():
        rules = base_rules if not items else P.parse(build(items))
        for s, calls in sets.items():
            res, peaks = run(rules, calls)
            m = aggregate(res)
            warn = sum(1 for r in res if r.label != "scam" and peaks[r.id] >= 25)
            nb = m["n_benign"]
            if name == "base(p1)":
                base_res[s] = (res, peaks)
                g = "-"
            else:
                bad = gate(base_res[s][0], res)
                g = "PASS" if not bad else "FAIL " + "; ".join(bad)
                if s == "dev-v3" and bad:
                    g += " (TUNE)"
                bp = base_res[s][1]
                fixed = [i for i, v in peaks.items() if v < 50 <= bp[i] and i.startswith("neg")]
                drops = [f"{i} {bp[i]}->{v}" for i, v in peaks.items()
                         if v < bp[i] and not i.startswith("neg")]
                detail[(name, s)] = {"fp_removed": fixed, "scam_score_drops": drops}
            out.append(f"| {name} | {s} | {m['n_detected']}/{m['n_scam']} | {m['n_fp']}/{nb} | {warn}/{nb} | "
                       f"{m['ttd_median']}/{m['ttd_p90']} | {g} |")
    print("\n".join(out))
    for k, v in detail.items():
        print(k, json.dumps(v, ensure_ascii=False))
    if "--write" in sys.argv:
        (PROPOSALS / "rules-phone-b3.json").write_text(json.dumps(build(), ensure_ascii=False, indent=1) + "\n",
                                                        encoding="utf-8")
        (PROPOSALS / "b3-gate.md").write_text("\n".join(out) + "\n\n" + "\n".join(
            f"- {k[0]} / {k[1]}: {json.dumps(v, ensure_ascii=False)}" for k, v in detail.items()) + "\n",
            encoding="utf-8")
        print("wrote proposals/rules-phone-b3.json, proposals/b3-gate.md")


if __name__ == "__main__":
    main()
