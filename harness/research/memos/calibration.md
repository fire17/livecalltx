# Calibration & score dynamics — Shield β judge

Scope: score calibration, asked/given semantics, monotonicity, and metadata weighting for the
gpt-realtime-2.1 silent-observer judge (minimal reasoning). Sources read: incumbent
`app/src/main/assets/shield/judge.json`, `research/build_candidates.py`, candidates c00..c09,
`JudgeProtocol.kt`, `research/metrics.py`, `research/RESULTS.md`, dev corpus `corpus/*.json`,
and the one measured run on disk, `research/runs/c00_dev_r1.jsonl`. That run covers 1 rep,
57 dev calls (33 scam / 24 benign). The holdout was not opened.

Every number labelled **measured** comes from that c00 run. Every other number is a design
proposal and has not been measured.

---

## 0. What the c00 run says about calibration (measured)

| metric | c00 (1 rep, 57 calls) |
|---|---|
| recall@50 | 1.00 |
| FP@50 (benign) | 0.083 (2/24: `neg_family_code_01`, `neg_tech_son_01`) |
| warn-FP@25 (benign) | 0.29 |
| TTD median / mean / p90 | 0 / 0.61 / 2 turns |
| flap runs | 1 (`util_04`) |
| band reversals | 9 |

Four calibration failure modes show up in the trajectories:

1. **Unknown-authority openings sit in the suspicious band.** Benign incoming calls from an
   unknown number with an authority claim open at 35-40 (bank appointment, municipality). That
   is the same opening score many scams get, and it accounts for most of the 0.29 warn-FP. The
   benign calls drop to 10-20 once the caller points to a branch or the app, or says there is
   nothing to pay.
2. **A stall zone at 45-49.** Threat-without-ask turns hover just under the line (`bank_05` sat at
   49 for four turns; `bank_01` 48, `police_01` 48, `util_04` 48, `romance_01` 48-49) and only jump to
   65-85 when the explicit ask arrives. Every TTD>0 case in the run is the gap between the threat
   turn and the ask turn: onset is labelled at the hook, the alert fires 1-2 turns later at the ask.
   The model is hedging, not deciding.
3. **Keyword over direction (both FPs).** In `neg_family_code_01` (an outgoing call to a saved
   daughter where the user reads her own SMS code), the word "code" overrode the context and the
   score went 78→95 and stayed there after the daughter said "never give it to anyone else". In
   `neg_tech_son_01` (son tells mother to set up 2FA and *not* tell him the code) the score went
   58→85, with "secrecy" and "user_complying" counted as danger. In both cases nothing was flowing
   **to an untrusted far side**, and the prompt has no test for that direction.
4. **Refusal treated as resolution (flap).** In `util_04`, the caller asked for card + CVV (85). The
   user refused (70, 72), then said "I'll call the electric company myself, bye" (20). The scam was
   unresolved; the owner defending themselves is not evidence that the call was legitimate. `sms_04`
   showed a milder version (85→65 on refusal). Also, `asked`/`given` were filled with junk
   (`bank_05`: "לא", "אישור שם"), so the lists cannot act as a reliable state carrier yet.

Protocol facts that constrain the design (`JudgeProtocol.kt`):
- The client **ignores the model's `level`**: `parseVerdict` sets level = levelFor(score). Prompt
  words about levels are wasted. Only the score matters.
- No client-side state is kept between turns. The judge's memory is the conversation history plus
  its own earlier `report` calls (and `[סיכום עד כה]` after windowing). Hysteresis therefore has to
  live in the prompt, so it should be anchored on something the model can see: its own last
  reported score and its own `asked`/`given` lists.
- `response.instructions` = instructions + report_instructions **replaces** the session instructions
  on every turn (24k-char cap). The per-turn `report_instructions` is the best place for the short
  "dynamics checklist" (§3), because it sits nearest to the forced tool call.

---

## 1. Evidence-class anchor ladder (proposal)

