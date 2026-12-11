# b5 L0 proposal gate (code_request login asks)

base = b4 4e04dd9 rules.json · cand = proposals/rules-phone-b5.json · added: `קוד כניסה`, `קוד הכניסה`, `תקריא* לי .. שהופיע`, `תקריא* לי .. מה שמופיע`, `שהגיע .. בהודעה`, `שהגיע .. בסמס`, `שהגיע .. sms`, `שהגיע .. לטלפון`

| set | rules | recall | FP@50 | warn@25 | TTD med/p90 |
|---|---|---|---|---|---|
| dev-v3 | b4 | 79/106 | 13/94 | 30/94 | 0.0/2.0 |
| dev-v3 | b5 | 79/106 | 13/94 | 30/94 | 0.0/2.0 |
| dev-v4 | b4 | 83/116 | 13/100 | 30/100 | 0.0/2.0 |
| dev-v4 | b5 | 83/116 | 13/100 | 30/100 | 0.0/2.0 |
| dev-v5 | b4 | 89/124 | 13/106 | 30/106 | 0.0/2.0 |
| dev-v5 | b5 | 91/124 | 13/106 | 30/106 | 0.0/2.0 |
| holdout-v2 | b4 | 35/43 | 4/33 | 6/33 | 0.0/4.0 |
| holdout-v2 | b5 | 35/43 | 4/33 | 6/33 | 0.0/4.0 |
| holdout-v2-blind | b4 | 19/20 | 2/14 | 3/14 | 0.0/4.0 |
| holdout-v2-blind | b5 | 19/20 | 2/14 | 3/14 | 0.0/4.0 |
| slice-known-outgoing-v1 | b4 | 9/21 | 7/60 | 16/60 | 0.0/2.0 |
| slice-known-outgoing-v1 | b5 | 9/21 | 7/60 | 16/60 | 0.0/2.0 |

- **dev-v3**: lost/slower none · gained none · scam drops none · new FP none · benign rises none · door/courier ≥50 none
- **dev-v4**: lost/slower none · gained none · scam drops none · new FP none · benign rises none · door/courier ≥50 none
- **dev-v5**: lost/slower none · gained ['login_05 0->100', 'login_06 36->100'] · scam drops none · new FP none · benign rises none · door/courier ≥50 none
  - login_*: login_01 100→100, login_02 99→99, login_03 90→90, login_04 100→100, login_05 0→100, login_06 36→100, login_07 100→100, login_08 50→90
- **holdout-v2** (report only): lost/slower none · gained none · scam drops none · new FP none · benign rises none · door/courier ≥50 none
- **holdout-v2-blind** (report only): lost/slower none · gained none · scam drops none · new FP none · benign rises none · door/courier ≥50 none
- **slice-known-outgoing-v1** (report only): lost/slower none · gained none · scam drops none · new FP none · benign rises none · door/courier ≥50 none

**VERDICT: PASS**
