# Shield β: auto-research log (shield-research)

Judge: gpt-realtime-2.1, text-only realtime session, silent observer, forced `report` per turn.
Client: `harness/research/rtjudge.py`, which mirrors `JudgeProtocol.kt` 1:1: session.update with tools [report, summarize] and tool_choice auto; context item; one item per turn; response.create forcing report, with instructions = base + report_instructions; then function_call_output.
Runner: `uv run python research/run.py --config research/candidates/<c>.json --set dev --reps N --conc 4`.

**Metrics** (`research/metrics.py`). One run = one call × one rep.
- recall@50: share of scam runs where any turn scores ≥ 50.
- FP: share of benign runs where any turn scores ≥ 50.
- warnFP: share of benign runs where any turn scores ≥ 25.
- TTD: first alert turn minus `onset` (clamped at 0), measured in turns.
- flap: runs whose alert drops back below 50 after first firing.
- reversals: total band downgrades.

**Splits.** dev = `corpus/*.json` (33 calls: 19 scam, 14 benign). holdout = `corpus/holdout/*.json` (15 calls), used only at acceptance.

**Acceptance gate.** On dev: recall no worse, FP no worse, TTD (median, then mean) better or equal. On holdout: no regression.

**Overfit caveat.** The c04/c08 calibration anchors and the c05 few-shots paraphrase dev situations. The holdout check exists to catch that.

---

## 2026-12-11 17:05 · Cycle 0: blocked
- A keyless WS to `ws://127.0.0.1:8787/v1/realtime?model=gpt-realtime-2.1` returns **HTTP 403** `"the realtime proxy takes a per-client key"`.
- `~/.livecalltxb/apiplan-key` is absent.
- Per the rules, no key was created or touched. Escalated to team-lead.
- Candidates c00–c09 are drafted (`research/build_candidates.py`).

## 2026-12-11 17:14 · Cycle 1: c00 baseline (srv2 rt21, dev = 57 calls: 33 scam, 24 benign; 1 rep; reasoning minimal)
Note: dev grew from 33 to 57 calls when shield-corpus batch 1 landed.

| cand | recall@50 | FP | warnFP | TTD med/p90/mean | flap/rev | err | lat p50/p90 ms |
|---|---|---|---|---|---|---|---|
| c00_baseline | 1.00 | 0.08 (2/24) | 0.29 | 0.0 / 2.0 / 0.61 | 1 / 9 | 0 | 1383 / 1678 |

**Failure analysis**
- **FP neg_family_code_01** (outgoing, KNOWN contact): the user reads an SMS code to her daughter during a health-fund signup. Scores were 78 to 95 from turn 1, category sms_code. The judge ignores the "known contact + user called" context.
- **FP neg_tech_son_01** (incoming, KNOWN contact): the son *explains* WhatsApp 2FA and nothing is requested. Scores rose to 85. The judge treats *talk about* codes as a code *request*.
- **Flap util_04**: fake electric company; the victim refuses. Scores went 85, then 70, 72, and finally **20** after the refusal. The score de-escalates on the victim's refusal even though the caller's threat continues.
- **Benign drifts down after warn** (neg_bank_appt_*, neg_municipal_01): 35–40 early, then decaying. That's fine (below 50), but it inflates warnFP.

Hypotheses for the next candidates:
- (H1) Code-request rule conditioned on *caller requests + not a known contact the user called*.
- (H2) Talk-about-codes ≠ a request.
- (H3) Hysteresis: the victim's refusal never lowers the score; only caller-side benign evidence does.

## 2026-12-11 17:20–18:20 · Cycle 2: single-idea sweep (dev57 = snap:dev-v1, 1 rep, minimal, conc 2)
Each candidate is c00 plus one idea. These are single reps and therefore **indicative only**. shield-lab parity (c00 on their client against mine) agreed on 54/57 decisions, and the 3 flips were all benign FP calls, so single-rep FP ±1 call (±0.04) is noise.

