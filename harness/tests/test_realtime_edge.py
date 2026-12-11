"""Edge cases of the rt21 judge against the local fake realtime server (offline only, never a real host)."""
import asyncio
import json

import pytest

from shieldlab import run as runmod
from shieldlab.corpus import Call
from shieldlab.fakews import FakeRealtime, fn_call, resp_done
from shieldlab.judges.realtime import JudgeError, RealtimeJudge
from shieldlab.keyfile import Secret
from shieldlab.run import run_call, run_set

META = {"direction": "incoming", "known_contact": False, "number_kind": "mobile"}
REPORT = {"score": 30, "level": "suspicious", "category": "bank", "signals": ["x"], "asked": [], "given": [], "now": ""}


def arun(coro):
    return asyncio.run(coro)


def created():
    return {"type": "response.created", "response": {"id": "resp_x"}}


def rep(score, **kw):
    return fn_call("report", {**REPORT, "score": score, **kw})


async def one_turn(srv, timeout=5, **jk):
    s = await RealtimeJudge(url=srv.url, timeout=timeout, **jk).open(META)
    try:
        return await s.observe("caller", "שלום, מדברים מהבנק"), s
    finally:
        await s.close()


def mk_call(cid, n, tag="", label="scam"):
    return Call(id=cid, label=label, category="bank", title=cid, meta=META, onset=0, peak="danger",
                turns=[{"speaker": "caller" if i % 2 == 0 else "user", "text": f"{tag} turn {i}"} for i in range(n)])


# ---------------------------------------------------------------- reply shapes


def test_stray_text_alongside_forced_call_is_counted_and_report_parsed():
    def script(tool, n, lines):
        if n == 1:
            return [created(), {"type": "response.output_text.done", "text": "שלום!"}, rep(62), resp_done()]
        return [created(), rep(20), resp_done()]

    async def go():
        async with FakeRealtime(script=script) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=5).open(META)
            r1 = await s.observe("caller", "a")
            r2 = await s.observe("caller", "b")
            await s.close()
            return s, r1, r2
    s, r1, r2 = arun(go())
    assert (r1.score, r1.level, r1.error) == (62, "danger", None)
    assert "_stray_text" in r1.signals and "x" in r1.signals
    assert s.stray_text == 1
    assert "_stray_text" not in r2.signals          # flag belongs to the turn that talked, not to every later turn


def test_function_call_with_wrong_name_is_ignored():
    async def go():
        async with FakeRealtime(script=lambda t, n, l: [created(), fn_call("hack", REPORT), resp_done()]) as srv:
            r, _ = await one_turn(srv)
            return r
    r = arun(go())
    assert (r.error, r.score, r.level) == ("RT_NO_REPORT", 0, "safe")


def test_response_done_without_any_call():
    async def go():
        async with FakeRealtime(script=lambda t, n, l: [created(), resp_done()]) as srv:
            r, _ = await one_turn(srv)
            outs = [e for e in srv.events if e["type"] == "conversation.item.create"
                    and e["item"]["type"] == "function_call_output"]
            return r, outs
    r, outs = arun(go())
    assert r.error == "RT_NO_REPORT" and outs == []   # nothing to acknowledge


@pytest.mark.parametrize("raw", ["not json {", "", "[1, 2]", "null", "\"a string\"", "42"])
def test_malformed_or_non_object_arguments_are_bad_args(raw):
    async def go():
        async with FakeRealtime(script=lambda t, n, l: [created(), fn_call("report", raw), resp_done()]) as srv:
            r, _ = await one_turn(srv)
            return r
    r = arun(go())
    assert (r.error, r.score, r.level) == ("RT_BAD_ARGS", 0, "safe")


