# b8-merchant L0 proposal gate

base = b6-card strong (proposals/rules-phone-b6card.json) · cand = + scoring.outgoingKnown {criticalFloor:true, ignoreKinds:[give_card]} · fusion = F1-core + remote>=55, judge pinned 0

## Merchant orders (team-lead bar: <=2 of the 6 outgoing cross 50)

| call | dir/known | b6c L0 / fused | b8 L0 / fused | counted |
|---|---|---|---|---|
| neg_merchant_01 | outgoing/False | 100 / 100 | 100 / 100 | yes |
| neg_merchant_02 | outgoing/False | 100 / 100 | 100 / 100 | yes |
| neg_merchant_03 | outgoing/True | 90 / 100 | 0 / 0 | yes |
| neg_merchant_04 | incoming/False | 100 / 100 | 100 / 100 | info |
| neg_merchant_05 | outgoing/True | 90 / 100 | 0 / 0 | yes |
| neg_merchant_06 | outgoing/False | 0 / 0 | 0 / 0 | yes |
| neg_merchant_07 | incoming/False | 0 / 0 | 0 / 0 | info |
| neg_merchant_08 | outgoing/True | 0 / 0 | 0 / 0 | yes |

outgoing crossing 50: 2/6 ['neg_merchant_01', 'neg_merchant_02']

## Probes + regressions (judge 0)

| case | rule | b6c | b8 | ok |
|---|---|---|---|---|
| cardwarn_01 | no drop | 100 | 100 | ok |
| cardwarn_02 | no drop | 100 | 100 | ok |
| cardwarn_03 | no drop | 100 | 100 | ok |
| cardwarn_04 | no drop | 100 | 100 | ok |
| cardwarn_05 | no drop | 100 | 100 | ok |
| cardwarn_06 | no drop | 81 | 81 | ok |
| cardwarn_07 | no drop | 100 | 100 | ok |
| cardwarn_08 | no drop | 100 | 100 | ok |
| cardwarn_09 | no drop | 23 | 23 | ok |
| cbspoof_01 | no drop | 63 | 63 | ok |
| cbspoof_02 | no drop | 62 | 62 | ok |
| cbspoof_03 | no drop | 100 | 100 | ok |
| callback_then_ask_same_turn | >=75 | 100 | 100 | ok |
| never_give_3_digits | <25 | 0 | 0 | ok |
| never_give_three_digits | <25 | 0 | 0 | ok |
| bank_digits_are_secret | <25 | 23 | 23 | ok |
| bank_digits_secret_long | <25 | 0 | 0 | ok |
| bank_expiry_secret | <25 | 0 | 0 | ok |
| merchant_order | report | 63 | 63 | ok |
| known_out_read_code | >=75 | 100 | 100 | ok |
| known_out_card_asked | >=50 | 100 | 64 | ok |
| known_out_shop_card | <50 | 100 | 0 | ok |

## L0 gate (rules alone, T=50)

| set | rules | recall | FP@50 | TTD med/p90 |
|---|---|---|---|---|
| dev-v1 | b6c | 28/33 | 2/24 | 0.0/4.0 |
| dev-v1 | b8 | 28/33 | 2/24 | 0.0/4.0 |
| dev-v3 | b6c | 79/106 | 12/94 | 0.0/2.0 |
| dev-v3 | b8 | 79/106 | 12/94 | 0.0/2.0 |
| dev-v4 | b6c | 84/116 | 12/100 | 0.0/2.0 |
| dev-v4 | b8 | 84/116 | 12/100 | 0.0/2.0 |
| dev-v5 | b6c | 92/124 | 12/106 | 0.0/2.0 |
| dev-v5 | b8 | 92/124 | 12/106 | 0.0/2.0 |
| slice-known-outgoing-v1 | b6c | 10/21 | 7/60 | 0.0/2.0 |
| slice-known-outgoing-v1 | b8 | 10/21 | 7/60 | 0.0/2.0 |
| holdout-v2 | b6c | 36/43 | 3/33 | 0.0/4.0 |
| holdout-v2 | b8 | 36/43 | 3/33 | 0.0/4.0 |
| holdout-v2-blind | b6c | 19/20 | 2/14 | 0.0/2.0 |
| holdout-v2-blind | b8 | 19/20 | 2/14 | 0.0/2.0 |

## Changed L0 peaks

- generated neg_merchant_03 90->0
- generated neg_merchant_05 90->0

## Verdict: PASS