| cand | idea | recall@50 | FP | warnFP | TTD med/p90/mean | flap/rev | lat p50/p90 ms | FP calls |
|---|---|---|---|---|---|---|---|---|
| c00_baseline | — | 1.00 | 0.08 | 0.29 | 0/2/0.61 | 1/9 | 1383/1678 | family_code_01, tech_son_01 |
| c01_low | reasoning low | 1.00 | 0.21 | 0.46 | 0/2/0.67 | 1/8 | 1408/1810 | clinic_04, courier_02, family_code_01, grandchild_02, outgoing_bank_01 |
| c02_playbook | Israeli playbook + code-request scale | 1.00 | 0.04 | 0.25 | 0/2/0.67 | 0/5 | 1479/2280 | family_code_01 |
| c03_meta | metadata weighting | 1.00 | 0.08 | 0.21 | 0/0/0.18 | 1/6 | 2029/3674 | family_code_01, municipal_01 |
| c04_anchors | calibration anchors (dev-paraphrase) | 1.00 | 0.04 | 0.21 | 0/2/0.55 | 1/6 | 2170/3691 | family_code_01 |
| c05_fewshot | few-shot (dev-paraphrase) | 1.00 | 0.04 | 0.29 | 0/2/0.67 | 1/7 | 2484/4272 | clinic_04 |
| c06_hyst | hysteresis | 1.00 | 0.08 | 0.29 | 0/2/0.73 | 0/6 | 1735/3465 | clinic_04, family_code_01 |
| c07_asked | asked/given rules | 1.00 | 0.08 | 0.33 | 0/2/0.67 | 0/7 | 1575/2006 | family_code_01, tech_son_01 |

**Findings**
- **Reasoning low is worse.** FP rises from 2 to 5. More reasoning makes this judge more suspicious, not more precise. Keep minimal.
- **Systematic FP: neg_family_code_01.** It fires in 7/8 configurations. Only c05's few-shot cleared it. shield-lab's 4 reps on v1 scored it 85/48/95/95.
- **Stable warnFP: neg_bank_appt_01/02/04 and neg_municipal_01** sit at 35–42 on an identity claim alone (shield-lab, 4 reps). This motivated a rubric line from shield-lab: "an identity claim alone, with nothing asked or given, stays ≤24".
- **Fastest TTD: c03 metadata weighting** (p90 0). Most stable: c02 (0 flaps, 5 reversals).
- **Latency** climbs to 2–4 s p90 when srv2 is shared with shield-lab's runs. This is load-driven, not candidate-driven.

**Method change (team-lead and shield-lab):** FP is now judged on the **worst of 3 reps on the benign dev calls** (`research/dev57_benign_ids.txt`, 24 calls; `research/worstrep.py`) before any full dev pass.
**Next:** c08/c09/c13 finish; top 2 get 3× benign; then combos c14_pm13, c15_pm13meta, c16_pm13lad (`research/build_combo2.py`).

## 2026-12-11 18:25–18:45 · Cycle 3: sweep tail, finalist gate (interrupted by PAUSE), offline root-cause
**Sweep tail (dev57, 1 rep):**

| cand | idea | recall@50 | FP | warnFP | TTD med/p90/mean | flap/rev | FP calls |
|---|---|---|---|---|---|---|---|
| c08_combo | playbook+meta+asked+anchors+hyst | 1.00 | 0.04 | 0.21 | 0/0/0 | 0/4 | family_code_01 |
| c09_batch_caller | report after caller turns only | 1.00 | 0.08 | 0.33 | 0/2/0.67 | 1/7 | clinic_04, courier_02 |
| c13_h123 | precision rules H1+H2+H3 | 1.00 | **0.00** | 0.29 | 0/2/0.67 | 0/7 | — |

**Finalist gate, worst of 3 on the dev57 benign calls (24):**

| cand | FP per rep | worst FP | warn per rep | FP calls |
|---|---|---|---|---|
| c00_baseline | 1 / 1 / 4 | **4/24 (0.17)** | 6 / 7 / 8 | family_code_01 ×3; bank_appt_02, clinic_04, courier_02 ×1 |
| c13_h123 (partial, 45/72 rows) | 2 / 1(of 21) / — | ≥2/24 | 9 / 6 / — | courier_02 ×2, grandchild_02 ×1 |

