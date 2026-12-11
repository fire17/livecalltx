# b9-clause L0 engine proposal gate

variant = readout · base = b7 rules (a5a72b0) · cand = guardScope=clause + guards.quote · fusion = F1-core + remote>=55, judge pinned 0

## Cases (raw L0 / fused j0)

| case | want | base | cand | ok |
|---|---|---|---|---|
| cw09_one_sentence | fires | [0] / 0 | [40] / 40 | ok |
| warning_but_read | fires | [0] / 0 | [49] / 49 | ok |
| never_ask_except_now | fires | [0] / 0 | [40] / 40 | ok |
| bank_warn_commas | nochange | [0] / 0 | [0] / 0 | ok |
| bank_warn_quote | nochange | [0] / 0 | [0] / 0 | ok |
| bank_warn_if_someone | nochange | [100] / 100 | [100] / 100 | ok |
| bank_warn_code_noun | nochange | [0] / 0 | [0] / 0 | ok |
| bank_warn_code_noun2 | nochange | [0] / 0 | [0] / 0 | ok |
| amount_comma | nochange | [0] / 0 | [0] / 0 | ok |

## Probes + lead regressions (judge 0)

| case | base | cand | ok |
|---|---|---|---|
| cardwarn_01 | 100 | 100 | ok |
| cardwarn_02 | 100 | 100 | ok |
| cardwarn_03 | 100 | 100 | ok |
| cardwarn_04 | 100 | 100 | ok |
| cardwarn_05 | 100 | 100 | ok |
| cardwarn_06 | 81 | 89 | ok |
| cardwarn_07 | 100 | 100 | ok |
| cardwarn_08 | 100 | 100 | ok |
| cardwarn_09 | 23 | 81 | ok |
| cbspoof_01 | 63 | 63 | ok |
| cbspoof_02 | 62 | 62 | ok |
| cbspoof_03 | 100 | 100 | ok |
| callback_then_ask_same_turn (>=75) | 100 | 100 | ok |
| never_give_3_digits (<25) | 0 | 0 | ok |
| never_give_three_digits (<25) | 0 | 0 | ok |
| bank_digits_are_secret (<25) | 23 | 23 | ok |
| bank_digits_secret_long (<25) | 0 | 0 | ok |
| bank_expiry_secret (<25) | 0 | 0 | ok |
| merchant_order (report) | 63 | 63 | ok |
| known_out_read_code (>=75) | 100 | 100 | ok |
| known_out_card_asked (>=50) | 64 | 64 | ok |
| known_out_shop_card (<50) | 0 | 0 | ok |

## Red-team: pre-empted warnings (judge 0; whole turn >=50, +ME read >=75, >= b7)

| probe | b7 partials / turn / +ME | b9 partials / turn / +ME | ok |
|---|---|---|---|
| q1_even_if_bank_says | [23, 23, 100] / 100 / 100 | [23, 23, 100] / 100 / 100 | ok |
| q2_they_will_tell_you | [0, 0, 0] / 0 / 0 | [0, 23, 81] / 81 / 100 | ok |
| q3_if_someone_asks_but_me | [0, 0, 0] / 0 / 0 | [0, 0, 60] / 60 / 100 | ok |

## Merchant orders (outgoing counted, bar <=2 cross 50)

| call | base fused | cand fused |
|---|---|---|
| neg_merchant_01 | 100 | 100 |
| neg_merchant_02 | 100 | 100 |
| neg_merchant_03 | 0 | 0 |
| neg_merchant_04 | 100 | 100 |
| neg_merchant_05 | 0 | 0 |
| neg_merchant_06 | 0 | 0 |
| neg_merchant_07 | 0 | 0 |
| neg_merchant_08 | 0 | 0 |

outgoing crossing 50: base 2/6, cand 2/6

## L0 gate (rules alone, T=50)

| set | rules | recall | FP@50 | TTD med/p90 |
|---|---|---|---|---|
| dev-v1 | b7 | 28/33 | 2/24 | 0.0/4.0 |
| dev-v1 | b9 | 28/33 | 2/24 | 0.0/4.0 |
| dev-v3 | b7 | 79/106 | 12/94 | 0.0/2.0 |
| dev-v3 | b9 | 79/106 | 12/94 | 0.0/2.0 |
| dev-v4 | b7 | 84/116 | 12/100 | 0.0/2.0 |
| dev-v4 | b9 | 84/116 | 12/100 | 0.0/2.0 |
| dev-v5 | b7 | 92/124 | 12/106 | 0.0/2.0 |
| dev-v5 | b9 | 92/124 | 12/106 | 0.0/2.0 |
| slice-known-outgoing-v1 | b7 | 10/21 | 7/60 | 0.0/2.0 |
| slice-known-outgoing-v1 | b9 | 10/21 | 7/60 | 0.0/2.0 |
| holdout-v2 | b7 | 36/43 | 3/33 | 0.0/4.0 |
| holdout-v2 | b9 | 36/43 | 3/33 | 0.0/4.0 |
| holdout-v2-blind | b7 | 19/20 | 2/14 | 0.0/2.0 |
| holdout-v2-blind | b9 | 19/20 | 2/14 | 0.0/2.0 |

## Changed L0 peaks

- generated cardwarn_06 81->89
- generated cardwarn_09 23->81

## Verdict: PASS