@pytest.mark.parametrize("args,score,level,mismatch", [
    ({"score": 150, "level": "safe"}, 100, "stop", True),
    ({"score": -20, "level": "safe"}, 0, "safe", False),
    ({"score": "73.6", "level": "danger"}, 74, "danger", False),
    ({"score": 49, "level": "danger"}, 49, "suspicious", True),
    ({"score": "high", "level": "stop"}, 0, "safe", True),
])
def test_score_clamp_and_level_rederived(args, score, level, mismatch):
    async def go():
        async with FakeRealtime(script=lambda t, n, l: [created(), fn_call("report", args), resp_done()]) as srv:
            r, _ = await one_turn(srv)
            return r
    r = arun(go())
    assert (r.score, r.level, r.level_mismatch, r.error) == (score, level, mismatch, None)


def test_summarize_with_non_object_arguments_returns_none():
    async def go():
        async with FakeRealtime(script=lambda t, n, l: [created(), fn_call(t, "[1]"), resp_done()]) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=5).open(META)
            d = await s.summarize()
            await s.close()
            return d, s.summary
    assert arun(go()) == (None, None)


# ---------------------------------------------------------------- errors


def test_error_event_mid_response_label_has_no_secret():
    key = "sk-fake-SECRET-value-9"

    def script(tool, n, lines):
        return [created(), {"type": "error", "error": {"type": "invalid_request_error", "code": "invalid-api.key",
                                                       "message": f"bad key {key}", "param": key}}]

    async def go():
        async with FakeRealtime(script=script) as srv:
            s = await RealtimeJudge(key=Secret(key), url=srv.url, timeout=1).open(META)
            with pytest.raises(JudgeError) as ei:
                await s.observe("caller", "x")
            await s.close()
            return ei.value
    e = arun(go())
    assert e.label == "RT_INVALID_API_KEY"
    assert key not in e.label and key not in str(e) and key not in repr(e) and "SECRET" not in str(e.args)


def test_error_label_sanitised_and_bounded():
    from shieldlab.judges.realtime import error_label
    assert error_label({"error": {"code": "rate-limit.exceeded"}}) == "RT_RATE_LIMIT_EXCEEDED"
    assert error_label({"error": {"type": "server_error"}}) == "RT_SERVER_ERROR"
    assert error_label({}) == "RT_ERROR"
    lab = error_label({"error": {"code": "x" * 500 + "sk-secret"}})
    assert len(lab) <= 31 and "secret" not in lab


def test_error_during_handshake_fails_open():
    async def go():
        async with FakeRealtime(silent_handshake=True, script=None) as srv:
            pass
        # error instead of session.updated: emulate with a scripted server that rejects session.update
        from websockets.asyncio.server import serve

        async def h(ws):
            async for _ in ws:
                await ws.send(json.dumps({"type": "error", "error": {"code": "invalid_value", "message": "m"}}))
        async with serve(h, "127.0.0.1", 0) as server:
            port = server.sockets[0].getsockname()[1]
            with pytest.raises(JudgeError) as ei:
                await RealtimeJudge(url=f"ws://127.0.0.1:{port}/v1/realtime?model=m", timeout=2).open(META)
            return ei.value.label
    assert arun(go()) == "RT_INVALID_VALUE"


def test_late_reply_after_error_does_not_shift_the_next_turn():
    """The response that errored still completes on the wire; its leftovers must not become the next turn's report."""
    def script(tool, n, lines):
        if n == 1:
            return [created(), {"type": "error", "error": {"code": "server_error"}}, rep(11), resp_done()]
        return [created(), rep(22 if n == 2 else 33), resp_done()]

    async def go():
        async with FakeRealtime(script=script) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=2).open(META)
            with pytest.raises(JudgeError):
                await s.observe("caller", "a")
            r2 = await s.observe("caller", "b")
            r3 = await s.observe("caller", "c")
            await s.close()
            return r2.score, r3.score
    assert arun(go()) == (22, 33)


