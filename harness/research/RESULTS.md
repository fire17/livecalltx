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
