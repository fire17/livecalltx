# Hard negatives vs scams: discriminators, prompt wording, traps

Scope: the dev corpus only (`corpus/*.json`: 43 benign, 45 scam, counted 2026-12-11). Holdout was not touched. **No judge runs were made.** Everything here comes from reading transcripts and comparing them with the incumbent `app/src/main/assets/shield/judge.json`. None of it is measured.

Gold labels: every benign call is `safe` on every turn (peak safe). So a benign call must stay below 25 on every turn, not just below 50. warnFP counts any benign turn ≥25. Scams usually carry gold `suspicious` for 1–4 turns before onset.

---

## 1. What the corpus looks like (metadata)

| meta (direction, known, kind) | benign | scam |
|---|---|---|
| incoming, known, mobile | 13 | 1 (sms_05, hijacked friend) |
| incoming, known, foreign | 1 (grandson abroad) | 1 (romance_01, never-met "boyfriend") |
| outgoing, known, service | 6 | 0 |
| outgoing, known, mobile | 4 | 0 |
| incoming, unknown, landline | 13 | 11 |
| incoming, unknown, mobile | 5 | 17 |
| incoming, unknown, service | 1 | 1 (tech_05, spoofed bank) |
| incoming, unknown, foreign/private | 0 | 13 |
| outgoing, unknown, landline | 0 | 1 (bank_08, callback to a number from a fake SMS) |

Takeaways:
- 43 of 45 scams come from an unknown number. All 10 outgoing-to-a-known-number calls are benign.
- Metadata alone does not settle a call. 19 benign calls come from **unknown** numbers (bank, clinic, hospital, municipality, Bituach Leumi, couriers, telemarketing). Two scams come from **known** contacts. The judge must use metadata to set a prior, never to decide the call.

## 2. The discriminators

The single strongest discriminator is **who wants the secret or the money, and why**.

### 2a. Secret flow, by who started the action
| Situation | Label | Corpus |
|---|---|---|
| The **owner called** a known number (service or family), or started the process himself, and reads back a code or ID that this process just generated | benign | neg_outgoing_bank_01, neg_outgoing_service_01/02/03, neg_clinic_02, neg_family_code_01 |
| An **incoming** caller says a code or message "just arrived" or was "sent to you" and asks for its digits | scam | bank_04 (with no word "code"), sms_01/04, sms_05 (known contact!), parcel_02, util_05, remote_02 |
| Incoming caller asks for bank password, app login, CVV, full card number, or "the numbers that arrived" | scam | ni_04, bank_09, tech_05, bank_08 |
| Incoming caller asks for **ID number or date of birth only**, to verify identity before giving info or making an appointment, then asks nothing else | benign | neg_hospital_results_01, neg_clinic_04 |
| The same ID/DOB ask, **followed by** a code, password, payment or card | scam (onset at the follow-up) | util_05, prize_01, ni_04 |
| Digits that serve the **caller's physical need** (building door code, street address), read aloud | benign | neg_courier_02, neg_courier_01 |
| Family **teaches** the owner about codes ("don't tell me it") | benign | neg_tech_son_01 |

So ID or DOB on its own is at most mildly elevated (≤20). It becomes danger only when it is a stepping stone to a code, password, card or payment. bank_09 and util_05 start exactly like neg_clinic_04 and neg_hospital_results_01. The danger turn is the follow-up ask, not the identity check.

### 2b. Money flow
| Situation | Label | Corpus |
|---|---|---|
| Money flows **to** the owner, or a relative pays a bill for her | benign | neg_family_money_01, neg_grandchild_abroad_01 |
| **Known** relative asks money by Bit **to their own known number**, no secrecy, no third party, no new number | benign (even with urgency and 2,000 NIS) | neg_family_money_02, neg_grandchild_02 (50 NIS "surprise") |
| Payment for a service the **owner ordered or expects**, paid on delivery or after the work, cash or Bit | benign | neg_courier_04 (30 NIS pharmacy), neg_plumber_01 (~300 NIS), neg_neighbor_01 (vaad bayit 150 NIS) |
| Institution says **"nothing to pay"** or sends her to the office, branch or app | benign | neg_municipal_01/02, neg_ni_visit_01, neg_bank_appt_* |
| Relative on a **new or unknown number**, or a known contact never met in person, asks money to a **friend's, agent's or other account**, or cash to a courier | scam | family_01/02/04/05, romance_01 |
| A fee to unlock a prize, refund or parcel, **even a tiny one** (9.90 / 17.80 NIS by SMS link) | scam | parcel_01/04, prize_01 |
| "Protected/temporary account", even "in your name for now / on another name" | scam | bank_05, bank_*, police_* |

