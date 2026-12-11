"""Plumbing self-test (no network, no cost). Starts shield-lab's FakeRealtime (L0 lexicon scorer over the real wire) and
drives research/run.py at it via SHIELD_RT_URL: full dev set at conc 4, then a resume re-run that must do 0 calls.
Asserts the wire matches JudgeProtocol.kt: text-only session, no VAD, tools [report, summarize] with tool_choice auto,
a [פרטי השיחה] context item, one input_text item per turn, response.create forcing `report` with
base+report_instructions, and a function_call_output acked for every report.

  uv run python research/selftest.py
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
from pathlib import Path

H = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(H))
from shieldlab.fakews import FakeRealtime, l0_scorer  # noqa: E402

CFG = H / "research/candidates/c00_baseline.json"
TAG = "_selftest"


async def runner(env, *extra):
    p = await asyncio.create_subprocess_exec(sys.executable, str(H / "research/run.py"), "--config", str(CFG),
                                             "--set", "dev", "--conc", "4", "--tag", TAG, "--stub", *extra,
                                             cwd=H, env=env, stdout=asyncio.subprocess.PIPE,
                                             stderr=asyncio.subprocess.STDOUT)
    out = (await p.communicate())[0].decode()
    return p.returncode, out


async def main():
    out_file = H / "research/runs" / f"{TAG}.jsonl"
    out_file.unlink(missing_ok=True)
    spec = json.loads(CFG.read_text())
    try:
        scorer = l0_scorer()
    except Exception as e:  # fall back to the default turn-count scorer
        print(f"(l0_scorer unavailable: {e}; using default scorer)")
        scorer = None
    async with FakeRealtime(scorer=scorer, delay_s=0.02) as fake:
        env = {**os.environ, "SHIELD_RT_URL": fake.url}
        env.pop("SHIELD_RT_HOST", None)
        rc, out = await runner(env)
        (H / "research/runs/_selftest.log").write_text(out)
        print(out[-1500:])
        N = len(list((H / "corpus").glob("*.json")))
        assert rc == 0, f"runner rc={rc}"
        rows = [json.loads(x) for x in out_file.read_text().splitlines()]
        assert len(rows) == N and all(r["reports"] and not r.get("error") for r in rows), "missing/errored rows"
        for r in rows:
            assert len(r["reports"]) == len(json.loads((H / f"corpus/{r['id']}.json").read_text())["turns"]) \
                if (H / f"corpus/{r['id']}.json").exists() else True
        # wire assertions
        ev = fake.events
        su = [e for e in ev if e["type"] == "session.update"]
        assert len(su) == N, f"session.update count {len(su)}"
        s = su[0]["session"]
        assert s["output_modalities"] == ["text"], s.get("output_modalities")
        assert s["audio"]["input"]["turn_detection"] is None
        assert [t["name"] for t in s["tools"]] == ["report", "summarize"] and s["tool_choice"] == "auto"
        assert s["instructions"] == spec["instructions"]
        items = [e["item"] for e in ev if e["type"] == "conversation.item.create"]
        msgs = [i for i in items if i.get("type") == "message"]
        outs = [i for i in items if i.get("type") == "function_call_output"]
        ctx = [m for m in msgs if m["content"][0]["text"].startswith("[פרטי השיחה]")]
        assert len(ctx) == N, f"ctx items {len(ctx)}"
        assert all(m["role"] == "user" and m["content"][0]["type"] == "input_text" for m in msgs)
        rc_ = [e for e in ev if e["type"] == "response.create"]
        assert all(e["response"]["tool_choice"] == {"type": "function", "name": "report"} for e in rc_)
        assert all(e["response"]["instructions"] == spec["instructions"] + "\n\n" + spec["report_instructions"]
                   for e in rc_)
        assert len(outs) == len(rc_), f"acks {len(outs)} != reports {len(rc_)}"
        assert all(h is None for h in fake.auth_headers), "stub run must not send a key"
        n_turns = sum(len(r["reports"]) for r in rows)
        assert len(rc_) == n_turns, f"reports {len(rc_)} != turns {n_turns}"
        print(f"wire OK: {N} sessions, {len(msgs)} items, {len(rc_)} forced reports, {len(outs)} acks, keyless")
        # resume: nothing left to do
        before = len(fake.events)
        rc, out = await runner(env)
        assert rc == 0 and f"{N} done (resumed), 0 to run" in out, out[-600:]
        assert len(fake.events) == before, "resume re-ran calls"
        print(f"resume OK: {N} done, 0 re-run")
    out_file.unlink(missing_ok=True)
    (H / "research/runs" / f"{TAG}.metrics.json").unlink(missing_ok=True)
    print("SELFTEST PASS")


if __name__ == "__main__":
    asyncio.run(main())
