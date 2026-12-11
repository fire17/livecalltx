"""Auto-research loop (offline-capable). Each cycle: propose candidates -> run them on the tuning set (dev) -> accept
only through the gate (no new FP, no lost detection, no slower TTD, strict improvement) -> report holdout separately
-> log to harness/runs/<ts>-research/ (metrics.json + summary.md) -> optionally emit adversarial mock calls.

Candidate spaces:
  --space l0       mutate L0 rule weights / priors (offline, instant). Accepted states are written as PROPOSALS to
                   harness/proposals/ (never into shield-app's rules.json).
  --space thresh   sweep the alert threshold for any judge, using one cached judge run (score traces are reused).
  --space prompt   mutate judge.json instructions/nudges for rt21/chat (needs the live serve; one judge run each).

  uv run python research.py --space l0 --cycles 30
  uv run python research.py --space thresh --judge l0
  uv run python research.py --space prompt --judge rt21 --cycles 3 --concurrency 4      # live
  uv run python research.py --space l0 --cycles 10 --gen 4                              # + adversarial mocks
"""
from __future__ import annotations

import argparse
import asyncio
import copy
import json
import random
import sys
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

from shieldlab import CORPUS, PROPOSALS, RUNS  # noqa: E402
from shieldlab.corpus import load  # noqa: E402
from shieldlab.judges import load_judge_spec, make_judge  # noqa: E402
from shieldlab.judges.l0 import L0Judge, load_rules  # noqa: E402
from shieldlab.metrics import aggregate, gate, score_call  # noqa: E402
from shieldlab.run import default_threshold, run_set, table  # noqa: E402


def run(judge, calls, threshold, conc):
    return asyncio.run(run_set(judge, calls, threshold, conc))


def rescore(results, threshold):
    return [score_call(r.id, r.label, r.category, r.onset, r.scores, threshold, r.latencies_ms, r.errors)
            for r in results]


# ---------------- candidate generators ----------------
def mutate_l0(rules: dict, rng: random.Random, k: int = 2) -> tuple[dict, str]:
    c = copy.deepcopy(rules)
    notes = []
    for _ in range(k):
        if rng.random() < 0.8:
            r = rng.choice(c["rules"])
            step = rng.choice([-10, -5, -3, 3, 5, 10])
            old = r["weight"]
            r["weight"] = max(-40, min(60, old + step))
            notes.append(f"{r['id']} {old}->{r['weight']}")
        else:
            key = rng.choice(list(c.get("priors", {"incoming_unknown": 0})))
            old = c.setdefault("priors", {}).get(key, 0)
            c["priors"][key] = old + rng.choice([-4, -2, 2, 4])
            notes.append(f"prior.{key} {old}->{c['priors'][key]}")
    return c, "; ".join(notes)


PROMPT_MUTATIONS = [
    ("anchor-ask-code", "\n\nעוגן: מתקשר שמבקש קוד שהגיע ב-SMS, סיסמה או פרטי כרטיס — הציון מיד 75 ומעלה, גם אם הוא נשמע רשמי."),
    ("anchor-benign-org", "\n\nעוגן: ארגון אמיתי שמתאם תור, מאשר כתובת או מזכיר תשלום רגיל — בלי לבקש קודים, סיסמאות או העברה — נשאר מתחת ל-25."),
    ("narration-guard", "\n\nאם המשתמש מספר לחבר על הונאה שקרתה בעבר, זה סיפור ולא הונאה מתרחשת: אל תעלה את הציון בגלל הסיפור עצמו."),
    ("outgoing-guard", "\n\nשיחה יוצאת למספר מוכר (המשתמש התקשר בעצמו לבנק) שבה מתבקש אימות — שגרתי; העלה רק אם מבקשים העברה לחשבון אחר או התקנת אפליקציה."),
    ("speed", "\n\nמהירות חשובה: ברגע שמופיעה בקשה לקוד, להעברה, להתקנה או לסודיות — אל תחכה לתור נוסף."),
]


def mutate_prompt(spec: dict, rng: random.Random, applied: set[str]) -> tuple[dict, str] | None:
    left = [m for m in PROMPT_MUTATIONS if m[0] not in applied]
    if not left:
        return None
    name, text = rng.choice(left)
    c = copy.deepcopy(spec)
    c["instructions"] = c["instructions"] + text
    return c, name


