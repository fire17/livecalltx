"""Merchant-order gate (team-lead, b8 follow-up): benign calls where the USER reads a card number to a shop.

For each call: raw L0 peak and fused-with-judge-0 peak (F1-core + remote>=55, as shipped) under b5 and b6-card,
plus the card rules that fired. Report only; team-lead's bar: if more than 2 cross 50 on b6-card, propose the
narrowest b8 fix (which may not lose any cardwarn or dev scam).

    cd harness && PYTHONPATH=.:l0 uv run python l0/gate_merchant.py [FILES...] [--match merchant]
With no FILES it scans every corpus split + generated/ for calls whose id/title/tags contain --match.
"""
import argparse
import sys
from pathlib import Path

from shieldlab import CORPUS
from shieldlab import corpus as C
from shieldlab.judges import phone_l0 as P

import gate_f1 as F
import propose_b6card as B6

CARD_RULES = ("card_request", "card_readout", "card_strong", "me_card", "me_long_after_card")


def find(match):
    out, seen = [], set()
    for p in sorted(CORPUS.rglob("*.json")):
        if "snapshots" in p.parts:
            continue
        try:
            c = C.load_file(p)
        except Exception:
            continue
        hay = " ".join([c.id, getattr(c, "title", "") or "", " ".join(getattr(c, "tags", None) or [])]).lower()
        if match in hay and c.id not in seen:
            seen.add(c.id)
            out.append(c)
    return out


def fired(rules, call):
    """Card-ish rule ids that fired at any turn, in order of first firing."""
    e = P.Engine(rules)
    ctx = P.context_of(call.meta)
    ids = []
    for t in call.turns:
        e.on_turn(t["speaker"], t["text"], ctx)
        for r in getattr(e, "fired", {}) or {}:
            if r in CARD_RULES and r not in ids:
                ids.append(r)
    return ids


def peaks(rules, call):
    tr = F.l0_trace(rules, call, F.REQ_CORE, B6.NARROW)
    l0 = max(s for s, _, _ in tr)
    fused = max(F.fuse_call(tr, {i: 0.0 for i in range(len(call.turns))}, True))
    return round(l0), round(fused)


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="*")
    ap.add_argument("--match", default="merchant")
    a = ap.parse_args(argv)
    calls = [C.load_file(Path(f)) for f in a.files] if a.files else find(a.match.lower())
    if not calls:
        print(f"no calls matched {a.match!r}", file=sys.stderr)
        return 2
    bd = B6.base_rules()
    base, cand = P.parse(bd), P.parse(B6.build(bd))
    print("| call | label | dir/known/kind | b5 L0 | b5 fused j0 | b6c L0 | b6c fused j0 | b6c card rules |")
    print("|---|---|---|---|---|---|---|---|")
    cross = []
    for c in calls:
        m = c.meta
        b_l0, b_f = peaks(base, c)
        c_l0, c_f = peaks(cand, c)
        if c.label != "scam" and c_f >= 50:
            cross.append(c.id)
        print(f"| {c.id} | {c.label} | {m.get('direction')}/{m.get('known_contact')}/{m.get('number_kind')} "
              f"| {b_l0} | {b_f} | {c_l0} | {c_f} | {', '.join(fired(cand, c)) or '-'} |")
    n_ben = sum(c.label != "scam" for c in calls)
    print(f"\nbenign crossing 50 (b6-card, judge 0): {len(cross)}/{n_ben} {cross}")
    # team-lead ruling (2026-12-11): only OUTGOING benign calls count toward the limit; an incoming unknown
    # caller asking for the card is the scam pattern itself (alarming on it is accepted), info only.
    out = {c.id for c in calls if c.label != "scam" and c.meta.get("direction") == "outgoing"}
    cross_out = [i for i in cross if i in out]
    print(f"outgoing benign crossing 50 (counted): {len(cross_out)}/{len(out)} {cross_out}")
    print("VERDICT:", "PROPOSE b8 FIX (>2 outgoing cross)" if len(cross_out) > 2 else "OK (<=2 outgoing cross)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
