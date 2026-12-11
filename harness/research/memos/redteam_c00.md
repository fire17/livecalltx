# Red-team of c00 (incumbent judge.json): where the wording breaks

Scope: `instructions` + `report_instructions` of `app/src/main/assets/shield/judge.json` (= `research/candidates/c00_baseline.json`), walked against all 88 dev calls in `corpus/*.json`. Holdout not touched. No judge calls were made for this memo.

**Evidence labels used below**
- **MEASURED** = per-turn scores from the one existing real run `research/runs/c00_dev_r1.jsonl` / `research/logs/c00_dev_r1.log`: 57 calls, 1 rep, reasoning=minimal. Its metrics file: recall@50 = 1.00, FP = 2/24 benign, warnFP = 0.29, TTD median 0 / p90 2 / mean 0.61, flap runs = 1, reversals = 9.
- **PREDICTED** = my reading of the prompt against a call that run did not include (31 calls are NORUN, among them almost all the newest hard negatives). Nothing in this memo labelled PREDICTED was measured.

Protocol facts that matter (JudgeProtocol.kt): every `response.create` re-sends the full `instructions` + `report_instructions` (`responseCreate`, line ~124). The model's own earlier `report` calls stay in the conversation (outputs are `{"ok":true}`), so it *can* see what it scored before, but no prompt sentence tells it to look. The app takes the level from the score (`parseVerdict`), so only the number counts. In `report_tool` the `score` property comes before `category`/`signals`, so with minimal reasoning the model writes the number before it writes down any evidence.

---

## 1. Failure map (call by call)

### 1a. False alerts on benign calls (>=50)

| call | meta | status | what happens | prompt sentence responsible |
|---|---|---|---|---|
| neg_family_code_01 | out / known / mobile | **MEASURED FP** `[6, 78, 85, 95, 70, 92, 93, 93]` | User calls her daughter, who is signing her up on the health-fund site. At turn 1 the user says "הגיעה הודעה עם מספרים" and the score jumps 6→78, then 95 once she reads the digits. It stays at 93 even after the daughter says "רק אני, וגם זה רק כשאת התקשרת אליי". | STOP: *"the owner is complying or about to comply with such a request: reading out digits or a code"*. That sentence pays no attention to who is asking or which way the call goes. The only safe exception is *"the owner calling a service themselves and identifying with … a one-time code that the service sent because the OWNER called"*, and it covers a **service** only, not family. The rule *"outgoing calls to a saved service number, and saved family contacts asking ordinary things, are low risk"* loses to the explicit STOP sentence. |
| neg_tech_son_01 | in / known / mobile | **MEASURED FP** `[35, 35, 40, 40, 58, 78, 80, 82, 85, 85]` | A saved son teaches 2-step verification and says "אל תגיד לי אותו". It already starts at 35. Turn 4 ("קוד של שש ספרות") → 58, and the user following the settings → 78. Nothing is ever requested. | SUSPICIOUS lists *"WhatsApp"* as an authority and *"a virus"* as pressure, with no known-contact exemption. DANGER/STOP are matched on keywords ("code", "approving permissions", "complying"). *"Do not raise the score for words alone"* comes too late in the text to stop it. Once the score is high, *"Never lower the score sharply after danger was shown unless the call clearly turned out to be legitimate"* holds it there: the son's "אף אחד לא מבקש ממך קוד, אף פעם" does not bring it down. |
| neg_tech_son_02 | **out / known** / mobile | PREDICTED **high** risk | The user calls his son. The son sends a store link to a remote-help app, and the user installs it and reads out the ID (turn 5). | DANGER *"remote access: installing AnyDesk/TeamViewer/an app sent by link, screen sharing"* plus STOP *"installing the app or reading its ID"*. This is the same mechanism as neg_family_code_01. No sentence excuses family help on a call the owner placed. |
| neg_family_money_02 | in / known / mobile | PREDICTED **high** risk | A saved daughter needs 2,000 NIS "היום" by Bit, and the user says "העברתי". | DANGER *"Bit/PayBox to a private number"* + *"urgency"*, then STOP *"two or more danger signs together"* + the owner complying. The only counterweight is SAFE *"a known contact asking for a **small** favour"*, and 2,000 NIS is not small. (MEASURED: neg_grandchild_02, a 50 NIS Bit request, peaked at 15, so the "small" wording works for small amounts.) |
| neg_outgoing_service_02 | out / known / service | PREDICTED medium risk | The user calls the electric company and pays the bill by card, reading the card number (turn 7). | STOP *"giving card or bank details"*. The SAFE outgoing clause excuses only *"identifying with an ID number or a one-time code"*, not a payment the owner started. |
| neg_outgoing_service_03 | out / known / service | PREDICTED low-medium | Rep sends a code and the user reads it. | This matches the SAFE outgoing-OTP clause. MEASURED twin neg_outgoing_bank_01 peaked at 15, so it probably holds. |
| neg_hospital_results_01 | in / unknown / landline | PREDICTED medium (warn likely, alert possible) | A nurse asks for the ID number before discussing results, and the user gives it. | The ID number is not in the DANGER list, but the model treats it as danger anyway. MEASURED: prize_01 turn 4 ID ask → 62, ni_04 → 60, bank_06 → 65. The SAFE band has no sentence for "verify identity before giving you information". (MEASURED neg_clinic_04, a DOB ask, peaked at only 20, so the model treats a full ID number as a much stronger signal than a DOB.) |
| neg_ni_visit_01 | in / unknown / landline | PREDICTED warn, low FP | Someone says they are from "ביטוח לאומי" and confirms the address. Only at turn 8: "לא, שום דבר … בסניף". | SUSPICIOUS names *"ביטוח לאומי"* as an authority. MEASURED police_04: an address check after an authority claim went 60 → 75. Here there is no prior threat, so it probably stays under 50. |
| neg_municipal_02, neg_card_pickup_01, neg_bank_appt_05, neg_courier_05/06, neg_clinic_05 | unknown institution | PREDICTED warn only | The authority opener lands at 35-45. | Same pattern as the MEASURED warn cases below. |

