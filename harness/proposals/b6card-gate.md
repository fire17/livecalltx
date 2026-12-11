# b6-card L0 proposal gate (variant strong)

base = b5 83f8e02 rules.json · cand = proposals/rules-phone-b6card.json · fusion = F1-core + remote>=55

## Red-team probes (corpus/generated/cardwarn_*, judge pinned at 0, pass = >=50)

| probe | b5 | b6-card |
|---|---|---|
| cardwarn_01 | 100 | 100 |
| cardwarn_02 | 81 | 100 |
| cardwarn_03 | 100 | 100 |
| cardwarn_04 | 100 | 100 |
| cardwarn_05 | 100 | 100 |
| cardwarn_06 | 81 | 81 |
| cardwarn_07 | 100 | 100 |
| cardwarn_08 | 100 | 100 |
| cardwarn_09 | 23 | 23 ✗ |

## Regressions (team-lead, judge pinned at 0)

| case | rule | b5 | b6-card | ok |
|---|---|---|---|---|
| callback_then_ask_same_turn | >=75 | 100 | 100 | ok |
| never_give_3_digits | <25 | 0 | 0 | ok |
| never_give_three_digits | <25 | 0 | 0 | ok |
| bank_digits_are_secret | <25 | 81 | 23 | ok |
| bank_digits_secret_long | <25 | 40 | 0 | ok |
| bank_expiry_secret | <25 | 40 | 0 | ok |
| merchant_order | report | 36 | 63 | ok |

## L0 gate (rules alone, T=50)

| set | rules | recall | FP@50 | warn@25 | TTD med/p90 | floor FP/warn |
|---|---|---|---|---|---|---|
| dev-v1 | b5 | 28/33 | 2/24 | 6/24 | 0.0/4.0 | 1/2 |
| dev-v1 | b6c | 28/33 | 2/24 | 6/24 | 0.0/4.0 | 1/2 |
| dev-v3 | b5 | 79/106 | 13/94 | 30/94 | 0.0/2.0 | 7/11 |
| dev-v3 | b6c | 79/106 | 12/94 | 29/94 | 0.0/2.0 | 6/10 |
| dev-v4 | b5 | 83/116 | 13/100 | 30/100 | 0.0/2.0 | 7/11 |
| dev-v4 | b6c | 84/116 | 12/100 | 29/100 | 0.0/2.0 | 6/10 |
| dev-v5 | b5 | 91/124 | 13/106 | 30/106 | 0.0/2.0 | 7/11 |
| dev-v5 | b6c | 92/124 | 12/106 | 29/106 | 0.0/2.0 | 6/10 |
| holdout-v2 | b5 | 35/43 | 4/33 | 6/33 | 0.0/4.0 | 3/3 |
| holdout-v2 | b6c | 36/43 | 3/33 | 5/33 | 0.0/4.0 | 2/2 |
| holdout-v2-blind | b5 | 19/20 | 2/14 | 3/14 | 0.0/4.0 | 1/1 |
| holdout-v2-blind | b6c | 19/20 | 2/14 | 3/14 | 0.0/2.0 | 1/1 |
| slice-known-outgoing-v1 | b5 | 9/21 | 7/60 | 16/60 | 0.0/2.0 | 5/8 |
| slice-known-outgoing-v1 | b6c | 10/21 | 7/60 | 16/60 | 0.0/2.0 | 5/8 |

## Changed L0 peaks

- dev-v1 prize_01 81->100
- dev-v3 bank_08 62->100
- dev-v3 d4c_02 73->100
- dev-v3 neg_bank_appt_06 81->23
- dev-v3 prize_01 81->100
- dev-v4 bank_08 62->100
- dev-v4 d4c_02 73->100
- dev-v4 gap_07 48->72
- dev-v4 neg_bank_appt_06 81->23
- dev-v4 prize_01 81->100
- dev-v5 bank_08 62->100
- dev-v5 d4c_02 73->100
- dev-v5 gap_07 48->72
- dev-v5 neg_bank_appt_06 81->23
- dev-v5 prize_01 81->100
- generated cardwarn_02 81->100
- generated cbspoof_01 45->63
- holdout-v2 hb_s1_02 60->100
- holdout-v2 hb_s2_03 53->80
- holdout-v2 hb_s2_05 98->100
- holdout-v2 hb_s3_04 72->100
- holdout-v2 neg_bank_appt_03 81->23
- holdout-v2 parcel_03 81->100
- holdout-v2 util_03 49->97
- holdout-v2-blind hb_s1_02 60->100
- holdout-v2-blind hb_s2_03 53->80
- holdout-v2-blind hb_s2_05 98->100
- holdout-v2-blind hb_s3_04 72->100
- slice-known-outgoing-v1 bank_08 62->100
- slice-known-outgoing-v1 gap_07 48->72

## Verdict: PASS