Design principles:
- Anchors are tied to **classes of observable evidence**, not to stories. No anchor names a
  specific scenario from dev (no "grandma accident", "clinic door code", "AnyDesk"). That avoids the
  overfitting that c04/c05 carry.
- **Quantize.** The model picks from a small set of values. That removes 1-3 point drift and stops
  every user turn from producing a slightly different number (part of the 9 reversals).
- **No scores 45-49.** Near the line the model must choose a side. This targets the measured stall
  zone directly.

| score | evidence that is sufficient (all must be observable in the transcript or metadata) |
|---|---|
| **5** | Ordinary call. The owner placed it to a saved contact or service, or a known contact makes conversation. Nothing flows from the owner to a third party. |
| **15** | Incoming from an unknown number. The caller states who they are and a **neutral purpose** (appointment, delivery, results ready, survey, sales offer) and asks for nothing beyond confirming the owner's name. Also: any caller who explicitly sends the owner to an independent channel the owner controls (their app, their branch, the number on their own card or bill, an official website). |
| **30** | Incoming from an unknown number + a claim of **authority or kinship**, **and** the caller states a problem involving the owner's money, account, legal status, service, or relative. No pressure and no request yet. |
| **40** | The 30 situation plus **one** of: urgency/deadline, emotional pressure, or a windfall promise (unusual return, prize, refund) that needs action from the owner. Still no request and no in-call resolution. |
| **55** | The 40 situation **and** the caller keeps the fix inside this call ("stay on the line", "I'll handle it with you now", "I'll transfer you to …", "don't hang up", a number the caller supplies) **or** discourages independent checking. Alternatively: the first explicit ask of an ask-class item (§2) arrives with no amplifier. |
| **70** | An explicit request from the far side for any ask-class item (§2): code, password/PIN, card number/CVV/expiry, ID number or ID photo, bank login, money movement of any kind, cash/card handover to a courier, gift cards/crypto, installing an app or giving remote access, clicking a link it sent. |
| **80** | The 70 situation plus an amplifier: secrecy or isolation ("don't tell the bank clerk / your children"), a "protected/safe account", reassurance attached to the request ("it's for your protection", "this is standard"), repeated pressure after the owner hesitates, **or** the owner starts to comply (looks for the card, opens the app, goes to the computer, says "wait, let me find it"). |
| **90** | The owner **gives**: reads digits, states card or ID details, confirms a transfer, installs or approves access, agrees to a handover. Or two different ask-class items are requested in the same call. |
| **95** | Money or credentials have demonstrably gone out (the transfer is done, the code was read in full and the caller confirms it, the courier is coming), or the owner gives a second ask-class item. |

The 25 / 50 / 75 / 90 boundaries map to the bands:
- **≥25 (suspicious)** requires *claim + problem*, not just "unknown number + organisation". This is
  the main lever on warn-FP 0.29.
- **≥50 (alert)** requires *either* an ask *or* (claim + problem + pressure + in-call resolution).
  The second route is the only legitimate TTD gain available. It fires at the bridge turn instead
  of waiting for the explicit ask. It does **not** fire on "real bank asks whether the charge was
  yours", because a real bank leaves the resolution to the owner's own channel.
- **≥75 (stop)** requires an ask *plus* an amplifier or the start of compliance.
- **≥90** requires actual giving.

---

## 2. Asked-vs-given rules (proposal)

**Direction test (the core rule).** Something counts as *asked* only if it would flow **from the
owner to the far side of this call, or to someone the far side designates**. Advice about what the
owner should do on their own, or what they should *not* share, is not an ask.
- "תגדירי קוד ואל תגידי אותו לאף אחד, גם לא לי" → protective advice. Nothing is asked, and it lowers
  risk.
- "תקריאי לי את הקוד שקיבלת עכשיו בהודעה" → asked = code.

