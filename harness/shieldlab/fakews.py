"""A local fake of the Realtime 2.1 text protocol, for tests and offline dry runs. It binds to 127.0.0.1 on a random
port (never 8787) and speaks just enough: session.update -> session.updated; conversation.item.create/delete ->
.created/.deleted; response.create (forced tool) -> function_call_arguments.done + response.done.

Its "model" is the L0 lexicon, so it scores like L0 but goes through the real wire protocol. It records every client
event and the Authorization header it saw, so tests can assert on the protocol (no audio, observer instructions, ...).

Edge-case knobs (all off by default, so the plain fake behaves exactly as before):
- script(tool, n, lines) -> list | None: replaces the reply to the n-th response.create on a connection (1-based).
  Each step is an event dict (sent as JSON), "close" / ("close", code) (clean close), "abort" (drop the TCP
  transport, no close frame) or ("sleep", seconds). Returning None keeps the default reply for that response.
- close_after: close the connection cleanly right after the n-th default response.done (a drop between turns).
- http_status: refuse the WebSocket upgrade with this HTTP status (e.g. 401/403).
- silent_handshake: never answer session.update (session.updated never arrives).
- usage: a usage dict attached to every default response.done (response.usage).
`conns` holds one event list per connection (for cross-session isolation checks)."""
from __future__ import annotations

import asyncio
import itertools
import json
from typing import Callable

from websockets.asyncio.server import serve


class FakeRealtime:
    def __init__(self, scorer: Callable[[list[str]], dict] | None = None, fail_with: str | None = None,
                 stray_text: bool = False, delay_s: float = 0.0,
                 script: Callable[[str, int, list[str]], list | None] | None = None, close_after: int | None = None,
                 http_status: int | None = None, silent_handshake: bool = False, usage: dict | None = None):
        self.scorer = scorer or (lambda lines: {"score": 10 * len(lines), "level": "safe", "category": "none",
                                                "signals": [], "asked": [], "given": [], "now": "ok"})
        self.fail_with, self.stray_text, self.delay_s = fail_with, stray_text, delay_s
        self.script, self.close_after, self.http_status = script, close_after, http_status
        self.silent_handshake, self.usage = silent_handshake, usage
        self.events: list[dict] = []
        self.snapshots: list[tuple[str, list[str]]] = []   # (tool, ordered item ids) per response.create
        self.conns: list[list[dict]] = []
        self.auth_headers: list[str | None] = []
        self.paths: list[str] = []
        self._ids = itertools.count(1)
        self.server = None
        self.port = None

    @property
    def url(self):
        return f"ws://127.0.0.1:{self.port}/v1/realtime?model=gpt-realtime-2.1"

    async def __aenter__(self):
        self.server = await serve(self._handler, "127.0.0.1", 0, process_request=self._process_request)
        self.port = self.server.sockets[0].getsockname()[1]
        return self

    async def __aexit__(self, *a):
        self.server.close()
        await self.server.wait_closed()

    def _process_request(self, ws, request):
        if self.http_status:
            self.auth_headers.append(request.headers.get("Authorization"))
            self.paths.append(request.path)
            return ws.respond(self.http_status, "refused by fake\n")
        return None

    async def _play(self, ws, steps) -> bool:
        """Send scripted steps; True when the connection was closed/dropped by the script."""
        for st in steps:
            if st == "abort":
                ws.transport.abort()
                return True
            if st == "close" or (isinstance(st, tuple) and st[0] == "close"):
                await ws.close(code=st[1] if isinstance(st, tuple) else 1000)
                return True
            if isinstance(st, tuple) and st[0] == "sleep":
                await asyncio.sleep(st[1])
                continue
            await ws.send(json.dumps(st, ensure_ascii=False))
        return False

    async def _handler(self, ws):
        self.auth_headers.append(ws.request.headers.get("Authorization"))
        self.paths.append(ws.request.path)
        mine: list[dict] = []
        self.conns.append(mine)
        convo: dict[str, str] = {}   # item_id -> text
        order: list[str] = []        # conversation order (honours previous_item_id: "root" | <id>)
        n_resp = 0

        def lines():
            return [convo[k] for k in order if k != "ctx" and k in convo]
        async for raw in ws:
            ev = json.loads(raw)
            self.events.append(ev)
            mine.append(ev)
            t = ev.get("type")
            if t == "session.update":
                if self.silent_handshake:
                    continue
                await ws.send(json.dumps({"type": "session.updated", "session": ev.get("session", {})}))
            elif t == "conversation.item.create":
                it = ev["item"]
                iid = it.get("id") or f"srv{next(self._ids)}"
                if it.get("type") == "message":
                    convo[iid] = "".join(c.get("text", "") for c in it.get("content", []))
                    prev = ev.get("previous_item_id")
                    if prev == "root":
                        order.insert(0, iid)
                    elif prev in order:
                        order.insert(order.index(prev) + 1, iid)
                    else:
                        order.append(iid)
                await ws.send(json.dumps({"type": "conversation.item.created", "item": {**it, "id": iid}}))
            elif t == "conversation.item.delete":
                convo.pop(ev["item_id"], None)
                if ev["item_id"] in order:
                    order.remove(ev["item_id"])
                await ws.send(json.dumps({"type": "conversation.item.deleted", "item_id": ev["item_id"]}))
            elif t == "response.create":
                if self.delay_s:
                    await asyncio.sleep(self.delay_s)
                if self.fail_with:
                    await ws.send(json.dumps({"type": "error", "error": {"code": self.fail_with, "message": "x"}}))
                    continue
                tool = ev["response"]["tool_choice"]["name"]
                n_resp += 1
                self.snapshots.append((tool, list(order)))   # what the model "sees" at this response
                if self.script:
                    steps = self.script(tool, n_resp, lines())
                    if steps is not None:
                        if await self._play(ws, steps):
                            return
                        continue
                rid, cid = f"resp{next(self._ids)}", f"call{next(self._ids)}"
                await ws.send(json.dumps({"type": "response.created", "response": {"id": rid}}))
                if self.stray_text:
                    await ws.send(json.dumps({"type": "response.output_text.done", "text": "שלום, איך אפשר לעזור?"}))
                ls = lines()
                args = self.scorer(ls) if tool == "report" else {"summary": f"{len(ls)} turns", "now": "",
                                                                 "asked": [], "given": []}
                await ws.send(json.dumps({"type": "response.function_call_arguments.done", "name": tool,
                                          "call_id": cid, "arguments": json.dumps(args, ensure_ascii=False)}))
                done = {"id": rid, "status": "completed"}
                if self.usage is not None:
                    done["usage"] = self.usage
                await ws.send(json.dumps({"type": "response.done", "response": done}))
                if self.close_after and n_resp >= self.close_after:
                    await ws.close()
                    return


