# b6 patch: narrower F1 floors (card warning + remote margin)

Status: APPROVED by team-lead (2026-12-11), to land **after b5 ships**. Base: b5 commit `6efe4b3` (F1-core fusion, stale guard 3).
Rules (`rules.json`) unchanged. Only the code that decides whether L0 *floors* the fused score changes.

## What changes
| kind | b5 F1-core | b6 |
|---|---|---|
| card_request | always floors `max(blend, L0)` | floors only while the far side has said **no** `guards.warning` phrase this call (sticky) |
| remote_access | always floors | floors only while L0 ≥ danger + 5 (= 55) |
| code_request, payment, money_request | floors | floors (unchanged) |

Contact status is ignored on purpose: gap_05 is a saved "new number" scam (a known-contact card exemption lost it).
The payment narrowing was DROPPED (it lost police_01).

## Gate (harness/l0/gate_f1.py, narrow `b6a`, rules 83f8e02 = b5)
- No lost scam on dev-v1/v3/v4/v5. dev-v1 unchanged.
- Judge-independent floor FP on dev-v3/v4/v5: 8 → 6, warn 12 → 9 (removes neg_bank_appt_06, neg_soft_b_02).
- Floor-guaranteed detections: dev-v3 65/106, dev-v4 69/116, dev-v5 77/124 (same as F1-core).
- On the live rt21 f1check traces: neg_bank_appt_06 81 → 47; others unchanged.

## Files
- `engine-b6.diff`: applies to `6efe4b3` (`git apply --check` OK on the worktree at 21:33).
  - `Rules.kt`: `internal val warning: Matcher?` (compiled `guards.warning`).
  - `ShieldTypes.kt`: `Assessment.warned`.
  - `ShieldEngine.kt`: sticky `warned` set from committed FAR sentences; `peek()` snapshots and restores it; `reset()` clears it.
  - `Fusion.kt`: sticky `warned` from `l0(a)`, `floorAllowed(kind)`, `REMOTE_FLOOR_MARGIN = 5`.
- `FusionB6Test.kt` → `app/src/test/java/com/fire17/livecalltx/`. 6 tests whose numbers come from the Python twin `harness/tests/test_f1_b6.py`:
  - card after warning: L0 [23,23,81], fused 81 → [23,14,31].
  - card without warning: [23,81] unchanged.
  - remote low: L0 46; the first turn shows 46; after the verdict, 21 (F1-core 46).
  - remote high: [55,100].
  - code ask: [100].
  - `peek` restores `warned`.

## Install + verify (shield-app; needs the JDK)
```
git apply harness/proposals/b6-patch/engine-b6.diff
cp harness/proposals/b6-patch/FusionB6Test.kt app/src/test/java/com/fire17/livecalltx/
./gradlew testDebugUnitTest --tests '*FusionB6Test*' --tests '*ShieldEngine*' --tests '*ShieldLiveMiss*' --tests '*ShieldRealtime*'
```
**Honest gap:** the Kotlin twin has NOT been compiled or run here (no JDK on the lab Mac). If a number disagrees, report it; do not tune it to pass. The Python mirror is the reference. Partials must never set `warned` in the committed state, which `peek()` restoring it covers.
