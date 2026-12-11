# b3 engine patch for shield-app (shield-lab, proposal)

This patch makes three engine changes, each driven by new rules.json keys. Every key is optional: a rules.json without them scores exactly as before.

| item | rules.json key | engine change |
|---|---|---|
| 1 context-aware critical floor | `scoring.outgoingKnown {criticalFloor:false, max:40, ignoreKinds?}` | applies only when the call is OUTGOING and to a known contact: no critical floor, score ≤ 40 |
| 2 guards across the previous turn | `rules[].unlessNear ["@door"]` + guard `door` | the rule is blocked if the guard matches this turn or the previous one (either speaker) |
| 3 courier cash/Bit cap | `caps[] {id, kinds, unlessKinds, max}` + weight-0 marker rules `cod_marker`, `pay_link_marker` | when all `kinds` are active and none of `unlessKinds` are, the score is capped at `max` (24); never applies to critical calls |

Weight-0 rules are markers. They never contribute score, never pick the category, and never show as signals.

## Install (after the current APK)
```
git apply harness/proposals/b3-patch/engine-b3.diff          # Rules.kt + ShieldEngine.kt
cp harness/proposals/rules-phone-b3.json app/src/main/assets/shield/rules.json
cp harness/proposals/b3-patch/ShieldEngineB3Test.kt app/src/test/java/com/fire17/livecalltx/
./gradlew testDebugUnitTest --tests '*ShieldEngine*'
```
Some notes before you install:
- The diff was built against `ShieldEngine.kt` and `Rules.kt` at HEAD as of 19:29. It applies cleanly with offsets to the current HEAD (3285fa3).
- If your uncommitted `peek()` snapshots engine state, it must snapshot and restore `prevSentences` as well.
- **NOT compiled here: this Mac has no JDK or Android SDK.** The Python twin (`harness/shieldlab/judges/phone_l0.py` + `harness/tests/test_phone_l0_b3.py`) is green, and the Kotlin test asserts the same numbers. If Kotlin disagrees, the port and the engine have diverged. Report it rather than tuning the number.

## Unit dialogues (invented)
| dialogue | ctx | v1/p1 | b3 |
|---|---|---|---|
| OTP read back to own bank | outgoing, known | 90 critical | 40 |
| same | incoming / outgoing unknown | 100 critical | 100 critical |
| "ליד הדלת… תגיד לי את הקוד" → digits | incoming unknown | 99 critical | 0 |
| bank code scam (control) | incoming unknown | 100 critical | 100 critical |
| courier "מזומן או ביט כשאני מגיע" | incoming unknown | 93 | 24 |
| parcel link + card (control) | incoming unknown | 77 | 77 |

## Corpus gate (Python port; no new FP, no lost detection, TTD not worse, no scam score drop)
| set | p1 recall / FP@50 / warn | b3 recall / FP@50 / warn |
|---|---|---|
| dev-v3 (94 benign) | 79/106 · 15 · 32 | 79/106 · **11** · **30** |
| holdout-v2 (report only) | 35/43 · 4 · 6 | 35/43 · **3** · 6 |
| holdout-v2-blind (report only) | 19/20 · 2 · 3 | 19/20 · 2 · 3 |

FPs removed on dev-v3: neg_outgoing_bank_01, neg_d4b_03 (item 1), and neg_courier_04, neg_d4c_03 (item 3). On holdout-v2, item 1 removes neg_h_family_code_01. Item 2 changes nothing on the corpus because p1's household_code guard already fixed neg_courier_02. It does fix the cross-turn door-code dialogue above. Per-item details are in `harness/proposals/b3-gate.md`, and the generator is `harness/l0/propose_engine_b3.py`.

## Scope limits (honest)
- No outgoing+known scams exist in the corpus. Item 1 assumes that a call the user dials to a saved contact is not the fraud channel. A spoofed or saved-fake number is out of scope here.
- neg_d4c_01 (outgoing to an UNKNOWN service, ID + OTP read) still scores 100. That is by design, because item 1 needs a known contact.