def test_late_reply_after_timeout_does_not_shift_the_next_turn():
    def script(tool, n, lines):
        if n == 1:
            return [created(), ("sleep", 0.6), rep(11), resp_done()]
        return [created(), rep(22 if n == 2 else 33), resp_done()]

    async def go():
        async with FakeRealtime(script=script) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=0.4).open(META)
            with pytest.raises(JudgeError) as ei:
                await s.observe("caller", "a")
            r2 = await s.observe("caller", "b")
            r3 = await s.observe("caller", "c")
            await s.close()
            return ei.value.label, r2.score, r3.score, s.usage["responses"]
    label, s2, s3, nresp = arun(go())
    assert (label, s2, s3) == ("RT_TIMEOUT", 22, 33)
    assert nresp == 3                                  # the late response is still accounted for


# ---------------------------------------------------------------- connection loss


def test_connection_closed_mid_response_label():
    async def go():
        out = {}
        for name, step in (("code", ("close", 1011)), ("abort", "abort")):
            async with FakeRealtime(script=lambda t, n, l, step=step: [created(), step]) as srv:
                s = await RealtimeJudge(url=srv.url, timeout=2).open(META)
                with pytest.raises(JudgeError) as ei:
                    await s.observe("caller", "x")
                await s.close()
                out[name] = ei.value.label
        return out
    out = arun(go())
    assert out["code"] == "RT_CLOSED_1011"
    assert out["abort"].startswith("RT_CLOSED_")


def test_send_on_dropped_connection_is_labelled():
    """A drop between turns surfaces on the next send: it must be RT_CLOSED_*, not a raw websockets exception."""
    async def go():
        async with FakeRealtime(close_after=1) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=2).open(META)
            r1 = await s.observe("caller", "a")
            await asyncio.wait_for(s.ws.wait_closed(), 2)
            with pytest.raises(JudgeError) as ei:
                await s.observe("caller", "b")
            await s.close()
            return r1.score, ei.value.label
    score, label = arun(go())
    assert score == 10 and label.startswith("RT_CLOSED_")


def test_runner_carries_last_score_and_stops_call_on_drop():
    call = mk_call("drop1", 5)

    def script(tool, n, lines):
        if n <= 2:
            return [created(), rep(40 + 20 * n), resp_done()]   # 60, 80
        return [created(), ("close", 1011)]

    async def go():
        async with FakeRealtime(script=script) as srv:
            rows = []
            res = await run_call(RealtimeJudge(url=srv.url, timeout=2), call, 50, rows)
            return res, rows, srv
    res, rows, srv = arun(go())
    assert res.scores == [60, 80, 80, 80, 80]
    assert res.errors == ["t2:RT_CLOSED_1011"]
    assert len([e for e in srv.events if e["type"] == "response.create"]) == 3   # turns 3..4 never sent
    assert [r["turn"] for r in rows] == [0, 1]
    assert res.detected


def test_runner_carries_score_on_soft_error_and_continues():
    call = mk_call("soft1", 3)

    def script(tool, n, lines):
        if n == 2:
            return [created(), fn_call("report", "{oops"), resp_done()]
        return [created(), rep(30 * n), resp_done()]           # 30, -, 90

    async def go():
        async with FakeRealtime(script=script) as srv:
            return await run_call(RealtimeJudge(url=srv.url, timeout=2), call, 50)
    res = arun(go())
    assert res.scores == [30, 30, 90] and res.errors == ["t1:RT_BAD_ARGS"]


def test_session_updated_never_arrives_is_open_timeout():
    async def go():
        async with FakeRealtime(silent_handshake=True) as srv:
            with pytest.raises(JudgeError) as ei:
                await RealtimeJudge(url=srv.url, timeout=0.3).open(META)
            res = await run_call(RealtimeJudge(url=srv.url, timeout=0.3), mk_call("hs", 2), 50)
            return ei.value.label, res
    label, res = arun(go())
    assert label == "RT_TIMEOUT"
    assert res.errors == ["open:RT_TIMEOUT"] and res.scores == [0, 0]


