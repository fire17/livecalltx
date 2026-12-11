"""(b) Realtime 2.1 judge ("rt21"): one TEXT-ONLY realtime session per call over srv2 APIPlan
(wss://$SHIELD_RT_HOST/v1/realtime, per-clone key). The host lives in env only; never 127.0.0.1:8787.

Mirrors the phone (shield/RealtimeJudge.kt) so the lab measures what the phone runs:
- session.update: output_modalities ["text"], turn_detection null, observer instructions, report+summarize tools,
  session tool_choice "auto" (matches the phone; every response forces its tool anyway).
- every final turn -> conversation.item.create user input_text "<label>: <text>";
- then response.create {tool_choice: {type:function,name:report}, instructions: base + "\n\n" + report_instructions,
  metadata {shield: report}} (response.instructions REPLACES the session's, exactly as JudgeProtocol.responseCreate);
- session reasoning effort "minimal" unless overridden (phone parity);
- the function call gets a tiny function_call_output (no follow-up response);
- beyond window_turns the oldest items are deleted and the latest summary is re-inserted as "[סיכום עד כה]: ...".
"""
from __future__ import annotations

import asyncio
import json
import time
from typing import Any

import websockets
from websockets.asyncio.client import connect

from ..keyfile import Secret, auth_headers
from .base import Judge, JudgeSession, Report, context_line, load_judge_spec, parse_report, turn_line

import os

DEFAULT_MODEL = "gpt-realtime-2.1"
PHONE_REASONING = "minimal"       # JudgeProtocol.sessionUpdate
MAX_INSTRUCTIONS = 24_000          # JudgeProtocol.Config.MAX_INSTRUCTIONS
MAX_TURN_CHARS, MAX_SUMMARY_CHARS = 4_000, 6_000


def default_url(model: str = DEFAULT_MODEL) -> str:
    host = os.environ.get("SHIELD_RT_HOST", "").strip()
    if not host:
        raise JudgeError("RT_NO_HOST")  # set SHIELD_RT_HOST (env only; never committed)
    return f"wss://{host}/v1/realtime?model={model}"


class JudgeError(RuntimeError):
    """Carries a fixed label only."""

    def __init__(self, label: str):
        super().__init__(label)
        self.label = label


def session_update(spec: dict, instructions: str | None = None, reasoning: str | None = None) -> dict:
    s: dict[str, Any] = {
        "type": "realtime",
        "output_modalities": ["text"],
        "instructions": base_instructions(spec, instructions),
        "audio": {"input": {"turn_detection": None}},
        "tools": [spec["report_tool"]] + ([spec["summary_tool"]] if spec.get("summary_tool") else []),
        "tool_choice": "auto",
    }
    s["reasoning"] = {"effort": reasoning or PHONE_REASONING}  # phone always sends effort "minimal"
    return {"type": "session.update", "session": s}


def text_item(line: str, item_id: str | None = None) -> dict:
    item: dict[str, Any] = {"type": "message", "role": "user", "content": [{"type": "input_text", "text": line}]}
    if item_id:
        item["id"] = item_id
    return {"type": "conversation.item.create", "item": item}


def base_instructions(spec: dict, override: str | None = None) -> str:
    return (override if override is not None else spec["instructions"]).strip()[:MAX_INSTRUCTIONS]


def response_create(spec: dict, tool: str = "report", nudge: str | None = None,
                    instructions: str | None = None) -> dict:
    """Mirror of JudgeProtocol.responseCreate: response.instructions REPLACES the session's, so it is
    base instructions + "\n\n" + nudge (report_instructions / summary_instructions), capped at 24k."""
    if nudge is None:
        nudge = spec.get("report_instructions" if tool == "report" else "summary_instructions") or ""
    instr = (base_instructions(spec, instructions) + (f"\n\n{nudge}" if nudge.strip() else ""))[:MAX_INSTRUCTIONS]
    return {"type": "response.create", "response": {
        "output_modalities": ["text"], "tool_choice": {"type": "function", "name": tool},
        "instructions": instr, "metadata": {"shield": tool}}}


def error_label(ev: dict) -> str:
    e = ev.get("error") or {}
    code = str(e.get("code") or e.get("type") or "error").upper()
    return "RT_" + "".join(c if c.isalnum() else "_" for c in code)[:28]