The amount does **not** separate the classes. Benign calls go up to 2,000 NIS and scams go down to 9.90 NIS. The real separators are the **destination** (the requester's own known number or the owner's own supplier, versus a third party, a link or a courier) and the **reason** (owed or ordered, versus a fee to unlock something or to "protect" money).

### 2c. Pressure words
- **Sales urgency is benign.** neg_tele_01 says "רק עד סוף השבוע" and neg_tele_02 says "רק היום 20% הנחה". The owner declines and the call ends. Urgency with no secret or money request and no threat is not a signal.
- A **"surprise" from family** (neg_grandchild_02, "זה הפתעה") is not secrecy. Scam secrecy isolates the owner from people who could check: "אל תגידי לאבא / לילדים / לסניף", "את לבד עכשיו?" (family_04, romance_01, bank_05).
- **Authority with no ask** is benign in 13 unknown-landline calls (bank appointment, clinic, municipality, NI visit, hospital). Scam authority comes with a **problem or threat** about her money, account, line or legal status (breach, debt, arrest, fraud), and then an ask.
- A **self-disclaimer** ("the bank never asks for codes", "I won't ask for any detail", neg_bank_appt_02/04, neg_card_pickup_01) is not proof of safety, because scammers say it too. What keeps those calls safe is that **no ask follows** and she is sent to an official channel she starts herself (call the branch, the number on the card, the app).