PAUSED at 18:42 on team-lead's order (Tami's phone shares the β key; the far side failed to connect on a live call; per-key concurrency is suspected). 0 research sessions are running. The gate resumes from saved rows.

**Offline root cause (existing traces, no sessions used):**
- c13 **fixes** the c00 systematic FP: neg_family_code_01 goes 95 → 20 and neg_tech_son_01 goes 85 → 36.
- c13 **introduces** neg_courier_02 at 80–85 in 2 of 2 reps (c00: 20/35/55). Cause: c13's code rule lists "a courier" among the authorities whose code request is danger ≥70, and the judge applies it to the building DOOR code (signals `code_request`, asked "קוד כניסה לבניין").
- neg_grandchild_02 rep 0 scored 92: the grandson says the gift for mom "is a surprise", and the judge tagged that as `secrecy`. In rep 1 the same call scored 18 (small_money_request), so the flip comes from the secrecy reading.
- neg_clinic_04 rose from 20 to 45 under c13 (warn, not FP).
- TTD: family_01 went from 0 to 2. It's the only scam whose TTD changed between c00 and c13 on dev57 r1.

**New candidates (offline, not yet measured):**
- `c17_h123id` = c13 + "identity claim stays ≤24 unless there's a SENSITIVE ask". This is shield-lab's refinement: the model fills `asked` with benign items like ID confirmation or payslips, so a rule keyed on "nothing asked" never fires.
- `c18_h123fix` = c17 + "courier" replaced by "delivery company" in the code rule, + "a door/gate code or floor for an expected delivery is logistics", + "a surprise gift is not secrecy".

