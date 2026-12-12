# Shield β judge leaderboard (dev; holdout checked only at acceptance)

Incumbent: **c18_h123fix → ships as b9** (team-lead 2026-12-12; was c00_baseline = judge.json v1). Ranked by FP@50, then warnFP, then TTD (team-lead order). Single-rep dev57 rows are indicative only (±1 benign call is noise). Acceptance needs worst-of-3 benign + holdout-v2-blind + known/outgoing slice + a full dev pass.

**Benign worst-of-3 (dev57 24×3):** c18_h123fix 0/24 FP (warn 2/5/2) · c13_h123 2/24 (9/6/6) · c00 4/24 (6/7/8). c18 = provisional pick; blind and slice pending (HELD 01:30).

Queued, unmeasured: c17_h123id, c14p_pm13, c10p/c11p/c12p, c15, c16. 

| rank | cand | set | recall@50 | FP | warnFP | TTD med/p90/mean | flap/rev | status |
|---|---|---|---|---|---|---|---|---|
| 1 | c13_h123 | dev57 r1 | 1.00 | 0.00 | 0.29 | 0/2/0.67 | 0/7 | finalist; ben3 partial worst ≥2/24 (courier_02, grandchild_02) |
| 2 | c08_combo | dev57 r1 | 1.00 | 0.04 | 0.21 | 0/0/0 | 0/4 | finalist (overfit risk; blind holdout pending) |
| 3 | c02_playbook | dev57 r1 | 1.00 | 0.04 | 0.25 | 0/2/0.67 | 0/5 | sweep |
| 4 | c04_anchors | dev57 r1 | 1.00 | 0.04 | 0.21 | 0/2/0.55 | 1/6 | sweep (overfit risk) |
| 5 | c05_fewshot | dev57 r1 | 1.00 | 0.04 | 0.29 | 0/2/0.67 | 1/7 | sweep (overfit risk) |
| 6 | c03_meta | dev57 r1 | 1.00 | 0.08 | 0.21 | 0/0/0.18 | 1/6 | sweep |
| 7 | c00_baseline | dev57 r1 / ben3 | 1.00 | 0.08 (worst-of-3 0.17) | 0.29 | 0/2/0.61 | 1/9 | incumbent |
| 8 | c06_hyst | dev57 r1 | 1.00 | 0.08 | 0.29 | 0/2/0.73 | 0/6 | sweep |
| 9 | c07_asked | dev57 r1 | 1.00 | 0.08 | 0.33 | 0/2/0.67 | 0/7 | sweep |
| 10 | c09_batch_caller | dev57 r1 | 1.00 | 0.08 | 0.33 | 0/2/0.67 | 1/7 | rejected |
| 11 | c01_low | dev57 r1 | 1.00 | 0.21 | 0.46 | 0/2/0.67 | 1/8 | rejected |

**Fresh probes (pre-registered bar, cycle 6):** c18 PASS, winner (neg_ident warnFP 0/8) · c19 PASS (3/8) · c00 PASS (5/8) · c20 FAIL (6/8). **c18 shipped as b9** (handed to shield-app). Known accepted difference: blind/slice 5 later first-warns each vs c00 (see RESULTS).
