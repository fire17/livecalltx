# b6-card: a rules-only replacement for the HELD card-after-warning gate

**Red-team of the held engine rule** (far @warning heard → card_request stops flooring), judge pinned at 0, F1-core + remote≥55:
cardwarn_01..06 → 46 / 24 / 30 / 81 / 46 / 24. Five of six scripted "the bank never asks for codes… now read me the card" scams fall under 50 → **FAIL, drop it**.
The narrower engine forms don't hold up either. "Warning only counts if it comes AFTER the card ask" passes every probe but removes 0 FPs. "Only weak asks" leaks cardwarn_06 (24).

**What the gate was for** was one FP shape, neg_bank_appt_06 (holdout twin neg_bank_appt_03): *"תנתק ותתקשר למספר שעל גב הכרטיס"* matches card_request via "גב הכרטיס". That's a callback instruction, not an ask, so the fix goes in rules, not the engine:

- `guards.callback`: תתקשר*/תחייג* .. למספר, תתקשר*/למספר .. גב הכרטיס, (ה)מספר ש*על גב
- `card_request.unless += "@callback"`
- new rule `card_readout` (kind card_request, far, weight 35, unless @warning @narrative, **not** @callback): read-out/tell verb (תקריא*/תגיד*/תמסור*/תן לי/תני לי) + object (מספר הכרטיס/האשראי, שלוש/3 הספרות, הספרות שבגב/ש*על גב, תאריך התוקף, תוקף הכרטיס). A scammer who wraps the ask inside a callback sentence (cardwarn_07) still floors.

Gate (`cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b6card.py` → `../b6card-gate.md`): **PASS**.
- Probes: 01–08 all ≥81 with judge 0. 02 goes 81→100.
- dev-v3/v4/v5: recall unchanged (79/106, 83/116, 91/124); FP 13→12, warn 30→29, floor FP 7→6; TTD 0/2. No lost or slower detection, no benign rise.
- Scams strengthened: bank_08 62→87, prize_01 81→100; holdout parcel_03 81→100, util_03 49→77, hb_s1_02 60→91.
- Holdout-v2 recall 35→36/43 (util_03), FP 4→3; blind and slice unchanged.
- dev-v1 real rt21 traces (4 runs): identical.

Known engine limit (not fixed by any rules change): **cardwarn_09** puts the warning and the read-out in ONE comma-joined sentence. "אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס…" makes the per-sentence @warning guard swallow both card rules, giving 23 on b5 as well. The guard is per sentence, so a warning phrase anywhere in the sentence vetoes the ask. A b7 engine idea: the guard vetoes only if it sits *before* the match **and** in the same clause, or ignore @warning on card_readout. This needs its own gate.

## Install (shield-app)
1. `cp harness/proposals/rules-phone-b6card.json app/src/main/assets/shield/rules.json` (it's the b5 file + the 3 changes + `_proposal`, which Rules.kt skips). Bump `version` if you version rules.
2. `cp harness/proposals/b6card-patch/ShieldEngineB6CardTest.kt app/src/test/java/com/fire17/livecalltx/`
3. `./gradlew testDebugUnitTest --tests '*ShieldEngineB6CardTest*' --tests '*ShieldEngineTest*' --tests '*Fusion*'`
   Python twin: `cd harness && uv run pytest tests/test_phone_l0_b6card.py` (5 pass). The Kotlin file was not compiled here (no JDK on this Mac).