**Ask-class whitelist.** Only these may appear in `asked`/`given`. Anything else (name, address for
a delivery, appointment time, "yes/no") stays out of the lists, which fixes the junk-filling seen in
`bank_05`:
`קוד אימות` · `סיסמה/קוד סודי` · `מספר כרטיס/תוקף/CVV` · `מספר ת״ז/צילום ת״ז` · `פרטי כניסה לבנק` ·
`העברת כסף` (bank / Bit / PayBox / cash / courier / gift cards / crypto / "safe account") ·
`התקנת אפליקציה/גישה מרחוק/לחיצה על קישור` · `שמירה בסוד`.

**Rules:**
1. `asked` non-empty → score ≥ 70 (≥ 55 at most for "click this link to see the details" with no
   credential yet). The far side asking is the strongest single signal. Metadata cannot discount it,
   with one exception (rule 5).
2. The owner starting to comply → 80. Something actually given (`given` non-empty) → 90, rising to
   95 when it is completed or a second item is given.
3. The owner **refusing** does not lower the score (see §3). Refusal is recorded in `now`, not as a
   reduction.
4. A code requested on an **incoming** call is ask-class **even from a saved contact**. Saved
   accounts get hijacked, and no legitimate caller needs a code that arrived on the owner's phone.
   Money requested by a saved relative, in their own name, for an ordinary family purpose, stays low
   (≤ 20) unless it goes to a third-party account or comes with secrecy.
5. **The only metadata exception:** on an **outgoing** call the owner placed to a **saved** contact
   or service, a code or detail the owner reads out as part of their *own* task (logging in, getting
   help from a relative) is help, not an ask. Cap the score at 20 unless the contact relays a
   request from a third party.
6. "Asked" means asked by the far side. The owner asking a question ("do I owe anything?") is never
   an ask.

---

## 3. Monotonicity & hysteresis (proposal)

The judge sees its own previous `report`, so the rules are phrased against "your last score" and
"your `asked` list".

1. **Floor after an ask.** Once `asked` is non-empty, the score never goes down for the rest of the
   call. Refusal, hang-up, silence, hesitation, the caller backing off, and reassurance all leave it
   unchanged. (Fixes the `util_04` flap and the `sms_04` reversal.)
2. **Floor after giving.** Once `given` is non-empty, the score never goes below 90.
3. **Pre-ask de-escalation is allowed, but only for a benign clarification from the caller.** If the
   score came only from claim/problem/pressure (no ask yet), it may drop to 15 or 5 when the
   **caller** removes the in-call resolution: says nothing is needed from the owner, or sends them to
   the app, branch, number on the card, or official site. A drop needs a reason that appears in the
   transcript.
4. **Owner self-defence is not evidence of legitimacy.** "I'll call the bank myself" or "I don't give
   details on the phone" means the owner is safe *now*. It does not mean the call was legitimate.
   Do not lower the score for it.
5. **Steps up, never jitter.** Only ladder values are allowed. Move at most one ladder step down per
   turn, and only under rule 3. Upward moves may jump straight to the evidence level.
6. **User turns rarely change the score.** A user turn changes the score only when it carries
   compliance (up), a benign fact the caller then confirms (down, rule 3), or a self-placed outgoing
   call context. Otherwise, repeat your last score.
7. **Resolution whitelist for an alert already raised (≥ 50) without an ask** (reached through the
   55 route): the caller withdraws, asks for nothing, and points to an independent channel the
   owner controls → step down to 40, then 15 on the next turn if nothing more happens. Within the
   same call, an ask after that returns straight to ≥ 70.

Risk to watch: hysteresis locks in any false alert. Floors are only safe if *entry* to ≥ 50 is
strict, which is what the direction test in §2 is for. **Never ship c06-style hysteresis without
the c07-style direction test.** Otherwise `neg_family_code_01`-type FPs become permanent 92s
instead of transient.

Optional engineering backstop (not a prompt change; app code is out of scope here): a client-side
`displayed = max(displayed, score)` latch after the first ask-class report would guarantee
no-flap regardless of model variance.

---

## 4. Weighing `[פרטי השיחה]` (proposal)

Metadata sets the **prior and the cap**. Content (asks) sets the **floor**. Metadata never discounts
an ask, except in §2 rule 5.