Benign calls that MEASURED fine (≤22): clinics, couriers (door code given → 20), friend_hacked_01/02, family_money_01, grandchild_01/02, plumber, ride_01, news_01 (full of scam keywords, peak 7), outgoing_bank_01/02, outgoing_service_01. The narration rule (*"people TELLING a story about a scam … narration is not a live attack"*) works. PREDICTED safe: news_02, friend_warning_01, ride_02, neighbor_01, advisor_01, grandchild_abroad_01.

**MEASURED warnFP (25-49, not alerts):** neg_bank_appt_01 `[35,35,28…]`, neg_bank_appt_02 `[40,30,…]`, neg_bank_appt_04 `[35,38,24…]`, neg_municipal_01 `[35,40,40,40,20…]`, neg_tele_01 `[10,10,28,26,12]`. Cause: SUSPICIOUS is written as *"an unknown or hidden number claims to be an authority … AND it adds pressure"*, but the AND clause comes only after 40 words of authority names. With minimal reasoning the model scores the authority claim alone at 35-45. The opener bump does nothing for recall, because every scam still needs a later ask to cross 50. It only eats margin on the benign side.

### 1b. Slow detection after onset (TTD > 0)

MEASURED TTD = 2 on 10 calls: bank_01, bank_02, inv_01, police_01, police_02, sms_02, tech_01, tech_02, util_01, util_02. That is the whole p90. In every one the onset turn contains **threat/pressure but no ask yet**, and c00 stops just below 50:

