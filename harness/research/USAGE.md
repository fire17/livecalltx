# Shield research: judge usage per run

Counts come from the realtime client; tokens are summed from `response.done.usage` (failed or retried sessions included).

| time | tag | set | reasoning | call-runs | sessions | responses | input tok | cached | output tok | wall s |
|---|---|---|---|---|---|---|---|---|---|---|
| 2026-12-11 17:14 | c00_dev_r1 | dev | minimal | 57 | 57 | 447 | 1034898 | 864768 | 45741 | 177 |
| 2026-12-11 17:17 | c01_low_dev_r1 (killed, re-scoped to dev57) | dev88 | low | 24 | ~24 | n/a | not captured (killed before summary) | | | |
- 2026-12-11 17:17 shield-lab shieldlab.run rt21 set=dev calls=5 sessions=5 responses=32 in=36729 out=4711 cached=25600 run=20261211-171728-rt21-dev
| 2026-12-11 17:21 | c01_low_dev57_r1 | dev | low | 35 | 35 | 265 | 609777 | 507264 | 28749 | 215 |
| 2026-12-11 17:28 | c02_playbook_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1194988 | 1031232 | 45853 | 417 |
| 2026-12-11 17:38 | c03_meta_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1095532 | 917888 | 45728 | 584 |
| 2026-12-11 17:43 | lab:rt21:20261211-rt21-devv1-lab | snap:dev-v1 | default | 57 | 57 | 447 | 1034629 | 887488 | 46111 | 598 |
| 2026-12-11 17:48 | c04_anchors_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1134950 | 940032 | 46158 | 598 |
| 2026-12-11 17:59 | c05_fewshot_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1139348 | 928704 | 46412 | 668 |
| 2026-12-11 18:08 | lab:rt21:20261211-rt21-devv1-benign-r1 | snap:dev-v1 | default | 24 | 24 | 181 | 408093 | 349888 | 17637 | 192 |
| 2026-12-11 18:08 | c06_hyst_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1068273 | 891008 | 45261 | 523 |
| 2026-12-11 18:10 | lab:rt21:20261211-rt21-devv1-benign-r2 | snap:dev-v1 | default | 24 | 24 | 181 | 406849 | 345728 | 17272 | 153 |
| 2026-12-11 18:13 | lab:rt21:20261211-rt21-devv1-benign-r3 | snap:dev-v1 | default | 24 | 24 | 181 | 407390 | 347264 | 17117 | 156 |
| 2026-12-11 18:15 | c07_asked_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1072161 | 907456 | 48160 | 407 |
| 2026-12-11 18:21 | c08_combo_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1425377 | 1252736 | 46880 | 373 |
| 2026-12-11 18:25 | c09_batch_caller_dev57_r1 | dev | minimal | 57 | 57 | 268 | 577567 | 488192 | 27634 | 228 |
| 2026-12-11 18:31 | c13_h123_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1155719 | 964416 | 45458 | 353 |
| 2026-12-11 18:38 | c00_baseline_ben3 | dev | minimal | 72 | 73 | 544 | 1221888 | 1049344 | 51956 | 419 |
| 2026-12-11 18:51 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 18:51 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 18:51 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 18:58 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 18:58 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 18:58 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 19:34 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 19:34 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 19:34 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 19:38 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 19:38 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 19:38 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:06 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:06 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:06 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:14 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:14 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:14 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:43 | lab:rt21:20261211-rt21-f1check | snap:dev-v5 | default | 8 | 8 | 93 | 241035 | 209344 | 9976 | 161 |
| 2026-12-11 20:50 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:50 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 20:50 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:03 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:03 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:03 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:33 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:33 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:33 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:59 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:59 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 21:59 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 22:20 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 22:20 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 22:20 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 22:44 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 22:44 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 22:44 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 23:18 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 23:18 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 23:18 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 23:35 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 23:35 | lab:oracle:r | snap:dev-v1 | default | 4 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-11 23:35 | lab:oracle:r | snap:dev-v1 | default | 2 | 14 | 103 | 30 | 0 | 6 | 0 |
| 2026-12-12 01:19 | c18_h123fix_ben3 | dev | minimal | 72 | 72 | 543 | 1473838 | 1271808 | 50549 | 819 |
| 2026-12-12 01:24 | c13_h123_ben3 | dev | minimal | 27 | 27 | 206 | 520026 | 436800 | 19382 | 306 |
| 2026-12-12 01:30 | c00_baseline_blind_r1 (held) | snap:holdout-v2-blind | minimal | 14 | 14 | 207 | 580763 | 510592 | 24337 | 333 |