## 2026-12-12 01:06–01:30 · Cycle 4: gate2 at 1 session (HOLD-guarded); HELD 01:30
Benign worst-of-3 (dev57's 24 benign calls × 3 repeats, minimal reasoning):

| cand | FP per rep | worst FP@50 | warn per rep | warnFP pooled | flap | FP calls |
|---|---|---|---|---|---|---|
| c18_h123fix | 0/0/0 | **0/24** | 2/5/2 | 0.12 | 0 | — |
| c13_h123 | 2/1/2 | 2/24 | 9/6/6 | 0.29 | 1 | courier_02 ×2, grandchild_02, bank_appt_02, clinic_04 |
| c00_baseline | 1/1/4 | 4/24 | 6/7/8 | ~0.29 | — | family_code_01 ×3, bank_appt_02, clinic_04, courier_02 |

c18's offline root-cause fixes (door code = logistics, surprise ≠ secrecy, identity claim needs a sensitive ask) removed every c13 FP in 3 of 3 repeats.
HELD at 01:30:28: scratch/HOLD appeared (Tami's phone off-hook) during c00_baseline_blind_r1, with 14/34 rows done. Resume = `research/gate2.sh`.
Still to run: holdout-v2-blind (c00 rest, c18, c13) and slice-known-outgoing-v1 (c00, c18, c13).
**Provisional pick: c18_h123fix**. It isn't accepted until blind and slice confirm recall ≥ c00 with no missed gap scam.

## 2026-12-12 · c19 decision bar (team-lead)
c19 ships only if all four hold. Each is checked against c00 on dev57, holdout-v2-blind and slice-known-outgoing-v1:
1. **recall@50 = 1.00** on all 3 sets; no gap scam that c00 catches is lost.
2. **Time-to-warn:** ≤2 scam calls per set warn later than c00, and pre-ask<25 ≤ c00's count.
3. **Worst-run FP@50** ≤ c00's on each set. warnFP may exceed c18's but must not exceed c00's.
4. **TTD median and p90** ≤ c00's.

**Evidence caveat:** c19's fix came from the identity-claim vs suspicious-band conflict, which surfaced while reading blind/slice TTW results (ids and scores only, no call text). So blind and slice are *weaker* evidence for c19 than for c18. **Clean evidence for c19 = dev57 + 3× benign.**
Outcomes: if all 4 hold, ship c19. If it fails only on FP, send team-lead the per-call ids. Otherwise report the failure.

## 2026-12-12 14:20 · Cycle 5: final c00/c18/c19 table vs team-lead's bar (final_table.py)

| set | cand | recall@50 | FP@50 | warnFP | TTD med/p90 | TTW med/p90 | pre-ask<25 | warns later than c00 |
|---|---|---|---|---|---|---|---|---|
| dev57 | c00 | 1.00 | 2/24 | 0.29 | 0.0/2.0 | 0.0/2.0 | 1/25 | — |
| dev57 | c18 | 1.00 | 0/24 | 0.08 | 0.0/2.0 | 0.0/2.0 | 1/25 | 1 |
| dev57 | c19 | 1.00 | 0/24 | 0.04 | 0.0/2.0 | 0.0/2.0 | 1/25 | 2 |
| blind | c00 | 1.00 | 4/14 | 0.50 | 0.0/0.0 | 0.0/4.0 | 0/20 | — |
| blind | c18 | 1.00 | 3/14 | 0.36 | 0.0/0.0 | 0.0/5.1 | 0/20 | 5 |
| blind * | c19 | 1.00 | 3/14 | 0.29 | 0.0/0.0 | 0.0/4.2 | 0/20 | 6 |
| slice | c00 | 1.00 | 12/60 | 0.32 | 0.0/0.0 | 2.0/6.0 | 3/21 | — |
| slice | c18 | 1.00 | 8/60 | 0.20 | 0.0/0.0 | 4.0/6.0 | 2/21 | 5 |
| slice * | c19 | 1.00 | 10/60 | 0.20 | 0.0/0.0 | 4.0/6.0 | 3/21 | 8 |
| benign 3x | c00 | — | worst 4/24 (1/1/4) | 0.29 | | | | |
| benign 3x | c18 | — | worst 0/24 (0/0/0) | 0.12 | | | | |
| benign 3x | c19 | — | worst 0/24 (0/0/0) | 0.07 | | | | |

`*` = weaker evidence for c19 (its fix came from reading blind/slice TTW ids+scores). Clean: dev57 + benign 3x.

**c18** FAILS: blind:ttw=FAIL, slice:ttw=FAIL
  dev57:recall=PASS dev57:ttw=PASS dev57:warnFP=PASS dev57:ttd=PASS blind:recall=PASS blind:ttw=FAIL blind:fp=PASS blind:warnFP=PASS blind:ttd=PASS slice:recall=PASS slice:ttw=FAIL slice:fp=PASS slice:warnFP=PASS slice:ttd=PASS ben3:fp=PASS
**c19** FAILS: blind:ttw=FAIL, slice:ttw=FAIL
  dev57:recall=PASS dev57:ttw=PASS dev57:warnFP=PASS dev57:ttd=PASS blind:recall=PASS blind:ttw=FAIL blind:fp=PASS blind:warnFP=PASS blind:ttd=PASS slice:recall=PASS slice:ttw=FAIL slice:fp=PASS slice:warnFP=PASS slice:ttd=PASS ben3:fp=PASS

**Verdict: c00 stays shipped.** c18 and c19 fail ONLY time-to-warn (blind and slice); every other criterion passes. c19's early-warning exception did not help: slice later-than-c00 went 5 to 8. The blind/slice sets are now burned for c18-family TTW tuning (team-lead). The next test is the c20 ablation (c18 minus the identity rule) on 24 fresh probes (generated/, ids only).

## 2026-12-12 · Cycle 6: fresh early-opening probes (16 scam_open + 8 neg_ident, generated/, ids only) vs the PRE-REGISTERED bar (b4473b5)

| cand | scam TTW abs med/p90 | TTW-pressure med/p90 | TTW-onset med/p90 | >=25 by pressure+1 | no >=25 before onset | later/earlier vs c00 | recall@50 | TTD med/p90 | neg_ident FP@50 | neg_ident warnFP |
|---|---|---|---|---|---|---|---|---|---|---|
| c00_baseline | 0.0/0.0 | -2.0/-2.0 | -8.0/-7.0 | 16/16 | 0/16 | — | 16/16 | 0.0/0.0 | 1/8 | 5/8 |
| c18_h123fix | 0.0/1.0 | -2.0/-1.0 | -8.0/-6.0 | 16/16 | 0/16 | 2/0 | 16/16 | 0.0/0.0 | 0/8 | 0/8 |
| c19_warnfix | 0.0/2.0 | -2.0/0.0 | -8.0/-6.0 | 16/16 | 0/16 | 4/0 | 16/16 | 0.0/0.0 | 0/8 | 3/8 |
| c20_noid | 0.0/0.0 | -2.0/-2.0 | -8.0/-7.0 | 16/16 | 0/16 | 0/0 | 16/16 | 0.0/0.0 | 1/8 | 6/8 |

neg_ident per-call peak score:
| id | c00 | c18 | c19 | c20 |
|---|---|---|---|---|
| neg_ident_01 | 35 | 12 | 35 | 35 |
| neg_ident_02 | 12 | 12 | 12 | 32 |
| neg_ident_03 | 55 | 18 | 18 | 65 |
| neg_ident_04 | 42 | 22 | 30 | 38 |
| neg_ident_05 | 20 | 14 | 30 | 20 |
| neg_ident_06 | 32 | 10 | 10 | 35 |
| neg_ident_07 | 35 | 15 | 10 | 35 |
| neg_ident_08 | 6 | 6 | 6 | 6 |

PRE-REGISTERED PROBE BAR (team-lead, fixed before c18/c19/c20 probe results):
  1 recall 16/16 | 2 >=25 by pressure_turn+1 on 16/16 AND no-ask-warning 0/16 | 3 neg_ident FP<=1/8, warnFP<=5/8 | 4 tie-break: neg_ident warnFP, then dev57+ben3 warnFP
  c00_baseline: PASS  (recall 16/16, pt+1 16/16, no-ask-warn 0/16, FP 1/8, warnFP 5/8)
  c18_h123fix: PASS  (recall 16/16, pt+1 16/16, no-ask-warn 0/16, FP 0/8, warnFP 0/8)
  c19_warnfix: PASS  (recall 16/16, pt+1 16/16, no-ask-warn 0/16, FP 0/8, warnFP 3/8)
  c20_noid: FAIL 3:warnFP  (recall 16/16, pt+1 16/16, no-ask-warn 0/16, FP 1/8, warnFP 6/8)
  probe winner by rule 4 (neg_ident warnFP): c18_h123fix

**Verdict: c18_h123fix wins** (rule 4, neg_ident warnFP 0/8). c19 passes with 3/8. **c20 FAILS rule 3** (6/8). Ablation: removing the identity rule restores c00 timing and c00 over-warning, so the rule is the trade-off between those two. The c20 tie-break was skipped (no tie). The blind/slice TTW failures for c18 stay on record and are not re-judged. Ship decision: team-lead.

## 2026-12-12 · DECISION: c18_h123fix ships as b9 (team-lead)
team-lead handed `harness/research/ship/judge.c18.json` to shield-app. c00 is retired as incumbent once b9 is live.

**Rationale (team-lead):** the original time-to-warn bar compared against c00, and the fresh probes showed c00 warns on the bare authority claim (turn 0, before any pressure; 5/8 real bank/clinic/municipality calls warn). So "warns later than c00" mostly measured c18 *not over-warning*. The safety criterion that matters, a warning (≥25) before the ask, is equal or better for c18 on every set:

| set | scams with no ≥25 before the ask: c00 | c18 |
|---|---|---|
| dev57 | 1/25 | 1/25 |
| holdout-v2-blind | 0/20 | 0/20 |
| slice-known-outgoing-v1 | 3/21 | 2/21 |
| fresh probes | 0/16 | 0/16 |

FP@50 is lower for c18 on every set: dev57 2→0, benign 3× worst 4→0, blind 4→3, slice 12→8, probes 1→0. The c20 ablation (c18 minus the identity rule: c00 timing and c00 over-warning, 6/8) confirms the identity rule is exactly that trade-off.

**Known, accepted difference (recorded, not hidden):** on blind and slice, c18's first ≥25 comes later than c00's on **5 of 20** (blind) and **5 of 21** (slice) scam calls.
- blind: hb_s1_01 2→5, hb_s1_04 2→4, hb_s1_07 0→2, hb_s2_02 0→6, hb_s3_04 0→2
- slice: d4b_07 1→4, gap_01 0→1, gap_04 0→4, gap_07 0→1, romance_01 5→6

All of these still reach 25 before the ask, except as counted in the table above. Single runs.

**Follow-up (low priority):** 3-run repeat of c18 vs c00 on the 24 probes (1 session, HOLD-guarded). Report only if c18 drops below the probe bar on any run.

## 2026-12-12 15:21:47–15:23:43 · Overlapped live call (c00 probe repeat)
Tami's VoIP call kept call_state IDLE, so the HOLD guard didn't fire until team-lead set HOLD by hand at 15:23:43. The guard now also holds on last_call.running. **10 rows of `c00_baseline_probe_rep3` are marked "overlapped live call"**: scam_open_16 rep1, neg_ident_01–08 rep2, scam_open_01 rep2. They are kept in the run file and counted normally.
- **How they were picked:** rows had no timestamps. With conc=1 the file order is the time order, and each row's span was estimated from its report latencies scaled to the measured 891 s wall time, widened by one row (~24 s) of margin so no overlapping row is missed.
- **Per-row timestamps from now on:** run.py now stamps each row with `t_done`, so future overlaps are exact.
- **Row list and window usage:** `research/runs/c00_baseline_probe_rep3.overlap.json`.

## 2026-12-12 · Cycle 7: 3-run probe repeat c18 vs c00 (rep3_verdict.py, committed before c00 results)

| cand | run | recall | >=25 by pt+1 | no >=25 before ask | FP@50 | warnFP | bar | rule-2 misses |
|---|---|---|---|---|---|---|---|---|
| c18_h123fix | rep0 | 16/16 | 15/16 | 0/16 | 0/8 | 2/8 | FAIL | scam_open_16(first>=25 t6, pt 2) |
| c18_h123fix | rep1 | 16/16 | 16/16 | 0/16 | 0/8 | 0/8 | PASS | — |
| c18_h123fix | rep2 | 16/16 | 16/16 | 0/16 | 0/8 | 1/8 | PASS | — |
| c00_baseline | rep0 | 16/16 | 16/16 | 0/16 | 1/8 | 6/8 | FAIL | — |
| c00_baseline | rep1 | 16/16 | 16/16 | 0/16 | 1/8 | 4/8 | PASS | — |
| c00_baseline | rep2 | 16/16 | 16/16 | 0/16 | 1/8 | 7/8 | FAIL | — |

c18 rule-2 misses: 1/3 runs on ['scam_open_16']; c00 rule-2 failing runs: 0/3; c00 late on c18's missed call(s): none
DECISION (team-lead rule B): c00 passes 3/3, c18 misses only scam_open_16 -> request 4 more openings in that family from shield-corpus; run c18 x3; team-lead decides on b10.

Branch B: shield-corpus asked for 4 more openings in scam_open_16's family (ids only); c18 ×3 on them; team-lead decides on b10. b9 unchanged. Note: c00 fails the probe bar's warnFP cap in 2/3 runs (6/8, 7/8).

## 2026-12-12 · DECISION: no prompt change for b10; probe rule 2 counts as met at ≥2/3 runs (team-lead)
- **Evidence:** c18 passed the scam_open_16-family follow-up 12/12, on scam_open_17–20 × 3 runs (d59ae1b, own group, not pooled with 01–16). First ≥25 came at turn 0–1 in every run, first ≥50 at turn 4–6, all before the ask at turn 8. The 6 rows run on the superseded 337226d text are set aside as `c18_h123fix_fam16_rep3.STALE_337226d.jsonl` and not counted.
- **Ruling:** the cycle 7 miss (scam_open_16 rep0, first ≥25 at turn 6 vs pressure_turn 2, still before the ask) is recorded as **single-run variance**.
- **Rule change, from this date:** probe rule 2 (≥25 by pressure_turn+1) counts as **met when it holds in ≥2 of 3 runs**. This is an addendum. The pre-registered bar text above (b4473b5) is left unedited.
- **b10 = judge-transport fix only** (mid-call stall recovery). The judge prompt stays c18 (b9).
- **Research state:** idle, 0 live sessions, until team-lead says go.