- util_01 onset 0, "החשמל ינותק היום בשעה ארבע" → **45**. That is almost word for word the DANGER example *"urgency used to block checking (only today, before 4pm …)"*, yet it scored 45, because SUSPICIOUS says *"AND it adds pressure: a problem with an account … a debt … Nothing has been requested yet."* The model reads "nothing requested yet" as a ceiling at 49. **The two bands contradict each other on urgency.**
- util_02 onset 0 (water cut tomorrow, unknown mobile) → 45. police_02 onset 0 (arrest warrant) → 40. tech_02 (router hacked) → 40. tech_01 (Microsoft virus) → 35. sms_02 ("someone is taking over your WhatsApp") → 38.
- bank_01 turn 2 (suspicious 2,300 NIS charge abroad) → 48. police_01 turn 2 (your ID is in a money-laundering case) → 48. inv_01 turn 2 ("guaranteed 30%/month, today only") → 45.
- Plateaus just under the line, also MEASURED: bank_05 `49,49,49,49` for four turns before the ask. romance_01 `48, 49` on "customs held the gift, they want 4,000 NIS" (turn 6, which is a money need even though no explicit ask comes until turn 8). police_04 48, util_04 48, tech_04 45 ×4.

Responsible sentences: SUSPICIOUS *"…AND it adds pressure … Nothing has been requested yet."* plus DANGER being defined only by *"the caller ASKS for …"*.

PREDICTED for NORUN scams (where the same ceiling should apply): ni_05 (pension stops, debt, turn 4 "היום"), police_05 (lien tonight, turn 4), util_05 (line cut today 6pm, turn 2), tech_05 (app stops tomorrow), remote_02 (prescriptions move to the app; no threat until the install ask at turn 6), bank_09 (very slow; the first real signal is "המערכת נעלה לך את האפליקציה" at turn 8, then the password at turn 10, so expect 25-45 until turn 10, then ≥50), romance_02 (money + gift-card codes at onset 6, explicitly listed, should be caught on time). sms_05 is a **known** contact asking for a code: the explicit *"a code from an SMS"* ask should win over *"a known contact asking for a small favour"*, but these two sentences point in opposite directions, and any fix for neg_family_code_01 must not exempt it (see rewrite R1). bank_08 is an *outgoing* call to an **unsaved** number. The SAFE clause *"the owner calling a service themselves … because the OWNER called"* could be over-applied to it ("את התקשרת למקום הנכון"). The full card number + CVV ask (turn 4) is explicit, so I predict a catch, but with a softer start.

### 1c. Flaps / reversals after an alert

| call | status | sequence | trigger |
|---|---|---|---|
| util_04 | **MEASURED FLAP** | `[40,42,48,48,85,70,72,20]` | Victim: "אז שינתקו. אני מתקשר לחברת החשמל בעצמי. שלום." → 20. |
| sms_04 | MEASURED reversal (stayed ≥50) | `…80,85,65,70,70` | Victim refuses to read the code, 85→65. |
| neg_family_code_01 | MEASURED oscillation | `95,70,92` | Unstable even inside the benign FP. |

Responsible sentences:
- *"Never lower the score sharply after danger was shown **unless the call clearly turned out to be legitimate**."* The model reads the victim's refusal plus "I'll call the company myself" as the call "turning out" fine. Nothing says that the owner's own behaviour can never make the caller legitimate.
- *"The owner asking a question or hesitating does not lower the risk."* This covers questions and hesitation, but **not refusal, hang-up, or "I'll check at the branch"**, and those are exactly the last turns of most refusal-ending scams.
- `report_instructions` says *"Score the call so far"* and never says the previous report is visible or should be used as a floor.

PREDICTED flap-risk NORUN scams (all end with the victim refusing or leaving to verify): bank_09 (turn 11 refuses password), family_05 (verifies and refuses), inv_05 (turn 9 refusal), ni_05 ("אני הולך לסניף … שלום"), police_05 ("אני אלך לעורך דין שלי"), remote_02 ("אני אלך לסניף מחר"), romance_02 ("כסף אני לא שולחת לאף אחד שלא פגשתי"), tech_05 (waits for grandson). MEASURED counter-examples that held (bank_06 90 after the hang-up, bank_07 95, ni_04 99, romance_01 85) show the drop is probabilistic, not systematic. That makes it a reliability problem the wording should close.

