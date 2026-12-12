"""b11 offline probe (shield-app): does a mid-response item delete/create stall an rt21 response?

ONE realtime session at a time, sequential, against srv2 (SHIELD_RT_HOST env, key read in place by
shieldlab.keyfile). Prints labels and numbers only: never the key, the host, or model text.

Scenarios (each = fresh session, context item, 2 turn items, then one forced `report` response):
  base     : response.create, then nothing until response.done                  (control)
  delA     : response.create, +D ms: DELETE the last turn item (the one the response was asked about)
  delA_new : as delA, then CREATE a replacement turn item (the phone's live-item replacement)
  newB     : response.create, +D ms: CREATE a new turn item only (no delete)
  raceB    : CREATE a turn item and response.create back-to-back, no wait for conversation.item.added
For each run: did response.done arrive (and its status), any error code, ms to done, server event types seen,
and the longest silence between server events while the response was outstanding.

Usage (from repo/harness, shield-research's HOLD-guarded runner only; never while the owner is calling on the key):
    SHIELD_RT_HOST=<env only> uv run python research/probes/b11_midresponse_probe.py [reps] [delay_ms]
Output: one JSON line per session with labels and numbers only. The host is never printed (default_url reads env);
the key is read in place by shieldlab.keyfile and never printed. Model text is never printed.
"""
from __future__ import annotations

import asyncio
import json
import sys
import time
from collections import Counter

from websockets.asyncio.client import connect

sys.path.insert(0, ".")   # run from repo/harness
from shieldlab.keyfile import auth_headers, load_key  # noqa: E402
from shieldlab.judges.base import load_judge_spec, turn_line, context_line  # noqa: E402
from shieldlab.judges.realtime import default_url, response_create, session_update, text_item  # noqa: E402

HANG_S = 20.0
TURNS = [("caller", "שלום, מדברים ממחלקת הביטחון של הבנק, זיהינו פעילות חשודה בחשבון שלך."),
         ("user", "כן, מה קרה?")]
LIVE_A = ("caller", "אני צריך שתקריא לי")
LIVE_B = ("caller", "אני צריך שתקריא לי את הקוד שקיבלת עכשיו בהודעה")


async def recv_until(ws, deadline, want):
    while True:
        left = deadline - time.monotonic()
        if left <= 0:
            return None
        try:
            raw = await asyncio.wait_for(ws.recv(), timeout=left)
        except asyncio.TimeoutError:
            return None
        ev = json.loads(raw)
        if ev.get("type") in want:
            return ev
        if ev.get("type") == "error":
            return ev


async def one(spec, key, scenario: str, delay_ms: int) -> dict:
    out = {"scenario": scenario, "delay_ms": delay_ms}
    async with connect(default_url(), additional_headers=auth_headers(key), open_timeout=15, max_size=4 << 20) as ws:
        await ws.send(json.dumps(session_update(spec)))
        if not await recv_until(ws, time.monotonic() + 15, {"session.updated"}):
            return {**out, "result": "NO_SESSION"}
        ctx = text_item(context_line(spec, {"direction": "incoming", "known_contact": False, "number_kind": "mobile"}), "pctx")
        ctx["previous_item_id"] = "root"
        await ws.send(json.dumps(ctx))
        for i, (sp, t) in enumerate(TURNS):
            await ws.send(json.dumps(text_item(turn_line(spec, sp, t), f"pt{i}")))
        if scenario != "raceB":   # let the creates land (the lab's sequential baseline)
            await asyncio.sleep(0.5)
        await ws.send(json.dumps(text_item(turn_line(spec, *LIVE_A), "plive1")))
        if scenario != "raceB":
            await asyncio.sleep(0.3)
        rc = response_create(spec, "report")
        rc["event_id"] = "probe_resp"
        t0 = time.monotonic()
        await ws.send(json.dumps(rc))

        types = Counter(); last = t0; max_gap = 0.0; mutated = False
        status = None; err = None; done_ms = None
        while True:
            now = time.monotonic()
            if not mutated and scenario in ("delA", "delA_new", "newB") and (now - t0) * 1000 >= delay_ms:
                mutated = True
                if scenario in ("delA", "delA_new"):
                    await ws.send(json.dumps({"type": "conversation.item.delete", "item_id": "plive1"}))
                if scenario in ("delA_new", "newB"):
                    await ws.send(json.dumps(text_item(turn_line(spec, *LIVE_B), "plive2")))
            if now - t0 > HANG_S:
                break
            wait = 0.05 if not mutated and scenario in ("delA", "delA_new", "newB") else (t0 + HANG_S - now)
            try:
                raw = await asyncio.wait_for(ws.recv(), timeout=max(0.01, wait))
            except asyncio.TimeoutError:
                continue
            ev = json.loads(raw)
            t = ev.get("type", "?")
            n = time.monotonic(); max_gap = max(max_gap, n - last); last = n
            types[t] += 1
            if t == "error":
                e = ev.get("error") or {}
                err = f"{e.get('code') or e.get('type')}|ev={e.get('event_id') or '-'}"
            if t == "response.done":
                status = (ev.get("response") or {}).get("status")
                done_ms = round((n - t0) * 1000)
                break
        out.update(result="DONE" if done_ms is not None else "HANG", status=status, done_ms=done_ms, error=err,
                   max_gap_ms=round(max_gap * 1000), events=dict(types))
    return out


async def main():
    reps = int(sys.argv[1]) if len(sys.argv) > 1 else 3
    delay = int(sys.argv[2]) if len(sys.argv) > 2 else 300
    spec = load_judge_spec()
    key = load_key(required=True)
    for rep in range(reps):
        for sc in ("base", "delA", "delA_new", "newB", "raceB"):
            r = await one(spec, key, sc, delay)
            print(json.dumps({"rep": rep, **r}, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    asyncio.run(main())
