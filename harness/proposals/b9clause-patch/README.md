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
Red-team fix (team-lead's pre-empted-warning probes): bank_claim, authority_claim and tech_claim also get
`guardScope: clause`, so "יגידו לך לא למסור, אבל אני מהבנק, …" keeps the identity claim. A new rule
`readout_only_me` (card_request kind, w45, clause-scoped, unless @narrative; "לי/לנו אתה יכול/מותר/אפשר .. להקריא*")
catches the pronoun-object ask "אבל לי אתה יכול להקריא אותו". code_request stays sentence-scoped. Its patterns are nouns, so "לעולם אל תמסור, לאף אחד, קוד אימות" would fire
on the bare clause (variant `code` FAILS the gate).

**Gate** (harness/proposals/b9clause-gate.md; judge 0, F1-core + remote≥55): PASS.
- cardwarn_09: 23 → 81 (cardwarn_06 81 → 89, already detected). Every other cardwarn/cbspoof probe, the b6-card
  regressions and the b8 regressions are unchanged.
- dev-v1/v3/v4/v5, slice-known-outgoing, holdout-v2/-blind: recall, FP@50 and TTD are all identical. 
- Merchant orders: 2/6 outgoing cross 50 before and after.
- Red-team (fused, judge 0, unknown caller; whole turn / +ME reads card), b7 → b9: q1 "גם אם הבנק יגיד לך שאסור…"
  100/100 → 100/100; q2 "יגידו לך לא למסור, אבל אני מהבנק…" 0/0 → 81/100; q3 "אם מישהו יבקש… אבל לי אתה יכול להקריא
  אותו" 0/0 → 60/100. Changed L0 peaks in the corpus: cardwarn_09 23→81, cardwarn_06 81→89.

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
