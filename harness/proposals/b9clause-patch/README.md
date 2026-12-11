# b9-clause: the cardwarn_09 per-sentence limit (engine + rules)

**Problem.** Guards are checked per sentence, and the splitter ignores commas. So in
"אל תמסור קוד לאף אחד, רק תקריא לי את מספר הכרטיס ואת שלוש הספרות שבגב" the @warning hit hides the read-out
ask. cardwarn_09 = 23 with the judge at 0 (b7).

**Engine.** A new optional rule key, `"guardScope": "sentence"` (the default, unchanged) | `"clause"`. A clause rule
that fires on no whole sentence is tried on each comma clause, with the same pattern and `unless` check. Commas
between digits don't split; the Arabic comma ، does. `unlessNear`, `after`, speaker and scoring are untouched.
Any other value throws on parse.

**Rules.** card_readout gets `guardScope: clause`. A new `guards.quote` (phrases like "גם אם", "אם .. יגיד*",
"יגידו לך", "מישהו יבקש*") is added to card_readout.unless, so a bank quoting the scammer stays guarded.
code_request stays sentence-scoped. Its patterns are nouns, so "לעולם אל תמסור, לאף אחד, קוד אימות" would fire
on the bare clause (variant `code` FAILS the gate).

**Gate** (harness/proposals/b9clause-gate.md; judge 0, F1-core + remote≥55): PASS.
- cardwarn_09: 23 → 81. Every other cardwarn/cbspoof probe, the b6-card regressions and the b8 regressions are
  unchanged.
- dev-v1/v3/v4/v5, slice-known-outgoing, holdout-v2/-blind: recall, FP@50 and TTD are all identical. The only
  changed L0 peak in the whole corpus is cardwarn_09.
- Merchant orders: 2/6 outgoing cross 50 before and after.

## Install (shield-app; tests only, no version bump)

```
git apply harness/proposals/b9clause-patch/engine-b9.diff        # Rules.kt + ShieldEngine.kt, against a5a72b0
git show <this commit>:harness/proposals/rules-phone-b9clause.json > app/src/main/assets/shield/rules.json
cp harness/proposals/b9clause-patch/ShieldEngineB9ClauseTest.kt app/src/test/java/com/fire17/livecalltx/
./gradlew testDebugUnitTest --tests '*ShieldEngineB9ClauseTest*' --tests '*ShieldEngine*' --tests '*Fusion*'
```

`peek()` needs no change: clauses are computed per turn from the turn text and hold no state.
The Kotlin has NOT been compiled here (no JDK on this Mac). The numbers come from the Python port
(harness/tests/test_phone_l0_b9clause.py).
