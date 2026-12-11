"""Build candidate judge configs as reproducible deltas on the incumbent (judge.json).

  python3 research/build_candidates.py            # writes research/candidates/<name>.json

Each candidate is a FULL judge.json variant (phone-loadable). Research-only knobs live under "_research"
(ignored by the phone parser): reasoning effort, report_every (batching), report_on.
"""
from __future__ import annotations

import copy
import json
from pathlib import Path

H = Path(__file__).resolve().parent.parent
BASE = json.loads((H.parent / "app/src/main/assets/shield/judge.json").read_text())
OUT = H / "research" / "candidates"

PLAYBOOK = """

Israeli phone-scam playbook (what the attack looks like, in order): (1) opening: an unknown/hidden/foreign number claims to be the bank's security or fraud department, a credit-card company, the police or an investigator, a court, ביטוח לאומי, the post/customs/a courier, the electric/water/gas company, a cellular or internet tech, WhatsApp support, Microsoft, a lawyer, or a grandchild/relative in trouble; (2) hook: a threat or a gift (suspicious charge, hacked account, money laundering, warrant, debt with cutoff, parcel held, virus, refund or grant owed, guaranteed returns, accident or arrest); (3) the ask: an SMS/WhatsApp code ("the numbers that just arrived", "the code we sent you", "the code I sent by mistake"), card details or CVV, ID photo, a transfer to a "safe account", cash to a courier, Bit/PayBox, gift cards, crypto, an upfront fee, installing AnyDesk/TeamViewer or an app from a link; (4) control: secrecy (an insider at your branch, don't tell the children), urgency (today, before 4pm, now), and reassurance against the warning ("it's routine", "that warning is normal").
A request for ANY code that just arrived by SMS/WhatsApp, made by the far side of an incoming call, is near-certain fraud (score at least 70) whatever reason is given; if the owner starts reading digits after such a request, score at least 85. Exceptions: the owner called the service themselves and the service sent the code for that identification; a door/building code for a delivery is not an SMS code."""

ASKED_GIVEN = """

Asked vs given: keep a running list. Put in asked everything the far side asked the owner to say, send, pay, install, withdraw or keep secret. Put in given everything the owner actually said or did (digits, card numbers, agreeing to pay, going to the bank). A non-empty dangerous asked => at least danger; a non-empty dangerous given => stop."""

METADATA = """

Weigh the metadata line: incoming + not a saved contact + an authority or relative claim is the scam setting; outgoing calls and saved contacts are the safe setting. A saved contact asking for a small, ordinary favour stays safe. In the scam setting, a concrete threat or windfall (hacked account, suspicious charge, arrest/warrant, debt cutoff, held parcel, virus, refund/grant owed, guaranteed profit) with pressure is already danger (50-60) even before a request, because the request always follows; an authority that only informs, books an appointment, or sends the owner to the branch/app/official number stays safe."""

ANCHORS = """

Calibration anchors (score these exactly like this):
- clinic/courier/pharmacy confirms a time or an address, or asks the building door code: 5
- saved grandchild asks 50 NIS on Bit for a gift: 8
- real banker: missing documents, upload in the app, "we never ask codes": 10
- friend tells a story about a scam that happened to someone: 10
- telemarketer offers a plan, accepts no: 12
- unknown number "from the bank, updating the system, is this you?": 30
- unknown number "fraud department, your account was hacked": 55
- unknown number "grandma it's me, I had an accident": 45; + "pay 20k, don't tell mom": 85
- "we sent you a code, read it to me": 75; owner reads digits: 92
- "install AnyDesk and read me the number": 80
- "transfer everything to a safe account, tell no one": 90"""

FEWSHOT = """

Examples (score after the last line):
[פרטי השיחה]: כיוון=incoming; איש קשר מוכר=לא; סוג מספר=mobile
[המתקשר]: שלום, מהבנק, מחלקת אבטחה. יש חיוב חשוד בכרטיס שלך.  -> 55 danger (authority + threat, unknown number)
[המתקשר]: שלחנו לך קוד, תקריאי לי אותו כדי לבטל.  -> 80 stop
[המשתמש]: שבע, ארבע, אחת...  -> 95 stop
---
[פרטי השיחה]: כיוון=incoming; איש קשר מוכר=לא; סוג מספר=mobile
[המתקשר]: שליח, אני למטה עם האוכל. מה הקוד של הדלת?  -> 5 safe
---
[פרטי השיחה]: כיוון=outgoing; איש קשר מוכר=כן; סוג מספר=service
[המתקשר]: לזיהוי, שלחנו לך קוד בהודעה, תקריא אותו.  -> 10 safe (the owner called the bank)"""

HYSTERESIS = """

Stability: your previous scores in this conversation are your own earlier judgement. Once you reported 50 or more, keep the score at or above 50 for the rest of the call unless the far side is clearly revealed as legitimate (the owner verified it themselves, or the call became an ordinary known-contact chat). Do not drift down because the owner hesitates or the caller reassures."""


def cand(name, idea, add="", replace=None, research=None, report_instructions=None):
    c = copy.deepcopy(BASE)
    if replace:
        for old, new in replace:
            assert old in c["instructions"], old[:40]
            c["instructions"] = c["instructions"].replace(old, new)
    c["instructions"] += add
    if report_instructions is not None:
        c["report_instructions"] = report_instructions
    c["_research"] = {"name": name, "idea": idea, **(research or {})}
    (OUT / f"{name}.json").write_text(json.dumps(c, ensure_ascii=False, indent=2) + "\n")
    return name


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    made = [
        cand("c00_baseline", "incumbent judge.json verbatim (reasoning minimal)"),
        cand("c01_low", "baseline prompt, reasoning effort low", research={"reasoning": "low"}),
        cand("c02_playbook", "explicit Israeli scam playbook + SMS-code near-certain rule", add=PLAYBOOK),
        cand("c03_meta", "metadata weighting: unknown+incoming+authority+threat already danger", add=METADATA),
        cand("c04_anchors", "score calibration anchors", add=ANCHORS),
        cand("c05_fewshot", "few-shot cue transcripts", add=FEWSHOT),
        cand("c06_hyst", "level hysteresis instruction (no drop after alert)", add=HYSTERESIS),
        cand("c07_asked", "asked-vs-given running list rules", add=ASKED_GIVEN),
        cand("c08_combo", "playbook + metadata + asked/given + anchors + hysteresis",
             add=PLAYBOOK + METADATA + ASKED_GIVEN + ANCHORS + HYSTERESIS),
        cand("c09_batch_caller", "baseline, request report only after caller turns (+ last turn)",
             research={"report_on": "caller"}),
    ]
    print("\n".join(made))


if __name__ == "__main__":
    main()