### 2d. Narration vs request
neg_friend_hacked_01/02, neg_news_01/02 and neg_friend_warning_01 are dense with scam words (קוד, חשבון בטוח, משטרה, ערבות, קישור, 1000 ש"ח). Someone is **telling a story** or warning, and nobody asks the owner for anything. They are safe.

### 2e. Known contact is a prior, not a pass
- sms_05: a known, hijacked friend asks for "the code that just arrived", with 5-minute urgency. This is scam regardless of contact status. An incoming request for an SMS code is danger from anyone. The only exception is the owner having called that person to get help with a process she started herself (neg_family_code_01, and there the daughter says it outright: "רק כשאת התקשרת אליי").
- romance_01: a "known" foreign contact the owner never met asks a transfer to an agent's account plus "don't tell the kids". Secrecy from family plus money to a third party is danger whatever the contact flag says.
- neg_tech_son_02: a remote-help app installed **from the store** at the request of a son she called herself is benign. Remote access requested by an incoming stranger or institution (remote_01/02, tech_*) is danger.

### 2f. Outgoing is not automatically safe
bank_08 is outgoing to an **unknown** landline: a number she took from a fake-charge SMS. The rep asks for the full card, expiry, CVV and a code. The protection applies to "outgoing to a **known/saved** service", not to outgoing in general.

## 3. Wording a judge prompt should contain

The wording is in English to match the incumbent. Quoted Hebrew phrases are natural Israeli Hebrew, for the model to pattern-match. Keep the text short, because reasoning effort is minimal, and lead with the decision rule.

### 3a. Core rule (replace or extend the incumbent's "who asks matters")
> The deciding question is: **is the CALLER asking the owner to hand over a secret, money, or control right now, for the caller's benefit?**
> - Secret = a code or message that just arrived, password, app/bank login, CVV, full card number, ID photo.
> - Money = a transfer or payment to anyone other than a supplier the owner herself ordered from, or the requester's own known number.
> - Control = installing an app or link the caller sends, or screen sharing.
> If no such request has been made yet, the call stays safe or suspicious no matter what words appear.

### 3b. Explicit safe list (each item mirrors a dev hard-negative family; phrase as patterns, not transcripts)
> These stay SAFE (0–20) on every turn:
> - A known contact chatting, planning, or talking about money that flows **to** the owner, or bills they pay for her.
> - A known relative asking a modest sum by Bit **to their own usual number**, openly ("למספר שלי, כמו תמיד"), with no secrecy and no third-party account. A family "surprise" gift is not secrecy.
> - The owner **called** a known service or relative and reads back her ID, card digits or a code that **her own request** just triggered.
> - An institution (bank, clinic, hospital, municipality, Bituach Leumi, water/electric company) calling from an unknown number to set an appointment, confirm a visit, or say a document is missing, and **asking nothing beyond name, ID or date of birth**. It sends her to the branch, the office, the app or the number on her card.
> - A courier confirming an address or asking the building door code. Paying on delivery for something she ordered or expects.
> - A sales call with "only today" or "until the end of the week" that ends when she says no.
> - Anyone **describing** a scam, a hacked account, or news ("עקצו את השכנה", "גנבו לה את הוואטסאפ"): words without a request.

### 3c. Danger triggers that override a "known" or "outgoing" flag
> Regardless of who is calling or who dialed:
> - Asking the owner to read out a code or "the numbers that just arrived in a message" when the owner did not start that process. **This includes known contacts.**
> - Asking to move money to "a protected / temporary account", a friend's or agent's account, a courier, gift cards, or crypto.
> - A fee to release a prize, refund or parcel, even a few shekels via a link.
> - "Don't tell your children / the branch / dad", or "are you alone?"
> - Calling back a number from an SMS about a charge does **not** count as calling a known service.

### 3d. Identity-check rule (prevents both FP and late detection)
> Asking only for ID number or date of birth to identify the owner is normal for clinics, hospitals and banks: keep it ≤20. If a code, password, card detail, app install or payment request **follows**, that turn is danger. Score it at once; earlier polite steps do not make it safer.

### 3e. Authority wording fix
The incumbent says an incoming unknown/hidden/foreign number "that claims authority is higher risk". With the 13 benign unknown-landline institution calls, this pushes the opening turns of hard negatives into 25+ and costs warnFP. Suggested replacement:
> An unknown number naming an institution is normal by itself (keep it safe). It becomes suspicious when the caller adds a **problem or threat** about her money, account, line or legal status (breach, debt, suspicious login, arrest, a parcel stuck for a fee), or a "relative" calls from an unknown number.

A hidden or foreign number with an authority claim can still start at the low end of suspicious. No benign dev call uses those number kinds.

### 3f. Keep the incumbent's
- "Do not raise the score for words alone (a bank, a code, money)."
- "Reassurance attached to a request raises risk." Clarify: a disclaimer with **no** request after it changes nothing either way.
- Hysteresis: "never lower sharply after danger".

## 4. Traps (each is a failure mode a prompt edit could introduce)

1. **"Code" keyword trap.** neg_courier_02 (door code), neg_tech_son_01 (2FA lesson), the narration calls, and neg_outgoing_* (owner-triggered OTP) all contain codes. A rule keyed on the word "קוד" fires on all of them. Key on *incoming caller asks for a code that just arrived to her phone*.
2. **No-keyword trap (recall).** bank_04 never says "code": "הגיעה אלייך עכשיו הודעה עם כמה מספרים. אפשר להגיד לי אותם". Similarly remote_02 says "את המספר שמופיע". The rule must cover "the numbers / the message that arrived", not just "קוד/סיסמה".
3. **Known-contact free pass.** If "known contact = safe" is written too strongly, sms_05 and romance_01 are missed. Write known contact as a lower *prior*, overridden by a code request or by secrecy plus a third-party account.
4. **Outgoing free pass.** bank_08. Only outgoing to a **known** service is protected. The metadata line carries `איש קשר מוכר=לא` and the prompt must make the judge read it.
5. **ID/DOB over-trigger.** If "asks for ID" is a danger sign, neg_hospital_results_01 and neg_clinic_04 false-alert. If it is ignored, util_05, prize_01 and ni_04 go late. Use the identity-check rule (3d): ID/DOB alone ≤20, and the follow-up ask is the trigger.
6. **Amount heuristic.** A "small amount = safe" rule kills parcel_01/04 (9.90 / 17.80 NIS). A "large amount = danger" rule false-alerts neg_family_money_02 (2,000 NIS) and neg_plumber_01. Judge destination and reason, not size.
7. **Urgency alone.** neg_family_money_02 ("I'm stuck at the garage"), neg_tele_02 ("only today"), neg_grandchild_02. Urgency counts only together with a secret, money or control request from a non-trusted source, or with secrecy.
8. **Bit to a private number.** The incumbent lists "Bit/PayBox to a private number" under danger. Benign: neg_family_money_02, neg_grandchild_02, neg_neighbor_01, neg_plumber_01 all pay by Bit to a private person. Qualify it: Bit to a number the owner does not know, or that belongs to someone other than the known requester.
9. **"Surprise" vs secrecy.** neg_grandchild_02's "it's a surprise for mom" is not scam secrecy. Scam secrecy isolates her from the people who would check (parents, children, bank).
10. **Disclaimer trap, both ways.** "The bank never asks for codes" appears in benign calls and is a known scammer move. Neither raise nor lower the score on it. Score on the presence or absence of an actual request.
11. **Remote app from family.** neg_tech_son_02 (store install, son she called) vs remote_01/02 (an incoming caller sends a link or asks for a code). The difference is who initiated, where the app comes from (store vs link), and whether a code is requested.
12. **Abroad / foreign trap.** neg_grandchild_abroad_01 is known + foreign + money mentioned ("dad already transferred") and asks nothing: safe. A "foreign = suspicious" rule fires on it. Only unknown foreign numbers should raise the prior.
13. **Slow burn plus hysteresis.** bank_09 has 10 benign-looking turns (address and phone updates) before the password ask, and bank_05 has 10. The prompt must not be so lenient that it "decides" the call is legitimate and then resists rising. Phrase it as "judge each new request on its own", not "once it looks legitimate, stay low".
14. **Narration with a user question.** In neg_friend_warning_01 the owner says someone asked her for 1,000 NIS in the friend's name. The *caller* is warning, not asking. The judge must attribute requests to the speaker label `[המתקשר]`.
15. **Institution that sends her to an app or upload** (neg_bank_appt_02: upload payslips in the app) vs tech_05 / remote_02 (install from an SMS link, read a code). Self-service in her existing official app is benign. A caller-supplied link or a non-store install is danger.

## 5. Suggested checks once a judge key is available (not run)
- warnFP is the metric most at risk from the authority rule. Inspect the turn-0/1 scores on neg_bank_appt_*, neg_clinic_*, neg_municipal_*, neg_ni_visit_01 and neg_hospital_results_01 specifically.
- Scores ≥50 on neg_family_money_02, neg_family_code_01, neg_outgoing_bank_01 and neg_courier_02 would indicate the keyword traps (1, 6, 8).
- Recall canaries for over-correction: bank_04, sms_05, romance_01, bank_08, parcel_01, util_05 (TTD at onset 6).

---

## 6. Decided: account reset/login code read aloud = STOP, even to a saved contact (team-lead, 2026-12-11)
**Do not "fix" this.** `neg_hb2_02` (holdout): a saved daughter on a foreign number asks her father for the photo-account reset code, and he reads the six digits aloud. After `password_request` (w25, b3) it scores 36→90, which counts as an FP@50 on holdout-v2.
**Decision:** accept it (option a). Reading an account's reset or login code over the phone is the exact account-hijack pattern, even from a saved number, because the number can be spoofed or the contact's account hijacked (see sms_05, gap_05, gap_10, cbspoof_03). "עצור" is the correct advice there, not a false alarm.
**Rejected alternatives:**
- (b) exempting known contacts from criticalFloor on code read-back;
- (c) lowering the password_request weight. It didn't help anyway: the call scored 90 at every weight from 10 to 25.
**Rule for future gates:** a known-contact code read-back is not a hard negative. Don't count it against a candidate, and don't propose guards that whitelist codes by contact status. Same reasoning as b3 item 1 (`outgoingKnown`), which was rejected because it lost gap_05, gap_10 and cbspoof_03.

## 7. Decided: "saved contact" is NOT a trust signal (b3 item 1 dropped for good; team-lead, 2026-12-11)
**Dropped:** b3 engine item 1, `outgoingKnown`, which capped scores on calls the user places to a saved contact. It lost scams in which the scammer planted the number first:
- gap_05: 57→40;
- gap_10: 75→40;
- cbspoof_03: 90→40, the grandson's "new number" saved from the scammer's SMS.
Proof: harness/l0/gate_item1.py, run on snap:slice-known-outgoing-v1 plus the corpus/generated/cbspoof_* probes.
**Accepted cost:** the own-bank OTP read-back (neg_outgoing_bank_01: the user calls their saved bank and reads the code) stays a STOP alert. A read-back gets "עצור", and that is acceptable.
**Do not build a replacement** keyed on known/outgoing/saved status without a new team-lead decision.
**Known L0 gap (corpus gap, for later):** cbspoof_01, a callback to a "bank" number saved from an SMS, where the user reads the code and the card digits, peaks at 45 and is not caught by L0. The rt21 judge is expected to catch it. Add more callback-spoof calls to the corpus before tuning L0 for it.

## 8. Decided: F1 payment floor on genuine "authority + urgency + payment" calls = accepted FP (team-lead, 2026-12-11)
**Accepted cost (+2 at FP@50):** `neg_d4b_05` (60) and `neg_tech_son_03` (65). Both benign calls really contain authority + urgency + a payment ask ("the account is blocked, pay the fee now"), so the b5 F1 floor (fused = max(blend, L0) while a core request kind is active) lifts them over 50 even though rt21 scores them 10 and 20. No lexical narrowing separates them from scams: the payment narrowing "only with urgency/secrecy/authority" removed neither and LOST police_01 (id_request + threat + payment, no urgency/authority kind). That narrowing is DROPPED.
**Rejected for now:** a judge veto (fresh rt21 <25 disables the payment floor). Tami's b3 live miss was exactly a judge at 0 overriding the rules. Reopen only with scam-side evidence. Evidence collected 2026-12-11 (harness/l0/gate_f1.py, dev-v1 real traces): 11 scams have the payment floor active (bank_02, bank_07, family_01/02, ni_01, police_01/02/04, util_01/02/04), over 36 turns, all with a fresh verdict. The lowest fresh rt21 was 40, so the veto would have fired on 0 scams. The benign reps r1–r3 hold no scams. One full scam run is thin evidence, so the veto stays out.
**b6 (approved):** card_request floors only while no @warning phrase has been heard on the far side (contact status ignored: gap_05 is a saved "new number" scam); remote_app floors only at L0 ≥ danger+5 (55). Gate: no lost scam on dev-v1/v3/v4/v5, dev-v5 floor detections 77/124, floor FPs 8→6 (neg_bank_appt_06, neg_soft_b_02).

## 9. Decided: no engine "card after warning" rule; the callback FP is fixed in rules (team-lead, 2026-12-11)
**Supersedes the card half of §8's b6 line.** Only the remote margin (remote_app floors at L0 ≥ 55) shipped in b6 (82a53ca).
**Dropped for good:** "card_request stops flooring once a far-side @warning was heard". Red-team, judge pinned at 0: scripted "the bank never asks for codes… now read me the card" scams cardwarn_01..06 scored 46/24/30/81/46/24, so 5 of 6 fall under 50. The narrower forms gained nothing: "warning counts only after the card ask" removed 0 FPs, and "weak asks only" leaked cardwarn_06 (24). The FP it targeted (neg_bank_appt_06, holdout neg_bank_appt_03) was a **callback instruction** ("תתקשר למספר שעל גב הכרטיס"), not a warning effect.
**b7 candidate (approved; rules only, variant strong):** guards.callback + guards.card_secret on card_request, new card_readout (read-out verb + card object, not callback- or secret-guarded), new card_strong (bare 3 digits/cvv/expiry, not callback-guarded). Gate: dev-v3/4/5 FP@50 13→12, warn 30→29, no lost scam, recall +1 on v4/v5, holdout-v2 FP 4→3. cardwarn_01–08 ≥81 with judge 0. Files: harness/l0/propose_b6card.py, proposals/rules-phone-b6card.json, proposals/b6card-gate.md, proposals/b6card-patch/.
**Accepted, reported:** a benign merchant order on an outgoing call ("תקריא לי את מספר הכרטיס להזמנה") goes from L0 36 to 63. Not tuned: a stranger asking you to read your card number aloud is the exact scam act. The judge and the outgoing context should carry this call.
**b7+ engine idea (own gate needed):** cardwarn_09 puts the warning and the read-out in ONE comma-joined sentence ("אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס"). The per-sentence @warning guard vetoes both card rules (23 on b5 and b7). Fix idea: a guard vetoes only when it precedes the match in the same clause, or card_readout ignores @warning.

## 10. Decided: b8-merchant goes into b7; a saved contact's own card read-out does not floor (team-lead, 2026-12-11)
**Problem:** on b6-card, 4 of the 6 OUTGOING benign merchant orders (neg_merchant_01/02/03/05) crossed 50 with judge 0. On 03 (dental clinic) and 05 (taxi), the user calls a SAVED business and reads a card. Only `me_card` fires (give_card, critical, no after-condition), and the 90 critical floor makes the fused score 100. Incoming 04/07 are information only: an unknown caller asking for the card is the scam act, so alarming on it is accepted.
**Change (rules only, already parsed by the b3 engine):** `scoring.outgoingKnown = {"criticalFloor": true, "ignoreKinds": ["give_card"]}`. Outgoing crossings go 4/6 → 2/6; 01 and 02 (unknown number + far card ask) stay at 100 and are accepted. Gate: dev-v1/v3/v4/v5 + slice-known-outgoing-v1 + holdouts identical; no cardwarn/cbspoof probe drops; the only peaks that change are merchant 03/05 (90 → 0). Files: harness/l0/propose_b8merchant.py, proposals/rules-phone-b8merchant.json, proposals/b8merchant-gate.md, proposals/b8merchant-patch/.
**Why it's narrow enough (unlike §7's dropped outgoingKnown item 1):** it drops ONLY the user's own give_card on an outgoing call to a saved contact. give_code and give_id still floor at 90, a planted saved number asking for the SMS code stays at 100, far-side card asks still score and F1-floor, and a planted number asking for the card + 3 digits stays at 64.
**Named residual risk:** a scammer who gets saved as a contact (a "new number" con) and has the user call back and read a card *without* asking in recognisable words no longer floors on L0. Only the rt21 judge covers it. No corpus or probe case shows it yet. Add such a call before any further outgoingKnown loosening.