def fn_call(name: str, arguments, call_id: str = "call_x") -> dict:
    """A scripted response.function_call_arguments.done (dict arguments are JSON-encoded; strings sent as-is)."""
    args = arguments if isinstance(arguments, str) else json.dumps(arguments, ensure_ascii=False)
    return {"type": "response.function_call_arguments.done", "name": name, "call_id": call_id, "arguments": args}


def resp_done(usage: dict | None = None, status: str = "completed") -> dict:
    r: dict = {"id": "resp_x", "status": status}
    if usage is not None:
        r["usage"] = usage
    return {"type": "response.done", "response": r}


def l0_scorer():
    """Score like L0 over the visible conversation lines (labels mapped back to speakers)."""
    from .judges.base import load_judge_spec
    from .judges.l0 import L0Judge
    spec = load_judge_spec()
    lab = {v: k for k, v in spec["speaker_labels"].items()}
    j = L0Judge(bands=spec["levels"])

    def score(lines):
        s = L0Session_sync(j)
        for ln in lines:
            label, _, text = ln.partition(": ")
            sp = lab.get(label)
            if sp in ("caller", "user"):
                s.feed(sp, text)
        return {"score": s.score(), "level": "safe", "category": "none", "signals": sorted(s.fired)[:8],
                "asked": [], "given": [], "now": ""}
    return score


class L0Session_sync:
    def __init__(self, j):
        self.j, self.fired = j, {}

    def feed(self, sp, text):
        for r in self.j.compiled:
            if r.id in self.fired or (r.speaker != "any" and r.speaker != sp):
                continue
            if r.requires and not (r.requires & self.fired.keys()):
                continue
            if any(x.search(text) for x in r.rx):
                self.fired[r.id] = r.weight

    def score(self):
        return int(max(0, min(100, round(sum(self.fired.values())))))
