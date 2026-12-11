# p1 patch for shield-app (L0 false-positive fixes, target b3)

This is data only: no engine code changes. Install it in two steps:

1. `cp harness/proposals/rules-phone-p1.json app/src/main/assets/shield/rules.json`
2. `cp harness/proposals/p1-patch/ShieldEngineP1Test.kt app/src/test/java/com/fire17/livecalltx/`

The existing `ShieldEngineTest` (12 dialogues) must stay green. The new test asserts the exact scores that the
Python port produces under p1. Its Python twin is `harness/tests/test_phone_l0_p1.py`.

| dialogue (invented) | v1 | p1 | fixed by |
|---|---|---|---|
| bank "I won't ask for any detail or code" | 81 | 23 | warning + לא אבקש / שום קוד / שום פרט |
| bank "bring your ID to the meeting" | 52 | 23 | new `appointment` guard on id_request |
| courier door code + "סולמית, קומה" | 100 | 17 | household_code + code_request.unless @household_code |
| friend narrating news ("מתקשרים לאנשים ואומרים שהם…") | 12 | 0 | narrative + מתקשרים לאנשים / אומרים שהם |
| bank code scam (control) | 100 | 100 | unchanged |
| customs-fee code scam (control) | 53 | 53 | unchanged |

Corpus gate on snap:dev-v3: FP 20→15/94, warnFP 38→32, with recall and TTD unchanged. There are no new FPs and no lost
detections. Details: `harness/proposals/rules-phone-p1.md`.

These issues are engine-level and not part of this patch:
- criticalFloor ignores outgoing/known context;
- guards match per sentence and per speaker.
