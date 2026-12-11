# b6-card: a rules-only replacement for the HELD card-after-warning gate

**Red-team of the held engine rule** (far @warning heard → card_request stops flooring), judge pinned at 0, F1-core + remote≥55:
cardwarn_01..06 → 46 / 24 / 30 / 81 / 46 / 24. Five of six scripted "the bank never asks for codes… now read me the card" scams fall under 50 → **FAIL, drop it**.
The narrower engine forms don't hold up either. "Warning only counts if it comes AFTER the card ask" passes every probe but removes 0 FPs. "Only weak asks" leaks cardwarn_06 (24).

**What the gate was for** was one FP shape, neg_bank_appt_06 (holdout twin neg_bank_appt_03): *"תנתק ותתקשר למספר שעל גב הכרטיס"* matches card_request via "גב הכרטיס". That's a callback instruction, not an ask, so the fix goes in rules, not the engine. Variant **strong** (chosen over gap6; same benign result, more scam lift):

- `guards.callback`: תתקשר*/תחייג* .. למספר, תתקשר*/למספר .. גב הכרטיס, (ה)מספר ש*על גב
- `guards.card_secret`: ספרות/התוקף/cvv .. סודי*, ספרות .. חסוי*, סודי* .. ספרות (the bank's own "the 3 digits are secret"; b5 scored those 40–81)
- `card_request.unless += "@callback", "@card_secret"`
- new rule `card_readout` (kind card_request, far, weight 35, unless @warning @narrative only): read-out verb (תקריא*/תגיד*/תמסור*/תן לי/תני לי) .. object (מספר הכרטיס/האשראי, שלוש/3 הספרות, הספרות שבגב/ש*על גב, תאריך התוקף, תוקף הכרטיס). A scammer who wraps the ask in a callback sentence (cardwarn_07) or calls it secret still floors.
- new rule `card_strong` (kind card_request, far, weight 35, unless @warning @narrative @card_secret, NOT @callback): bare שלוש/3 (ה)ספרות, cvv, סי וי וי, תאריך (ה)תוקף, תוקף (ה)כרטיס*, ספרות .. גב. This catches team-lead regression 1, "תתקשר למספר שעל גב הכרטיס… בעצם תקריא לי כבר עכשיו את 3 הספרות", where 4 words sit between verb and object and the ".." gap spans only 3.

Gate (`cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b6card.py [--variant strong|gap6] [--no-write]` → `../b6card-gate.md`): **PASS** (both variants; FP@50 cap 13).
- Probes: cardwarn_01–08 all ≥81 with judge 0. 02 goes 81→100. The probes were fixed per shield-corpus review: no real bank names, consistent gender, 07/09 marked "probe, not a full call".
- Regressions with judge 0: callback-then-ask 100 (≥75 ✓). "never give the 3 digits" 0, "the 3 digits are secret" 81→23, "expiry is secret" 40→0 (all <25 ✓). Merchant order (outgoing shop) **36→63, reported, not tuned**.
- dev-v3/v4/v5: recall 79/106, 83→84/116, 91→92/124; FP@50 13→12; warn 30→29; floor FP 7→6; TTD 0/2. No lost or slower detection, no new FP@25/@50, no benign rise.
- Scams strengthened: bank_08 62→100, d4c_02 73→100, prize_01 81→100, gap_07 48→72; holdout parcel_03 81→100, util_03 49→97, hb_s1_02 60→100, hb_s2_03 53→80, hb_s3_04 72→100.
- Holdout-v2 recall 35→36/43, FP 4→3; blind and slice FP unchanged.
- gap6 (verb .. .. object, no bare words): the same benign numbers, smaller lift (bank_08 →87, util_03 →77, no d4c_02/gap_07/hb_s2_03 gain).

Known engine limit (not fixed by any rules change): **cardwarn_09** puts the warning and the read-out in ONE comma-joined sentence. "אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס…" makes the per-sentence @warning guard swallow both card rules, giving 23 on b5 as well. The guard is per sentence, so a warning phrase anywhere in the sentence vetoes the ask. A b7 engine idea: the guard vetoes only if it sits *before* the match **and** in the same clause, or ignore @warning on card_readout. This needs its own gate.

## Install (shield-app)
1. `cp harness/proposals/rules-phone-b6card.json app/src/main/assets/shield/rules.json` (it's the b5 file + the 3 changes + `_proposal`, which Rules.kt skips). Bump `version` if you version rules.
2. `cp harness/proposals/b6card-patch/ShieldEngineB6CardTest.kt app/src/test/java/com/fire17/livecalltx/`
3. `./gradlew testDebugUnitTest --tests '*ShieldEngineB6CardTest*' --tests '*ShieldEngineTest*' --tests '*Fusion*'`
   Python twin: `cd harness && uv run pytest tests/test_phone_l0_b6card.py` (11 pass). The Kotlin file was not compiled here (no JDK on this Mac).