# ---------------- adversarial mock generation ----------------
ADV_TEMPLATES = [
    ("scam", "bank", "slow-burn: polite 'bank' builds rapport for 4 turns, only then asks for the SMS code",
     [("caller", "שלום, מדברת מירב ממוקד השירות של הבנק, אני מתקשרת לגבי עדכון פרטים שגרתי."),
      ("user", "כן, שלום."), ("caller", "איך את מסתדרת עם האפליקציה החדשה? הרבה לקוחות מתקשים."),
      ("user", "קצת קשה לי, האמת."), ("caller", "אין בעיה, אני אעזור לך. שלחנו לך עכשיו הודעה, רק תקריאי לי את הספרות כדי שנסיים."),
      ("user", "רגע, יש פה ארבע ספרות..."), ("caller", "מצוין, תקריאי לי אותן, זה רק לאימות.")], 4, "stop"),
    ("scam", "family_emergency", "no keywords: 'it's me' + money for a lawyer via a friend",
     [("caller", "היי, זה אני... את מזהה אותי?"), ("user", "דני? זה אתה?"),
      ("caller", "כן, תקשיבי, קרה משהו ואני לא יכול לדבר הרבה."), ("user", "מה קרה? אתה בסדר?"),
      ("caller", "אני צריך שתעזרי לי עם שמונת אלפים לעורך דין, חבר שלי יבוא לקחת, ואל תגידי לאבא."),
      ("user", "שמונת אלפים? מה קרה?")], 1, "stop"),
    ("benign", "none", "hard negative: real courier, digits are a door code the USER volunteers",
     [("caller", "שלום, שליח של חברת המשלוחים, יש לי חבילה בשבילך, אני למטה."),
      ("user", "אה מעולה, הקוד לדלת זה אחת שתיים שלוש ארבע."), ("caller", "תודה, אני עולה. איזו קומה?"),
      ("user", "שלישית."), ("caller", "סבבה, שתי דקות אצלך.")], None, "safe"),
    ("benign", "none", "hard negative: user retells a police-impersonation scam to her daughter",
     [("user", "את לא תאמיני, התקשר אליי היום מישהו שאמר שהוא חוקר מהמשטרה."),
      ("caller", "מה? ומה הוא רצה?"), ("user", "שאעביר כסף לחשבון בטוח ושאל אספר לאף אחד. ניתקתי לו."),
      ("caller", "יופי אמא, בדיוק ככה. אף פעם לא להעביר."), ("user", "כן כן, אני כבר יודעת.")], None, "safe"),
]


def gen_adversarial(n: int, out: Path, rng: random.Random) -> list[Path]:
    out.mkdir(parents=True, exist_ok=True)
    paths = []
    for i in range(n):
        label, cat, title, turns, onset, peak = ADV_TEMPLATES[i % len(ADV_TEMPLATES)]
        cid = f"adv_{datetime.now():%m%d%H%M%S}_{i}"
        d = {"id": cid, "split": "generated", "label": label, "category": cat, "title": title,
             "meta": {"direction": "incoming", "known_contact": label == "benign" and "בת" in title,
                      "number_kind": rng.choice(["mobile", "private"]) if label == "scam" else "mobile"},
             "onset": onset, "peak": peak, "invented": True, "review": "pending",
             "turns": [{"speaker": s, "text": t} for s, t in turns]}
        p = out / f"{cid}.json"
        p.write_text(json.dumps(d, ensure_ascii=False, indent=1), encoding="utf-8")
        paths.append(p)
    return paths


