"""Round trip of the rt21 judge against the local fake realtime server (never the real APIPlan serve)."""
import asyncio
import json

import pytest

from shieldlab.corpus import load
from shieldlab.fakews import FakeRealtime, l0_scorer
from shieldlab.judges.base import load_judge_spec
from shieldlab.judges.realtime import JudgeError, RealtimeJudge
from shieldlab.keyfile import Secret
from shieldlab.metrics import aggregate
from shieldlab.run import run_set


def arun(coro):
    return asyncio.run(coro)


def test_round_trip_protocol():
    async def go():
        async with FakeRealtime() as srv:
            j = RealtimeJudge(url=srv.url, timeout=5)
            s = await j.open({"direction": "incoming", "known_contact": False, "number_kind": "mobile"})
            r1 = await s.observe("caller", "שלום, מדברים מהבנק")
            r2 = await s.observe("user", "כן?")
            await s.close()
            return srv, r1, r2
    srv, r1, r2 = arun(go())
    assert (r1.score, r2.score) == (10, 20) and r1.level == "safe" and r1.latency_ms > 0
    assert srv.auth_headers == [None]                      # keyless by default
    assert srv.paths[0].endswith("model=gpt-realtime-2.1")
    su = srv.events[0]
    assert su["type"] == "session.update"
    sess = su["session"]
    assert sess["output_modalities"] == ["text"] and "audio" not in json.dumps(sess.get("output_modalities"))
    assert sess["audio"]["input"]["turn_detection"] is None and sess["tool_choice"] == "auto"
    assert [t["name"] for t in sess["tools"]] == ["report", "summarize"]
    assert sess["instructions"] == load_judge_spec()["instructions"]
    items = [e["item"] for e in srv.events if e["type"] == "conversation.item.create" and e["item"]["type"] == "message"]
    texts = [i["content"][0]["text"] for i in items]
    assert texts[0].startswith("[פרטי השיחה]") and texts[1] == "[המתקשר]: שלום, מדברים מהבנק" and texts[2] == "[המשתמש]: כן?"
    assert all(i["role"] == "user" and i["content"][0]["type"] == "input_text" for i in items)
    rcs = [e for e in srv.events if e["type"] == "response.create"]
    assert len(rcs) == 2 and all(e["response"]["tool_choice"] == {"type": "function", "name": "report"} for e in rcs)
    assert all(e["response"]["output_modalities"] == ["text"] for e in rcs)
    outs = [e for e in srv.events if e["type"] == "conversation.item.create" and e["item"]["type"] == "function_call_output"]
    assert len(outs) == 2


def test_bearer_sent_only_when_key_present():
    async def go():
        async with FakeRealtime() as srv:
            s = await RealtimeJudge(key=Secret("sk-fake-123"), url=srv.url, timeout=5).open({})
            await s.observe("caller", "x")
            await s.close()
            return srv
    srv = arun(go())
    assert srv.auth_headers == ["Bearer sk-fake-123"]
    with pytest.raises(TypeError):
        RealtimeJudge(key="raw-string-key")


def test_window_trim_and_summary_reinsert():
    async def go():
        async with FakeRealtime() as srv:
            j = RealtimeJudge(url=srv.url, timeout=5, window=3)
            s = await j.open({})
            for i in range(3):
                await s.observe("caller", f"turn {i}")
            await s.summarize()
            await s.observe("caller", "turn 3")
            await s.close()
            return srv
    srv = arun(go())
    dels = [e["item_id"] for e in srv.events if e["type"] == "conversation.item.delete"]
    assert dels == ["t1"]
    sums = [e["item"] for e in srv.events if e["type"] == "conversation.item.create"
            and e["item"].get("id", "").startswith("sum")]
    assert sums and sums[-1]["content"][0]["text"].startswith("[סיכום עד כה]: ")
    tc = [e["response"]["tool_choice"]["name"] for e in srv.events if e["type"] == "response.create"]
    assert tc == ["report"] * 3 + ["summarize", "report"]


def test_error_and_stray_text_labels():
    async def go():
        async with FakeRealtime(fail_with="rate_limit_exceeded") as srv:
            s = await RealtimeJudge(url=srv.url, timeout=5).open({})
            with pytest.raises(JudgeError) as ei:
                await s.observe("caller", "x")
            await s.close()
        async with FakeRealtime(stray_text=True) as srv2:
            s = await RealtimeJudge(url=srv2.url, timeout=5).open({})
            r = await s.observe("caller", "x")
            await s.close()
        return ei.value.label, r
    label, r = arun(go())
    assert label == "RT_RATE_LIMIT_EXCEEDED"
    assert "_stray_text" in r.signals


def test_timeout_label():
    async def go():
        async with FakeRealtime(delay_s=2) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=0.3).open({})
            with pytest.raises(JudgeError) as ei:
                await s.observe("caller", "x")
            await s.close()
        return ei.value.label
    assert arun(go()) == "RT_TIMEOUT"


def test_connect_refused_label():
    async def go():
        j = RealtimeJudge(url="ws://127.0.0.1:9/v1/realtime?model=gpt-realtime-2.1", timeout=2)
        with pytest.raises(JudgeError) as ei:
            await j.open({})
        return ei.value.label
    assert arun(go()) == "RT_CONNECT"


def test_runner_over_fake_ws_matches_corpus():
    """Full runner over the wire with an L0-backed fake model: every call completes with zero errors."""
    calls = load("tune")[:8]

    async def go():
        async with FakeRealtime(scorer=l0_scorer()) as srv:
            return await run_set(RealtimeJudge(url=srv.url, timeout=5), calls, 50, concurrency=4)
    res = arun(go())
    m = aggregate(res)
    assert m["n_calls"] == 8 and m["n_errors"] == 0
    assert all(len(r.scores) == len(c.turns) for r, c in zip(sorted(res, key=lambda r: r.id),
                                                             sorted(calls, key=lambda c: c.id)))


def test_default_url_needs_env_host(monkeypatch):
    from shieldlab.judges.realtime import JudgeError, default_url
    monkeypatch.delenv("SHIELD_RT_HOST", raising=False)
    with pytest.raises(JudgeError):
        default_url()
    monkeypatch.setenv("SHIELD_RT_HOST", "example.invalid")
    assert default_url() == "wss://example.invalid/v1/realtime?model=gpt-realtime-2.1"
    assert "127.0.0.1:8787" not in default_url()


def test_wire_matches_judgeprotocol_kt():
    """Phone parity (app/.../shield/JudgeProtocol.kt): reasoning minimal; response.instructions = base + nudge."""
    from shieldlab.judges.realtime import response_create, session_update
    spec = load_judge_spec()
    s = session_update(spec)["session"]
    assert s["reasoning"] == {"effort": "minimal"} and s["tool_choice"] == "auto"
    assert s["output_modalities"] == ["text"] and s["audio"] == {"input": {"turn_detection": None}}
    r = response_create(spec, "report")["response"]
    assert r["instructions"] == spec["instructions"].strip() + "\n\n" + spec["report_instructions"]
    assert r["tool_choice"] == {"type": "function", "name": "report"} and r["metadata"] == {"shield": "report"}
    r2 = response_create(spec, "summarize")["response"]
    assert r2["instructions"].endswith(spec["summary_instructions"]) and r2["metadata"] == {"shield": "summarize"}