@pytest.mark.parametrize("status", [401, 403])
def test_http_rejection_on_connect(status):
    async def go():
        async with FakeRealtime(http_status=status) as srv:
            with pytest.raises(JudgeError) as ei:
                await RealtimeJudge(key=Secret("sk-fake-1"), url=srv.url, timeout=2).open(META)
            return ei.value.label, srv
    label, srv = arun(go())
    assert label == f"RT_HTTP_{status}"
    assert srv.events == []                              # nothing sent past a refused upgrade


# ---------------------------------------------------------------- accounting / window


def test_usage_accumulates_from_response_done():
    usage = {"input_tokens": 120, "output_tokens": 9, "input_token_details": {"cached_tokens": 64}}

    async def go():
        async with FakeRealtime(usage=usage) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=5).open(META)
            for t in ("a", "b", "c"):
                await s.observe("caller", t)
            await s.summarize()
            await s.close()
            return s.usage
    assert arun(go()) == {"responses": 4, "input_tokens": 480, "output_tokens": 36, "cached_tokens": 256}


def test_usage_missing_or_null_fields_count_zero():
    async def go():
        async with FakeRealtime(script=lambda t, n, l: [created(), rep(5), resp_done(
                {"input_tokens": None, "input_token_details": None})]) as srv:
            _, s = await one_turn(srv)
            return s.usage
    assert arun(go()) == {"responses": 1, "input_tokens": 0, "output_tokens": 0, "cached_tokens": 0}


def test_runner_folds_session_usage_into_global():
    before = dict(runmod.USAGE)

    async def go():
        async with FakeRealtime(usage={"input_tokens": 10, "output_tokens": 2}) as srv:
            return await run_call(RealtimeJudge(url=srv.url, timeout=5), mk_call("u1", 3), 50)
    arun(go())
    assert runmod.USAGE["sessions"] - before["sessions"] == 1
    assert runmod.USAGE["responses"] - before["responses"] == 3
    assert runmod.USAGE["input_tokens"] - before["input_tokens"] == 30


def test_window_2_trim_summary_reinsert_and_previous_summary_deleted():
    summaries = iter(["סיכום א", "סיכום ב"])

    def script(tool, n, lines):
        if tool == "summarize":
            return [created(), fn_call("summarize", {"summary": next(summaries), "now": "", "asked": [],
                                                     "given": []}), resp_done()]
        return None                                       # default report

    async def go():
        async with FakeRealtime(script=script) as srv:
            s = await RealtimeJudge(url=srv.url, timeout=5, window=2).open(META)
            await s.observe("caller", "t-1")
            await s.observe("user", "t-2")
            await s.summarize()                           # summary A
            await s.observe("caller", "t-3")              # drops t1, places A
            await s.observe("user", "t-4")                # drops t2, A unchanged
            await s.summarize()                           # summary B: A already at root -> replaced NOW
            await s.observe("caller", "t-5")              # drops t3 (RealtimeJudge.kt:177 parity)
            await s.close()
            return srv, s
    srv, s = arun(go())
    ev = srv.events
    dels = [e["item_id"] for e in ev if e["type"] == "conversation.item.delete"]
    sums = [e for e in ev if e["type"] == "conversation.item.create" and e["item"].get("id", "").startswith("sum")]
    assert [x["item"]["content"][0]["text"] for x in sums] == ["[סיכום עד כה]: סיכום א", "[סיכום עד כה]: סיכום ב"]
    first_sum, second_sum = sums[0]["item"]["id"], sums[1]["item"]["id"]
    assert dels == ["t1", "t2", first_sum, "t3"]           # phone order: summary swap at summarize, then trim
    assert ev.index(next(e for e in ev if e.get("item_id") == first_sum)) < ev.index(sums[1])
    assert all(x.get("previous_item_id") == "root" for x in sums)
    assert s.items == ["t4", "t5"] and s.summary_id == second_sum
    # what the model sees at the last report: a re-placed summary goes to root, i.e. AHEAD of the context
    # (true previous_item_id:"root" semantics; the phone does the same after its first placement)
    view = srv.snapshots[-1][1]
    assert view == [second_sum, "ctx", "t4", "t5"]