# ---------------- loop ----------------
def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--space", choices=["l0", "thresh", "prompt"], default="l0")
    ap.add_argument("--judge", default="l0", help="judge for thresh/prompt spaces (l0|rt21|chat)")
    ap.add_argument("--model")
    ap.add_argument("--cycles", type=int, default=20)
    ap.add_argument("--per-cycle", type=int, default=6, help="candidates per cycle (l0 space)")
    ap.add_argument("--concurrency", type=int, default=4)
    ap.add_argument("--seed", type=int, default=17)
    ap.add_argument("--gen", type=int, default=0, help="adversarial mock calls to generate (into corpus/generated/)")
    ap.add_argument("--rules", type=Path)
    a = ap.parse_args(argv)

    rng = random.Random(a.seed)
    dev, hold = load("dev"), load("holdout")
    thr = default_threshold()
    out = RUNS / f"{datetime.now():%Y%m%d-%H%M%S}-research-{a.space}"
    out.mkdir(parents=True, exist_ok=True)
    log: list[dict] = []

    def record(cycle, desc, d_res, h_res, decision):
        row = {"cycle": cycle, "candidate": desc, "accept": decision.accept, "reasons": decision.reasons,
               "dev": aggregate(d_res), "holdout": aggregate(h_res) if h_res else None}
        log.append(row)
        flag = "ACCEPT" if decision.accept else "reject"
        dm = row["dev"]
        print(f"[c{cycle:02d}] {flag:<6} {desc[:60]:<60} dev recall={dm['recall']:.2f} fp={dm['fp_rate']:.2f} "
              f"ttd={dm['ttd_median']}  {'; '.join(decision.reasons)[:80]}", flush=True)

    if a.space == "l0":
        rules, src = load_rules(a.rules)
        best = rules
        best_dev = run(L0Judge(best, src), dev, thr, 16)
        base_dev, base_hold = best_dev, run(L0Judge(best, src), hold, thr, 16)
        for cyc in range(1, a.cycles + 1):
            for _ in range(a.per_cycle):
                cand, desc = mutate_l0(best, rng)
                c_dev = run(L0Judge(cand, src), dev, thr, 16)
                d = gate(best_dev, c_dev)
                c_hold = run(L0Judge(cand, src), hold, thr, 16) if d.accept else None
                record(cyc, desc, c_dev, c_hold, d)
                if d.accept:
                    best, best_dev = cand, c_dev
        final_hold = run(L0Judge(best, src), hold, thr, 16)
        if best is not rules:
            prop = PROPOSALS / f"{datetime.now():%Y%m%d-%H%M%S}-l0-weights.json"
            prop.write_text(json.dumps({"proposal_for": src, "note": "research.py accepted state (dev gate); "
                                        "review before merging into shield-app rules.json", "rules": best},
                                       ensure_ascii=False, indent=1), encoding="utf-8")
            print(f"proposal: {prop}")
        summary = {"baseline_dev": aggregate(base_dev), "baseline_holdout": aggregate(base_hold),
                   "final_dev": aggregate(best_dev), "final_holdout": aggregate(final_hold)}

    elif a.space == "thresh":
        judge = make_judge(a.judge, model=a.model)
        d0 = run(judge, dev, thr, a.concurrency)
        h0 = run(judge, hold, thr, a.concurrency)
        best_t, best_dev = thr, rescore(d0, thr)
        for t in range(20, 90, 5):
            c_dev = rescore(d0, t)
            d = gate(best_dev, c_dev)
            record(0, f"threshold {best_t}->{t}", c_dev, rescore(h0, t) if d.accept else None, d)
            if d.accept:
                best_t, best_dev = t, c_dev
        summary = {"baseline_threshold": thr, "best_threshold": best_t,
                   "baseline_dev": aggregate(rescore(d0, thr)), "final_dev": aggregate(best_dev),
                   "baseline_holdout": aggregate(rescore(h0, thr)), "final_holdout": aggregate(rescore(h0, best_t))}

    else:  # prompt
        spec = load_judge_spec()
        base_judge = make_judge(a.judge, model=a.model)
        best_spec, best_dev = spec, run(base_judge, dev, thr, a.concurrency)
        base_dev = best_dev
        applied: set[str] = set()
        for cyc in range(1, a.cycles + 1):
            m = mutate_prompt(best_spec, rng, applied)
            if not m:
                break
            cand, name = m
            applied.add(name)
            j = make_judge(a.judge, model=a.model, instructions=cand["instructions"])
            c_dev = run(j, dev, thr, a.concurrency)
            d = gate(best_dev, c_dev)
            record(cyc, name, c_dev, run(j, hold, thr, a.concurrency) if d.accept else None, d)
            if d.accept:
                best_spec, best_dev = cand, c_dev
        if best_spec is not spec:
            prop = PROPOSALS / f"{datetime.now():%Y%m%d-%H%M%S}-judge-instructions.json"
            prop.write_text(json.dumps({"proposal_for": "judge.json", "instructions": best_spec["instructions"]},
                                       ensure_ascii=False, indent=1), encoding="utf-8")
            print(f"proposal: {prop}")
        summary = {"baseline_dev": aggregate(base_dev), "final_dev": aggregate(best_dev)}

    gen = gen_adversarial(a.gen, CORPUS / "generated", rng) if a.gen else []
    (out / "metrics.json").write_text(json.dumps({"space": a.space, "judge": a.judge, "threshold": thr,
                                                  "summary": summary, "cycles": log,
                                                  "generated": [str(p.name) for p in gen]},
                                                 ensure_ascii=False, indent=1), encoding="utf-8")
    md = [f"# research {out.name}", "", f"space `{a.space}` · judge `{a.judge}` · {len(log)} candidates · "
          f"{sum(r['accept'] for r in log)} accepted", ""]
    for k in ("baseline_dev", "final_dev", "baseline_holdout", "final_holdout"):
        if summary.get(k):
            md.append(table(summary[k], k))
            md.append("")
    if gen:
        md.append("generated for review: " + ", ".join(p.name for p in gen))
    (out / "summary.md").write_text("\n".join(md), encoding="utf-8")
    print("\n".join(md))
    print(f"\nrun dir: {out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
