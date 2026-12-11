# b8-merchant: rules-only fix for benign merchant card orders

On b6-card (the b7 candidate), 4 of the 6 outgoing benign merchant calls in `corpus/generated/neg_merchant_*` crossed 50 with judge 0. In 03 (dental clinic) and 05 (taxi), the user dials a **saved** business and reads the card. There, only `me_card` (kind `give_card`, critical) fires, and the 90 floor makes the fused meter 100.

**Change:** add one key to `scoring` (on top of `rules-phone-b6card.json`):

```json
"outgoingKnown": { "criticalFloor": true, "ignoreKinds": ["give_card"] }
```

The b3 engine already parses and applies this (Rules.kt ~156, ShieldEngine.kt assess), so there is no Kotlin change. On an outgoing call to a saved contact, `give_card` is dropped. `give_code` and `give_id` still floor at 90. Far-side card asks (`card_request`, `card_readout`, `card_strong`) still score and still F1-floor.

## Gate (`cd harness && PYTHONPATH=.:l0 uv run python l0/propose_b8merchant.py`): PASS

- Outgoing merchants crossing 50: 4/6 → **2/6** (01 pizzeria and 02 hotel; both unknown numbers with a far-side card ask; accepted per the ≤2 bar). Calls 04 and 07 (incoming) are info only and unchanged.
- cardwarn_01..09 and cbspoof_01..03: no drop. All team-lead regressions hold.
- Known-outgoing guard rails:
  - Scammer-planted saved number asking for the SMS code: 100 → 100.
  - Asking for card + 3 digits: 100 → 64 (still ≥50 via card_request + F1).
- dev-v1/v3/v4/v5 and slice-known-outgoing-v1 (gated): recall, FP@50 and TTD identical.
- holdout-v2 / blind: identical.
- The only L0 peaks that change anywhere: neg_merchant_03 90→0, neg_merchant_05 90→0.

**Residual risk (named, not hidden):** a scammer who gets their number saved as a contact (e.g. a "new number" con), and then has the user call and read a card *without* asking in recognisable words, would no longer floor on the card read alone. The rt21 judge still runs. Code reads still floor. No corpus or probe case exhibits this.

## Install (shield-app, after b7)

```
git show <commit>:harness/proposals/rules-phone-b8merchant.json > app/src/main/assets/shield/rules.json
cp harness/proposals/b8merchant-patch/ShieldEngineB8MerchantTest.kt app/src/test/java/com/fire17/livecalltx/
./gradlew testDebugUnitTest --tests '*ShieldEngineB8MerchantTest*' --tests '*ShieldEngineB6CardTest*' --tests '*ShieldEngineTest*'
```

Python twin: `harness/tests/test_phone_l0_b8merchant.py` (same numbers). The Kotlin test was NOT compiled here (no JDK on the lab Mac).