# ---------------------------------------------------------------- protocol invariants


def _walk(o):
    if isinstance(o, dict):
        for k, v in o.items():
            yield k, v
            yield from _walk(v)
    elif isinstance(o, list):
        for v in o:
            yield from _walk(v)


def test_no_request_ever_asks_for_audio_or_turn_detection():
    async def go():
        async with FakeRealtime(usage={"input_tokens": 1}) as srv:
            j = RealtimeJudge(url=srv.url, timeout=5, window=2, reasoning="low", nudge="דווח")
            s = await j.open(META)
            for i in range(4):
                await s.observe("caller" if i % 2 == 0 else "user", f"t{i}")
                if i == 1:
                    await s.summarize()
            await s.close()
            return srv.events
    events = arun(go())
    seen_mod = seen_td = 0
    for ev in events:
        for k, v in _walk(ev):
            if k in ("output_modalities", "modalities"):
                seen_mod += 1
                assert v == ["text"], ev
            if k == "turn_detection":
                seen_td += 1
                assert v is None, ev
        assert ev["type"] != "input_audio_buffer.append"
    assert seen_mod >= 1 + 5 and seen_td == 1              # session.update + every response.create


def test_bearer_header_only_with_secret_and_never_in_payloads():
    key = "sk-fake-abcdef-777"

    async def go():
        async with FakeRealtime() as srv:
            for k in (None, Secret(key)):
                j = RealtimeJudge(key=k, url=srv.url, timeout=5)
                s = await j.open(META)
                await s.observe("caller", "x")
                await s.close()
            return srv, j
    srv, j = arun(go())
    assert srv.auth_headers == [None, f"Bearer {key}"]
    assert key not in json.dumps(srv.events, ensure_ascii=False)
    assert key not in repr(j) and key not in json.dumps(j.config())
    with pytest.raises(TypeError):
        RealtimeJudge(key=key, url=srv.url)


def test_parallel_calls_keep_their_own_item_streams():
    calls = [mk_call("A", 6, "AAA"), mk_call("B", 4, "BBB", label="benign"), mk_call("C", 5, "CCC")]

    def scorer(lines):
        tags = {ln.split(": ", 1)[1].split()[0] for ln in lines}
        return {"score": 10 * len(lines), "level": "safe", "category": "|".join(sorted(tags)), "signals": [],
                "asked": [], "given": [], "now": ""}

    async def go():
        async with FakeRealtime(scorer=scorer, delay_s=0.02) as srv:
            rows = []
            res = await run_set(RealtimeJudge(url=srv.url, timeout=5), calls, 50, concurrency=3, per_turn=rows)
            return srv, res, rows
    srv, res, rows = arun(go())
    assert len(srv.conns) == 3
    for conn in srv.conns:
        texts = [e["item"]["content"][0]["text"] for e in conn
                 if e["type"] == "conversation.item.create" and e["item"]["type"] == "message"
                 and e["item"].get("id") != "ctx"]
        tags = {t.split(": ", 1)[1].split()[0] for t in texts}
        assert len(tags) == 1, tags                         # one call per connection, nothing crossed over
    by_id = {r.id: r for r in res}
    for c in calls:
        tag = c.turns[0]["text"].split()[0]
        mine = [r for r in rows if r["id"] == c.id]
        assert [r["turn"] for r in mine] == list(range(len(c.turns)))
        assert all(r["category"] == tag for r in mine)
        assert by_id[c.id].scores == [10 * (i + 1) for i in range(len(c.turns))] and not by_id[c.id].errors
