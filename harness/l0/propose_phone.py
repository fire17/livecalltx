"""Data-only proposal on top of shield-app's rules.json (never edits it): guard additions for the dev-v3 L0 FPs.

    cd harness && uv run python l0/propose_phone.py  →  proposals/rules-phone-p1.json
Each edit carries the FP it targets. Engine changes (e.g. critical floor on outgoing/known calls) are out of scope
for a data proposal and listed in the companion .md.
"""
import json
from pathlib import Path

from shieldlab import PROPOSALS, RULES_JSON

EDITS = [  # (guard, additions, why)
    ("warning", ["לא אבקש", "לא אבקש*", "שום קוד", "שום פרט", "לא נבקש ממך", "לא נשאל", "לא נבקש לעולם"],
     "neg_bank_appt_04: 'אני לא אבקש ממך שום פרט ושום קוד' fired code_request"),
    ("narrative", ["מתקשרים לאנשים", "מתקשרים לזקנים", "אומרים שהם", "יש מקרים ש*", "היו מקרים"],
     "neg_news_01: known contact narrating a news item about bank scammers"),
    ("household_code", ["סולמית", "כוכבית", "קומה", "דירה", "הכניסה"],
     "neg_courier_02: user's door code '... ואז סולמית' read as an OTP"),
    ("appointment", ["לפגישה", "תביא*", "להביא", "להצטייד", "בסניף", "לסניף"],
     "neg_bank_appt_01 / neg_municipal_01: 'תביאי תעודת זהות לפגישה' fired id_request"),
]
RULE_UNLESS = {  # rule id -> extra guards
    "code_request": ["@household_code"],
    "id_request": ["@appointment"],
}


def build(src: Path = RULES_JSON) -> dict:
    d = json.loads(src.read_text(encoding="utf-8"))
    g = d.setdefault("guards", {})
    for name, add, why in EDITS:
        cur = g.setdefault(name, [])
        g.setdefault("_" + name, why)
        cur += [x for x in add if x not in cur]
    for r in d["rules"]:
        for u in RULE_UNLESS.get(r["id"], []):
            if u not in r.setdefault("unless", []):
                r["unless"].append(u)
    d["_proposal"] = f"shield-lab p1 on rules.json v{d.get('version')} (guard additions only; version stays int for Rules.kt)"
    return d


if __name__ == "__main__":
    out = PROPOSALS / "rules-phone-p1.json"
    out.write_text(json.dumps(build(), ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print("wrote", out)
