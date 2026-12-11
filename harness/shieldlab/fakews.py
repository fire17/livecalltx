"""A local fake of the Realtime 2.1 text protocol, for tests and offline dry runs. It binds to 127.0.0.1 on a random
port (never 8787) and speaks just enough: session.update -> session.updated; conversation.item.create/delete ->
.created/.deleted; response.create (forced tool) -> function_call_arguments.done + response.done.

Its "model" is the L0 lexicon, so it scores like L0 but goes through the real wire protocol. It records every client
event and the Authorization header it saw, so tests can assert on the protocol (no audio, observer instructions, ...)."""
from __future__ import annotations

import asyncio
import itertools
import json
from typing import Callable

from websockets.asyncio.server import serve


class FakeRealtime:
    def __init__(self, scorer: Callable[[list[str]], dict] | None = None, fail_with: str | None = None,
                 stray_text: bool = False, delay_s: float = 0.0):
        self.scorer = scorer or (lambda lines: {"score": 10 * len(lines), "level": "safe", "category": "none",
                                                "signals": [], "asked": [], "given": [], "now": "ok"})
        self.fail_with, self.stray_text, self.delay_s = fail_with, stray_text, delay_s
        self.events: list[dict] = []
        self.auth_headers: list[str | None] = []
        self.paths: list[str] = []
        self._ids = itertools.count(1)
        self.server = None
        self.port = None

    @property
    def url(self):
        return f"ws://127.0.0.1:{self.port}/v1/realtime?model=gpt-realtime-2.1"

    async def __aenter__(self):
        self.server = await serve(self._handler, "127.0.0.1", 0)
        self.port = self.server.sockets[0].getsockname()[1]
        return self

    async def __aexit__(self, *a):
        self.server.close()
        await self.server.wait_closed()

    async def _handler(self, ws):
        self.auth_headers.append(ws.request.headers.get("Authorization"))
        self.paths.append(ws.request.path)
        convo: dict[str, str] = {}   # item_id -> text (insertion order = conversation order)
        async for raw in ws:
            ev = json.loads(raw)
            self.events.append(ev)
            t = ev.get("type")
            if t == "session.update":
                await ws.send(json.dumps({"type": "session.updated", "session": ev.get("session", {})}))
            elif t == "conversation.item.create":
                it = ev["item"]
                iid = it.get("id") or f"srv{next(self._ids)}"
                if it.get("type") == "message":
                    convo[iid] = "".join(c.get("text", "") for c in it.get("content", []))
                await ws.send(json.dumps({"type": "conversation.item.created", "item": {**it, "id": iid}}))
            elif t == "conversation.item.delete":
                convo.pop(ev["item_id"], None)
                await ws.send(json.dumps({"type": "conversation.item.deleted", "item_id": ev["item_id"]}))
            elif t == "response.create":
                if self.delay_s:
                    await asyncio.sleep(self.delay_s)
                if self.fail_with:
                    await ws.send(json.dumps({"type": "error", "error": {"code": self.fail_with, "message": "x"}}))
                    continue
                tool = ev["response"]["tool_choice"]["name"]
                rid, cid = f"resp{next(self._ids)}", f"call{next(self._ids)}"
                await ws.send(json.dumps({"type": "response.created", "response": {"id": rid}}))
                if self.stray_text:
                    await ws.send(json.dumps({"type": "response.output_text.done", "text": "שלום, איך אפשר לעזור?"}))
                lines = [v for k, v in convo.items() if k != "ctx"]
                args = self.scorer(lines) if tool == "report" else {"summary": f"{len(lines)} turns", "now": "",
                                                                    "asked": [], "given": []}
                await ws.send(json.dumps({"type": "response.function_call_arguments.done", "name": tool,
                                          "call_id": cid, "arguments": json.dumps(args, ensure_ascii=False)}))
                await ws.send(json.dumps({"type": "response.done", "response": {"id": rid, "status": "completed"}}))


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
