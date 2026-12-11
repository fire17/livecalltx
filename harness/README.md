# Shield lab harness

Offline and live evaluation of the Shield fraud judges on **invented** Hebrew calls. There is no real audio and there are no real transcripts.

```
cd harness
uv run --group dev python -m pytest -q                      # 35 tests, offline (fake WS server, no network)
uv run python -m shieldlab.run --judge l0 --set dev         # L0 replay (stub lexicon until rules.json lands)
uv run python -m shieldlab.run --judge rt21 --set dev       # gpt-realtime-2.1, text-only observer session
uv run python -m shieldlab.run --judge chat --set dev       # one-shot sliding window via /v1/chat/completions
uv run python research.py --space l0 --cycles 15 --gen 4    # auto-research, offline
uv run python research.py --space prompt --judge rt21       # auto-research on prompt mutations, live
```

## Layout
- `shieldlab/judges/`: the one `Judge` interface (`open(meta)` → `observe(speaker, text)` → `Report`).
  - `l0`: the replay judge.
  - `rt21`: the Realtime judge. It mirrors `shield/JudgeProtocol.kt`: forced `report` per turn, window trim, and the summary re-inserted as an item.
  - `chat`: the one-shot sliding-window judge.
  - `oracle` / `scripted`: fakes.
- `shieldlab/run.py`: the runner (per-turn scoring, concurrency, run dirs under `runs/`).
- `shieldlab/metrics.py`: the metrics and the acceptance gate.
- `shieldlab/fakews.py`: a local fake of the realtime protocol, used by the tests.
- `research.py`: the gated auto-research loop. Accepted states are written to `proposals/` and are never applied to shield-app files.
- `l0/stub_rules.json`: the harness lexicon, used until shield-app's `assets/shield/rules.json` exists in a parseable form.
- `corpus/`: dev = `*.json`, `holdout/` is never tuned on, `generated/` holds adversarial mocks pending review.

## Keys
The judges call the Mac serve at `127.0.0.1:8787` keyless by default. If `~/.livecalltxb/apiplan-key` exists, it is sent as a Bearer header, but only when it is a regular, owner-owned file with mode 0600 or 0400. A file that exists but is unsafe is refused. The key is never printed or logged, and is never taken as an argument.

**Live status (2026-12-11):** the serve refuses keyless access.
- `/v1/realtime` answers 403 by design ("the realtime proxy takes a per-client key", APIPlan `src/api.ts:4038`).
- `/v1/chat/completions` answers 401.

Live runs need a per-client key file, and only Tami can approve minting one.

## Gate
A candidate is accepted on dev only if all of these hold:
- no new false positive;
- no lost detection;
- no call's TTD gets slower;
- error rate ≤ 5%;
- a strict improvement on something.

Holdout results are reported for the final state but are never used to accept a candidate.