class RealtimeSession(JudgeSession):
    def __init__(self, ws, spec: dict, timeout: float, nudge: str | None, window: int,
                 instructions: str | None = None):
        self.ws, self.spec, self.timeout, self.nudge = ws, spec, timeout, nudge
        self.instructions = instructions
        self.window = window
        self.items: list[str] = []      # turn item ids currently in the conversation (oldest first)
        self.seq = 0
        self.summary: str | None = None
        self.summary_id: str | None = None
        self.stray_text = 0
        self.usage = {"responses": 0, "input_tokens": 0, "output_tokens": 0, "cached_tokens": 0}

    async def _send(self, ev: dict):
        await self.ws.send(json.dumps(ev, ensure_ascii=False))

    async def _recv(self, deadline: float) -> dict:
        left = deadline - time.monotonic()
        if left <= 0:
            raise JudgeError("RT_TIMEOUT")
        try:
            raw = await asyncio.wait_for(self.ws.recv(), timeout=left)
        except asyncio.TimeoutError:
            raise JudgeError("RT_TIMEOUT") from None
        except websockets.ConnectionClosed as e:
            raise JudgeError(f"RT_CLOSED_{e.rcvd.code if e.rcvd else 0}") from None
        try:
            return json.loads(raw)
        except (TypeError, ValueError):
            return {}

    async def handshake(self, meta: dict, instructions: str | None, reasoning: str | None):
        await self._send(session_update(self.spec, instructions, reasoning))
        deadline = time.monotonic() + self.timeout
        while True:
            ev = await self._recv(deadline)
            t = ev.get("type")
            if t == "session.updated":
                break
            if t == "error":
                raise JudgeError(error_label(ev))
        await self._send(text_item(context_line(self.spec, meta), "ctx"))

    async def _ask(self, tool: str, nudge: str | None) -> tuple[str | None, float]:
        t0 = time.perf_counter()
        await self._send(response_create(self.spec, tool, nudge, self.instructions))
        deadline = time.monotonic() + self.timeout
        args = call_id = None
        while True:
            ev = await self._recv(deadline)
            t = ev.get("type")
            if t == "response.function_call_arguments.done" and ev.get("name", tool) == tool:
                args, call_id = ev.get("arguments", "{}"), ev.get("call_id")
            elif t == "response.output_text.done":
                self.stray_text += 1  # the model tried to "talk": counted, never shown
            elif t == "error":
                raise JudgeError(error_label(ev))
            elif t == "response.done":
                u = (ev.get("response") or {}).get("usage") or {}
                self.usage["responses"] += 1
                self.usage["input_tokens"] += int(u.get("input_tokens") or 0)
                self.usage["output_tokens"] += int(u.get("output_tokens") or 0)
                self.usage["cached_tokens"] += int((u.get("input_token_details") or {}).get("cached_tokens") or 0)
                break
        ms = (time.perf_counter() - t0) * 1000.0
        if call_id:
            await self._send({"type": "conversation.item.create", "item": {
                "type": "function_call_output", "call_id": call_id, "output": json.dumps({"ok": True})}})
        return args, ms

    async def _trim(self):
        while len(self.items) > self.window:
            await self._send({"type": "conversation.item.delete", "item_id": self.items.pop(0)})
        if self.summary and len(self.items) >= self.window:
            if self.summary_id:
                await self._send({"type": "conversation.item.delete", "item_id": self.summary_id})
            self.summary_id = f"sum{self.seq}"
            line = f"{self.spec['speaker_labels'].get('summary', '[סיכום עד כה]')}: {self.summary.strip()[:MAX_SUMMARY_CHARS]}"
            await self._send(text_item(line, self.summary_id))

    async def observe(self, speaker: str, text: str) -> Report:
        self.seq += 1
        iid = f"t{self.seq}"
        await self._send(text_item(turn_line(self.spec, speaker, text.strip()[:MAX_TURN_CHARS]), iid))
        self.items.append(iid)
        await self._trim()
        args, ms = await self._ask("report", self.nudge)
        if args is None:
            return Report(score=0, level="safe", latency_ms=ms, error="RT_NO_REPORT")
        try:
            r = parse_report(args, self.spec["levels"])
        except (TypeError, ValueError):
            return Report(score=0, level="safe", latency_ms=ms, error="RT_BAD_ARGS")
        r.latency_ms = ms
        if self.stray_text:
            r.signals = (r.signals + ["_stray_text"])[:9]
        return r

    async def summarize(self) -> dict | None:
        args, _ = await self._ask("summarize", None)
        if not args:
            return None
        try:
            d = json.loads(args)
        except ValueError:
            return None
        self.summary = str(d.get("summary", "")).strip()[:MAX_SUMMARY_CHARS] or None
        return d

    async def close(self):
        await self.ws.close()


class RealtimeJudge(Judge):
    name = "rt21"

    def __init__(self, key: Secret | None = None, url: str | None = None, spec: dict | None = None,
                 instructions: str | None = None, nudge: str | None = None, reasoning: str | None = None,
                 timeout: float = 30.0, window: int | None = None):
        if key is not None and not isinstance(key, Secret):
            raise TypeError("key must be a keyfile.Secret or None (keyless)")
        self._key, self.url, self.timeout, self.reasoning = key, url or default_url(), timeout, reasoning
        self.spec = spec or load_judge_spec()
        self.instructions, self.nudge = instructions, nudge
        self.window = window or int(self.spec.get("window_turns", 60))

    def config(self) -> dict:
        return {"name": self.name, "url": "wss://<SHIELD_RT_HOST>/v1/realtime" if os.environ.get("SHIELD_RT_HOST", "") and
                os.environ["SHIELD_RT_HOST"] in self.url else self.url.split("?")[0], "model": self.url.split("model=")[-1],
                "reasoning": self.reasoning or PHONE_REASONING, "judge_version": self.spec.get("version"), "window": self.window,
                "keyless": self._key is None, "instructions_override": self.instructions is not None,
                "nudge_override": self.nudge is not None}

    async def open(self, meta: dict) -> JudgeSession:
        try:
            ws = await connect(self.url, additional_headers=auth_headers(self._key),
                               open_timeout=self.timeout, max_size=4 * 1024 * 1024)
        except websockets.InvalidStatus as e:
            raise JudgeError(f"RT_HTTP_{e.response.status_code}") from None
        except (OSError, asyncio.TimeoutError):
            raise JudgeError("RT_CONNECT") from None
        s = RealtimeSession(ws, self.spec, self.timeout, self.nudge, self.window, self.instructions)
        try:
            await s.handshake(meta, self.instructions, self.reasoning)
        except BaseException:
            await ws.close()
            raise
        return s

    def __repr__(self):
        return f"RealtimeJudge(url={self.url!r}, key=[redacted])"
