# b5 patch: login-code asks (rules only, no engine change)

Built on b4 as shipped (`4e04dd9`) by `harness/l0/propose_b5.py`. The full rules file is at `harness/proposals/rules-phone-b5.json`, and the gate report is `harness/proposals/b5-gate.md`.

## Change

`code_request.patterns` gains:

```
"קוד כניסה", "קוד הכניסה",
"תקריא* לי .. שהופיע", "תקריא* לי .. מה שמופיע",
"שהגיע .. בהודעה", "שהגיע .. בסמס", "שהגיע .. sms", "שהגיע .. לטלפון"
```

Bare `"תקריא* לי .. שהגיע"` is left out on purpose. It fires when someone asks you to read a letter aloud ("תקריא לי את המכתב שהגיע מהעירייה" scores 40, and 99 critical once a case number follows). "קוד הכניסה לבניין" and door/lobby codes stay safe through the b4 `@household_code` guard and the `unlessNear @door` rule.

## Gate (offline, Python port)

| snapshot | recall b4 → b5 | FP@50 | warn | TTD med/p90 |
|---|---|---|---|---|
| dev-v5 | 89 → 91 /124 | 13 → 13 /106 | 30 → 30 | 0/2 |
| dev-v3, dev-v4 | unchanged | unchanged | unchanged | unchanged |

- Calls gained: login_05 (0→100) and login_06 (36→100). login_08 rose 50→90.
- Regressions: no lost or slower scam, no new false positive, no benign call rose, and every neg_door_code_* and neg_courier_* call stays below 50.
- Holdout-v2, holdout-v2-blind and slice-known-outgoing-v1 are unchanged (report-only).

## Install

1. Copy the added patterns into `app/src/main/assets/shield/rules.json`, in `code_request.patterns`. The alternative is to take `rules-phone-b5.json` and drop its `_proposal` key. `Rules.kt` skips `_`-prefixed keys anyway.
2. Bump `version`.
3. Copy `ShieldEngineB5Test.kt` to `app/src/test/java/com/fire17/livecalltx/`.
4. Run `./gradlew testDebugUnitTest --tests '*ShieldEngineB5Test*' --tests '*ShieldEngineTest*' --tests '*ShieldEngineB3Test*' --tests '*ShieldRealtimeTest*'`.

The Kotlin expected numbers come from the Python port (`harness/tests/test_phone_l0_b5.py` holds the same 6 dialogues). If Kotlin disagrees, report it: that means the port and the engine diverge, so don't tune the number to match.