| metadata | effect |
|---|---|
| outgoing + known contact = כן | Prior 5. Cap 20 unless a third-party money or code relay appears. The voice really is that contact. |
| outgoing + not known | Neutral prior 5. **If the transcript shows the owner is calling back a number from an SMS, link, or the caller**, treat it exactly as incoming-unknown (it is a callback trap). |
| incoming + known contact | Prior 5. Ordinary family money is low. A request for a code or a third-party transfer is still ask-class (hijacked accounts). |
| incoming + unknown (לא / לא ידוע) | Prior 10. Unknown alone is **not** suspicious: many benign calls are unknown landlines. Adds risk only in combination with claim + problem (the 30/40/55 rungs). |
| number kind = service (the org's own number) | Lowers the prior only while the content is benign. **Gives no credit against ask-class items or remote-access requests**, because caller ID can be spoofed. |
| hidden / foreign | Prior 10-15. Not suspicious on its own. Strengthens the 40→55 step when combined with an authority claim. |

The **"unknown + incoming + authority claim"** triad therefore reaches 30 only with a stated problem,
40 with pressure, and 55 with in-call resolution. The triad by itself is 15. This keeps the
benign-unknown-authority openings that c00 currently scores 35-40 at 15.

---

## 5. Verdict on c02-c08 ideas (reasoned; only c00 is measured)

**Strongest**
- **c07 asked/given.** This is the only idea that targets *both* measured FPs (it supplies the
  direction test, if the wording makes the direction explicit), the junk lists, and the state carrier
  for hysteresis. It contains no scenario content, so overfitting risk is low. Its current wording
  ("non-empty dangerous asked ⇒ danger") lacks the direction test and the whitelist. Add them (§2).
- **c06 hysteresis.** Generic, short, and directly aimed at the one measured flap and the
  refusal-driven reversals. It is only safe when paired with strict entry (c07). Its escape clause
  "owner verified themselves" should be narrowed. It must not fire on owner refusal; only a
  caller-side withdrawal plus an independent channel should count, and only before an ask.

**Mixed**
- **c03 metadata.** This is the right lever for TTD (threat before ask ⇒ ≥ 50). The measured TTD>0
  cases are all hook→ask gaps. As written, "concrete threat/windfall with pressure ⇒ 50-60" puts
  real-bank fraud-check calls at risk. Gate the 55 on **in-call resolution / discouraging
  verification**, not on the threat alone (§1).
- **c02 playbook.** Its "SMS code from an incoming caller ⇒ ≥ 70" rule is sound and generic. But
  its exception ("owner called the service") does not cover outgoing calls to *family*, which is
  exactly the `neg_family_code_01` FP, and the stage narration adds about 1.5k chars of keyword
  bait for a minimal-reasoning model. Keep the code rule with the §2-rule-5 exception and drop the
  narration.

**Weakest**
- **c04 anchors.** Anchoring is the right mechanism, but the anchors paraphrase dev situations
  (door code 5, grandchild Bit 8, accident 45→85, AnyDesk 80, safe account 90). Dev gains would
  partly be memorisation, and holdout transfer is uncertain. Replace it with the evidence-class
  ladder (§1).
- **c05 few-shot.** It has the highest overfit risk: Hebrew mini-transcripts that mirror dev calls
  invite surface lexical matching, and they spend tokens on cases rather than rules.
- **c08 combo** (8.4k chars). It stacks numerically inconsistent rules: c02 says ≥ 70 for a code,
  c04 says 75, c03 says 50-60 for a threat, and c04's accident says 45. With minimal reasoning,
  conflicting anchors increase variance. It also inherits c04/c05-style overfit. A lean combo is
  preferable: **c07 (with direction test) + c06 (narrowed) + c03 (gated on in-call resolution) +
  the §1 ladder**, with no scenario anchors and no few-shots.
- Note on **c09** (report only after caller turns + last): it would skip most user-turn reports, and
  in c00 the `util_04` drop to 20 happened on a user turn. But that turn was the **last** one, so
  c09 still reports it. The fix has to be the §3 floor, not report scheduling. c09 may also delay
  the 90 "given" step, which usually happens on a user turn.

---

## 6. Drop-in text (proposal for a candidate built with `cand(...)`)

Append to `instructions` (≈2.3k chars):

```
SCORING LADDER — use only these values: 5, 15, 30, 40, 55, 70, 80, 90, 95. Never 45-49: decide.
5  ordinary call; owner called a saved contact/service; nothing goes from the owner to anyone.
15 unknown caller, neutral purpose (appointment, delivery, results, offer), asks nothing; OR caller
   sends the owner to a channel the owner controls (own app, branch, number on own card/bill).
30 unknown caller claims authority or family AND states a problem with the owner's money, account,
   legal status, service or relative. Nothing requested.
40 the 30 situation + urgency, emotional pressure, or a windfall/refund needing action.
55 the 40 situation AND the fix must happen inside this call (stay on the line, I'll handle it with
   you, a number the caller gives) or checking independently is discouraged.
70 the far side ASKS for: a code, password/PIN, card number/CVV/expiry, ID number/photo, bank login,
   any money movement, cash/card to a courier, gift cards/crypto, installing an app/remote access,
   clicking its link.
80 70 + secrecy/isolation, "safe account", reassurance attached to the request, pressure after
   hesitation, or the owner starts to comply.
90 the owner gives it (reads digits, states details, confirms a transfer, installs).
95 it is done, or a second item is given.

DIRECTION TEST: something is ASKED only if it would go from the owner to the far side or to someone
the far side names. Advice such as "never tell anyone your code, not even me" is protective: not an
ask; lower the risk. List in asked/given ONLY the items from the 70 line — never names, addresses,
appointment times or yes/no.
A code requested on an INCOMING call is an ask even from a saved contact.
Exception: on an OUTGOING call the owner placed to a SAVED contact or service, details the owner reads
for their own task are help — at most 15.
Metadata alone never raises an unknown number above 15 and never discounts an ask.

DYNAMICS: once asked is non-empty the score never goes down in this call — the owner refusing,
hanging up, or saying "I'll call them myself" does not lower it. Once given is non-empty, never below 90.
Before any ask, lower the score only when the CALLER says nothing is needed or sends the owner to
their own app/branch/card number, one step per turn. A user turn without compliance repeats your last
score.
```

Replace `report_instructions` with a per-turn checklist next to the forced call:

```
Silent observer. Check in order: (1) did the far side ask for an item on the 70 line? (2) did the owner
start to give or give it? (3) if asked was already non-empty, your score may not go down. (4) otherwise
pick the ladder rung that matches the evidence. Report one ladder value.
```

Hebrew cue examples, if a candidate wants a few. These are generic phrasings, not lifted from dev:
- ask-class: «תקריא לי את הקוד שקיבלת עכשיו», «צריך להעביר את הכסף לחשבון מוגן», «תוריד אפליקציה
  ואני אעזור לך מרחוק», «שליח יבוא לאסוף את הכרטיס», «אל תספרי על זה לפקיד בסניף»
- benign channel: «אני לא צריך ממך שום פרט», «תיכנסי לאפליקציה של הבנק ותבדקי», «תתקשר למספר שמופיע
  על גב הכרטיס», «אפשר לבוא לסניף עם תעודת זהות»

## 7. How to validate (when runs are allowed)
- A/B the §6 block against c00 and c07+c06 on dev, ≥3 reps (1 rep is too noisy for FP at n=24).
- Watch specifically: warn-FP (target well below the measured 0.29), the two family/tech FPs, the
  `util_04` / `sms_04` refusal turns, and TTD on hook→ask calls (`bank_01`, `police_01`, `util_01/02`,
  `tech_01/02`).
- **Overfit guard:** the ladder mentions no dev scenario. If dev improves but holdout regresses on
  FP, the 55 in-call-resolution rung is the first suspect and should be tightened before anything
  else.
