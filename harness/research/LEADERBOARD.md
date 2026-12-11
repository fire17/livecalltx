# Shield β judge leaderboard (dev; holdout checked only at acceptance)

Incumbent: **c00_baseline** (judge.json v1). Ranked by FP@50, then warnFP, then TTD (team-lead order). Single-rep dev57 rows are indicative only (±1 benign call is noise). Acceptance needs worst-of-3 benign plus a full dev pass plus holdout.

| rank | cand | set | recall@50 | FP | warnFP | TTD med/p90/mean | flap/rev | status |
|---|---|---|---|---|---|---|---|---|
| 1 | c02_playbook | dev57 r1 | 1.00 | 0.04 | 0.25 | 0/2/0.67 | 0/5 | sweep |
| 2 | c04_anchors | dev57 r1 | 1.00 | 0.04 | 0.21 | 0/2/0.55 | 1/6 | sweep (overfit risk) |
| 3 | c05_fewshot | dev57 r1 | 1.00 | 0.04 | 0.29 | 0/2/0.67 | 1/7 | sweep (overfit risk) |
| 4 | c03_meta | dev57 r1 | 1.00 | 0.08 | 0.21 | 0/0/0.18 | 1/6 | sweep |
| 5 | c00_baseline | dev57 r1 | 1.00 | 0.08 | 0.29 | 0/2/0.61 | 1/9 | incumbent |
| 6 | c06_hyst | dev57 r1 | 1.00 | 0.08 | 0.29 | 0/2/0.73 | 0/6 | sweep |
| 7 | c07_asked | dev57 r1 | 1.00 | 0.08 | 0.33 | 0/2/0.67 | 0/7 | sweep |
| 8 | c01_low | dev57 r1 | 1.00 | 0.21 | 0.46 | 0/2/0.67 | 1/8 | rejected |
