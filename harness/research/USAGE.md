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
| 2026-12-12 10:33 | c18_h123fix_ben3 | dev | minimal | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 2026-12-12 10:33 | c13_h123_ben3 | dev | minimal | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 2026-12-12 10:36 | c00_baseline_blind_r1 (held) | snap:holdout-v2-blind | minimal | 7 | 7 | 99 | 269496 | 233792 | 11165 | 157 |
| 2026-12-12 11:06 | c18_h123fix_ben3 | dev | minimal | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 2026-12-12 11:07 | c13_h123_ben3 | dev | minimal | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| 2026-12-12 11:12 | c00_baseline_blind_r1 | snap:holdout-v2-blind | minimal | 13 | 13 | 179 | 476024 | 428480 | 17020 | 285 |
| 2026-12-12 11:25 | c18_h123fix_blind_r1 | snap:holdout-v2-blind | minimal | 34 | 34 | 485 | 1552134 | 1403904 | 52077 | 811 |
| 2026-12-12 11:39 | c13_h123_blind_r1 | snap:holdout-v2-blind | minimal | 34 | 34 | 485 | 1452480 | 1323072 | 50324 | 825 |
| 2026-12-12 12:07 | c00_baseline_sko1_r1 | snap:slice-known-outgoing-v1 | minimal | 81 | 81 | 871 | 2162406 | 1921536 | 89028 | 1699 |
| 2026-12-12 12:33 | c18_h123fix_sko1_r1 | snap:slice-known-outgoing-v1 | minimal | 81 | 81 | 871 | 2561521 | 2278912 | 85183 | 1542 |
| 2026-12-12 12:56 | c13_h123_sko1_r1 | snap:slice-known-outgoing-v1 | minimal | 81 | 82 | 880 | 2413523 | 2126208 | 85682 | 1336 |
| 2026-12-12 13:08 | c18_h123fix_dev57_r1 | dev | minimal | 57 | 58 | 455 | 1261861 | 1081536 | 45909 | 733 |
| 2026-12-12 13:20 | c19_warnfix_dev57_r1 | dev | minimal | 57 | 57 | 447 | 1292685 | 1117568 | 45080 | 716 |
| 2026-12-12 13:36 | c19_warnfix_ben3 | dev | minimal | 72 | 73 | 547 | 1544493 | 1312960 | 50445 | 938 |
| 2026-12-12 13:50 | c19_warnfix_blind_r1 | snap:holdout-v2-blind | minimal | 34 | 36 | 487 | 1609878 | 1430592 | 52492 | 879 |
| 2026-12-12 14:13 | c19_warnfix_sko1_r1 (held) | snap:slice-known-outgoing-v1 | minimal | 77 | 77 | 830 | 2535205 | 2237440 | 82620 | 1372 |
| 2026-12-12 14:15 | c19_warnfix_sko1_r1 | snap:slice-known-outgoing-v1 | minimal | 4 | 4 | 41 | 124537 | 109888 | 4400 | 70 |
| 2026-12-12 14:23 | c00_baseline_probe_r1 | generated | minimal | 24 | 24 | 234 | 558853 | 473984 | 24105 | 459 |
| 2026-12-12 14:30 | c18_h123fix_probe_r1 | generated | minimal | 24 | 24 | 234 | 665303 | 584064 | 23089 | 437 |
| 2026-12-12 14:37 | c19_warnfix_probe_r1 | generated | minimal | 24 | 24 | 234 | 691300 | 611200 | 23327 | 401 |
| 2026-12-12 14:44 | c20_noid_probe_r1 | generated | minimal | 24 | 24 | 234 | 644455 | 547968 | 23391 | 410 |
| 2026-12-12 14:54 | c18_h123fix_probe_rep3 (held) | generated | minimal | 29 | 29 | 281 | 798672 | 694336 | 27904 | 493 |
| 2026-12-12 15:08 | c18_h123fix_probe_rep3 | generated | minimal | 43 | 43 | 421 | 1199791 | 1032320 | 42409 | 720 |
| 2026-12-12 15:23 | c00_baseline_probe_rep3 (held) | generated | minimal | 57 | 57 | 553 | 1317734 | 1139968 | 57050 | 891 |

> **2026-12-12 · overlapped live call:** Tami's VoIP call, 15:21:47–15:23:43, wasn't caught by the HOLD guard (call_state stayed IDLE; team-lead fixed it to also hold on last_call.running). Part of `c00_baseline_probe_rep3` ran during it. Usage in that window, **estimated**, 10 call-runs (scam_open_16 rep1, neg_ident_01–08 rep2, scam_open_01 rep2): 10 sessions / 95 responses / 224,553 input tok / 191,872 cached / 9,416 output tok. This is a subset of the `c00_baseline_probe_rep3 (held)` row above, not extra usage. Row list: `research/runs/c00_baseline_probe_rep3.overlap.json`.
| 2026-12-12 15:48 | c00_baseline_probe_rep3 | generated | minimal | 15 | 15 | 149 | 358086 | 309312 | 15854 | 262 |
| 2026-12-12 15:59 | c18_h123fix_fam16_rep3 | generated | minimal | 12 | 12 | 138 | 415497 | 359552 | 15117 | 255 |