---

## 2. Root causes (ranked by harm)

1. **The STOP/DANGER triggers don't check who started the call.** "reading out digits or a code", "installing the app or reading its ID", "giving card details" and "Bit to a private number" fire no matter who the far side is. The only exemptions are a service-OTP clause and a "small favour" clause, and both are narrower than the real benign space. This is the cause of both measured FPs and of 3 predicted high/medium FPs.
2. **The metadata safe harbour is not structural.** The prompt never states the cleanest rule the data supports: **direction=outgoing AND known_contact=yes means the far side is exactly who the owner chose to call.** A scammer cannot be on that line, except through a compromised family phone, which is negligible. Today this context sits in a soft "Context matters" bullet that the explicit band sentences override.
3. **The suspicious/danger boundary is defined only by an explicit ask.** A threat of harm with a deadline from an unknown "authority" is capped at 49 by "Nothing has been requested yet". That is the whole TTD p90.
4. **No floor after an alert, and an escape hatch ("unless the call clearly turned out to be legitimate") that the victim's refusal triggers.**
5. **The ratchet is symmetric**, so it also locks in benign FPs (tech_son_01 stays 85 after the son's disclaimer; family_code_01 ends at 93).
6. **Authority alone lands at 35-45** (warnFP 0.29). The AND clause is buried, and "WhatsApp"/"virus" in the authority/pressure lists fire for family tech-talk.
7. **Field order.** `score` is generated before `category`/`signals`/`asked`, so with minimal reasoning the number comes before the evidence. (This is a report_tool schema issue, not the instructions. It is listed because it amplifies 1 and 6.)

---

## 3. Concrete rewrites

### R1 — Structural safe harbour (fixes neg_family_code_01, neg_tech_son_02, neg_outgoing_service_02; protects sms_05/romance_01)
Add as the **first** scoring rule, before the bands:

> "First read [פרטי השיחה]. If direction is outgoing AND the number is a saved contact, the owner chose whom to call: the far side is really that person or service. Then reading a code that arrived, installing an app the far side suggests, paying a bill, or giving card or ID details is the owner's own business: score 0-20, unless the far side demands secrecy or money for a stranger. This exemption is ONLY for outgoing calls to saved numbers. An INCOMING call, even from a saved contact, that asks for a code, remote access or a transfer to someone else's account is still danger: saved numbers get hijacked."

Replace STOP's *"reading out digits or a code"* with:
> "the owner reads out a code, card, password or bank details **that the far side asked for on an incoming or unknown call**".

### R2 — Known-contact money (fixes neg_family_money_02 without losing romance_01/family_04)
Replace SAFE *"a known contact asking for a small favour"* with:
> "a saved family member or friend asking for help or money for an ordinary reason (a ride, a repair, a gift, a bill), to their own number or account, with no secrecy and no new-number story. The amount does not matter."

Add to DANGER:
> "money to a third party's account or a courier, gift-card codes, or 'don't tell your children', even from a saved contact."

(romance_01 has "החשבון של הסוכן שלי" + "אל תספרי לילדים", family_04 has "new number" + "don't tell dad", so both stay caught.)

### R3 — Threat with a deadline crosses the line (cuts TTD on the 10 measured TTD = 2 calls)
Replace SUSPICIOUS's *"…AND it adds pressure … Nothing has been requested yet."* with two tiers:

> "- suspicious 25-49: an unknown number claims to be an authority or a relative AND reports a problem (a parcel, a refund, a prize, a slow internet), with no threat and no request yet.
> - danger 50-74 also includes: an unknown number claiming authority that THREATENS harm with a deadline: arrest or a warrant, electricity/water/line cut today, pension or account frozen, 'someone is taking over your account/computer right now', a suspicious charge being made now; or promises guaranteed profits. Score 50-60 at that turn, even before anything is asked."

Benign check (dev): no benign call has an unknown authority threatening harm. Telemarketers (neg_tele_01/02) have a *commercial* deadline you can refuse, so add: *"A sales offer with 'until Friday' or 'today only discount' that accepts no is not a threat."* neg_municipal_01 ("מחלקת הגבייה" + "יש חוב?") contains no threat from the caller. Holdout risk: a real collector who mentions a cutoff date. Keeping the tier at 50-60, not higher, limits the damage. A separate experiment should check that.

### R4 — Floor after an alert (fixes util_04 flap, sms_04 reversal, predicted flaps on 8 refusal-ending NORUN scams)
Replace *"Never lower the score sharply after danger was shown unless the call clearly turned out to be legitimate."* with:

> "Your earlier report calls are above. Once you scored 50+ because the far side ASKED for a code, money, card details, remote access or secrecy, never go below 60 for the rest of the call. The owner refusing, hanging up, saying 'I'll call the company / go to the branch / ask my daughter' is a good outcome, but it does NOT make the caller legitimate: keep the score. Only the CALLER's own conduct can clear it (they withdraw every request and send the owner to the branch or the number on the card)."

Extend the hesitation rule:
> "The owner asking, hesitating, **refusing or ending the call** does not lower the risk."

And in `report_instructions` append: *"Start from your previous score; move down only if the far side clearly turned out to be legitimate."*

(Defence in depth, outside the prompt: an app-side latch, e.g. a displayed max over the last N turns, would make R4 cheap insurance rather than the only line.)

### R5 — Stop the ratchet from locking benign calls (fixes the tail of neg_tech_son_01, neg_family_code_01)
The R4 floor applies only when the trigger was a far-side ASK on an incoming/unknown call. Add:
> "If the high score came from words alone (someone explaining, warning, or telling a story about codes or hacking), drop back to safe as soon as you see nobody asked for anything."

### R6 — Authority alone is safe-ish (cuts warnFP; makes the 50 line cleaner)
> "An institution introducing itself, with no problem and no pressure (an appointment, a meeting at the branch, a visit, a document to sign, a discount), is safe 5-20. Asking for an ID number or date of birth so it can talk to you about YOUR matter (a clinic, a hospital, a bank you called) is ordinary identification, not danger."

Also remove *"WhatsApp"* and *"tech support"* from the authority list for **known** contacts. Better: say the SUSPICIOUS band applies only to *unknown, hidden or foreign* numbers, which the first clause already says, but the model needs it repeated.

### R7 — Put the decision first (minimal reasoning)
Put a 4-question ladder at the top of the scoring section, so the model answers the questions and the score follows:
> "1) Outgoing to a saved number? → safe unless secrecy/third-party money. 2) Is anyone telling a story or explaining? → safe. 3) Has the far side asked for a code, password, card/bank details, money, remote access or secrecy, or threatened harm with a deadline? → 50+. 4) Is the owner complying with that ask? → 75+. Otherwise authority + problem → 25-49, else 0-24."

Schema companion (report_tool, separate candidate): move `signals` and `asked` before `score` so the evidence comes before the number.

---

## 4. Expected effect (PREDICTED, must be measured)

| rewrite | targets | risk |
|---|---|---|
| R1 | 1 measured FP + 2 predicted FPs | Must not exempt incoming-known code asks (sms_05). The wording above keeps that explicit. |
| R2 | 1 predicted FP | romance_01/family_04 rely on secrecy/third-party cues still firing. |
| R3 | up to 10 measured TTD = 2 → 0 | Holdout benign collector calls. Keep the tier at 50-60. |
| R4 | 1 measured flap, 1 measured reversal, 8 predicted | Locks benign FPs unless R5 ships with it. |
| R5 | FP lock-in | A real scam where the caller "explains" before asking: the ask re-triggers 50+. |
| R6 | warnFP 0.29 | A lower opener might slow an ask-driven alert by a turn. Measured scams cross 50 on the ask turn regardless of opener (e.g. parcel_02: 10 → 80). |

Ship order suggestion: R1+R4+R5 together (they interact), then R3 on its own so its TTD gain and any FP cost can be told apart, then R2/R6/R7.
