# rules.json proposal p1 (shield-lab → shield-app) — guard additions only

Source: `harness/l0/propose_phone.py` (data-only transform of `app/src/main/assets/shield/rules.json` v1; never edits it).
Output: `harness/proposals/rules-phone-p1.json` (drop-in; `version` stays an int for Rules.kt).
Per team-lead: send to shield-app as a follow-up commit **after** the first APK.

## Edits
| guard | additions | targets |
|---|---|---|
| warning | לא אבקש(*), שום קוד, שום פרט, לא נבקש ממך, לא נשאל, לא נבקש לעולם | neg_bank_appt_04 |
| narrative | מתקשרים לאנשים, מתקשרים לזקנים, אומרים שהם, יש מקרים ש*, היו מקרים | neg_news_01 |
| household_code | סולמית, כוכבית, קומה, דירה, הכניסה | neg_courier_02 |
| appointment (new) | לפגישה, תביא*, להביא, להצטייד, בסניף, לסניף | neg_bank_appt_01, neg_municipal_01 |
Rule wiring: `code_request.unless += @household_code`; `id_request.unless += @appointment`.

## Gate (snap:dev-v3, T=50, phone_l0 port at parity with 2472a0a)
| run | recall | FP@50 | warnFP | TTD med/p90 |
|---|---|---|---|---|
| rules.json v1 | 74.5% (79/106) | 20/94 | 38/94 | 0/2 |
| **p1** | 74.5% (79/106) | **15/94** | **32/94** | 0/2 |
Per call: removed FP neg_bank_appt_01, neg_courier_02, neg_d4a_01, neg_municipal_01, neg_news_01 · new FP none ·
lost detection none · slower TTD none · no scam's max score dropped. → ACCEPT.
Holdout (report only, text never read): holdout-v2 FP 4→3/33, recall 35/43 unchanged; holdout-v2-blind FP 2→1/14, recall 19/20 unchanged.

## Not fixable by data (engine — for shield-app to decide)
- **criticalFloor ignores context:** neg_outgoing_bank_01 (outgoing, known, service number) and neg_h_family_code_01
  hit 90 when the user reads an OTP after a "code" mention. Suggest: skip the critical floor (or cap at danger) when
  direction=outgoing AND known contact.
- **guards are per sentence, per speaker:** the courier's "דלת" sits in the caller turn while the digits are in the
  user turn; and "לא נבקש… [sentence break] …גב הכרטיס" (neg_bank_appt_03) escapes the warning guard. Suggest:
  a guard may look back one sentence / the previous far turn.
- Remaining dev-v3 FPs: neg_bank_appt_04/06, neg_courier_04 (delivery fee + Bit is genuinely ambiguous), 7× neg_d4*,
  neg_outgoing_bank_01, neg_soft_b_02, neg_tech_son_03.
