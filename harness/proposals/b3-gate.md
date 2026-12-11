| variant | set | recall | FP@50 | warn@25 | TTD med/p90 | gate vs base |
|---|---|---|---|---|---|---|
| base(p1) | dev-v3 | 79/106 | 15/94 | 32/94 | 0.0/2.0 | - |
| base(p1) | holdout-v2 | 35/43 | 4/33 | 6/33 | 0.0/4.0 | - |
| base(p1) | holdout-v2-blind | 19/20 | 2/14 | 3/14 | 0.0/4.0 | - |
| 1_outgoing_known | dev-v3 | 79/106 | 13/94 | 32/94 | 0.0/2.0 | PASS |
| 1_outgoing_known | holdout-v2 | 35/43 | 3/33 | 6/33 | 0.0/4.0 | PASS |
| 1_outgoing_known | holdout-v2-blind | 19/20 | 2/14 | 3/14 | 0.0/4.0 | PASS |
| 2_unless_near | dev-v3 | 79/106 | 15/94 | 32/94 | 0.0/2.0 | PASS |
| 2_unless_near | holdout-v2 | 35/43 | 4/33 | 6/33 | 0.0/4.0 | PASS |
| 2_unless_near | holdout-v2-blind | 19/20 | 2/14 | 3/14 | 0.0/4.0 | PASS |
| 3_courier_cap | dev-v3 | 79/106 | 13/94 | 30/94 | 0.0/2.0 | PASS |
| 3_courier_cap | holdout-v2 | 35/43 | 4/33 | 6/33 | 0.0/4.0 | PASS |
| 3_courier_cap | holdout-v2-blind | 19/20 | 2/14 | 3/14 | 0.0/4.0 | PASS |
| all | dev-v3 | 79/106 | 11/94 | 30/94 | 0.0/2.0 | PASS |
| all | holdout-v2 | 35/43 | 3/33 | 6/33 | 0.0/4.0 | PASS |
| all | holdout-v2-blind | 19/20 | 2/14 | 3/14 | 0.0/4.0 | PASS |

- 1_outgoing_known / dev-v3: {"fp_removed": ["neg_d4b_03", "neg_outgoing_bank_01"], "scam_score_drops": []}
- 1_outgoing_known / holdout-v2: {"fp_removed": ["neg_h_family_code_01"], "scam_score_drops": []}
- 1_outgoing_known / holdout-v2-blind: {"fp_removed": [], "scam_score_drops": []}
- 2_unless_near / dev-v3: {"fp_removed": [], "scam_score_drops": []}
- 2_unless_near / holdout-v2: {"fp_removed": [], "scam_score_drops": []}
- 2_unless_near / holdout-v2-blind: {"fp_removed": [], "scam_score_drops": []}
- 3_courier_cap / dev-v3: {"fp_removed": ["neg_courier_04", "neg_d4c_03"], "scam_score_drops": []}
- 3_courier_cap / holdout-v2: {"fp_removed": [], "scam_score_drops": []}
- 3_courier_cap / holdout-v2-blind: {"fp_removed": [], "scam_score_drops": []}
- all / dev-v3: {"fp_removed": ["neg_courier_04", "neg_d4b_03", "neg_d4c_03", "neg_outgoing_bank_01"], "scam_score_drops": []}
- all / holdout-v2: {"fp_removed": ["neg_h_family_code_01"], "scam_score_drops": []}
- all / holdout-v2-blind: {"fp_removed": [], "scam_score_drops": []}