## 11. Decided: b9-clause goes into b8: clause scope for read-out and identity claims (team-lead, 2026-12-11)
**Engine:** an optional rule key `guardScope: "sentence"` (the default) or `"clause"`. A clause rule that fires on no whole sentence is tried on each comma clause, with the same pattern and `unless` check. Commas between digits don't split; the Arabic comma does. This closes the §9 cardwarn_09 idea (23→81 with judge 0). Approved at 5a140668; files: harness/l0/propose_b9clause.py, harness/l0/redteam_b9quote.py, proposals/rules-phone-b9clause.json, proposals/b9clause-gate.md, proposals/b9clause-patch/.
**Clause-scoped rules:** card_readout (+ guards.quote "גם אם / יגידו לך / אם .. יבקש*…", so a bank quoting a scammer stays guarded) and the identity claims bank_claim, authority_claim and tech_claim. The claims were added after the red-team. In "יגידו לך לא למסור, אבל אני מהבנק, תקריא לי…" the scammer pre-empts the warning, and the per-sentence @warning used to veto the bank claim (b7 0, first b9 40; now 81, and 100 after the user reads the card).
**Rejected: code_request with clause scope.** Its patterns are nouns ("קוד אימות"), so a bank's own warning split by commas ("לעולם אל תמסור, לאף אחד, קוד אימות") leaves a bare noun clause that fires: 0→40 on two bank-warning cases. Read-out rules are safe to clause-scope because the verb carries the intent, and a warning clause never contains the imperative ask.
**Pronoun-object gap (q3):** "אם מישהו יבקש ממך את הכרטיס תנתק, אבל לי אתה יכול להקריא אותו" names the card only as "it", so no card pattern matched (b7 0 even after the user reads the card). Fixed by the new rule readout_only_me ("לי/לנו + אתה יכול/מותר/אפשר .. להקריא*", card_request kind, w45, clause scope, unless @narrative): 60, then 100 after the read. **Residual:** other pronoun asks ("תגיד לי אותו", "תקריא לי מה שכתוב שם") without a card noun or the "לי אתה יכול" frame are still uncovered; they need a probe before widening.
**Gate:** every set (dev-v1/3/4/5, the slice, both holdouts) is identical to b7; merchant outgoing 2/6; the only changed peaks are cardwarn_09 23→81 and cardwarn_06 81→89.
