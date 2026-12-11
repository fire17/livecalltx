"""(c) One-shot sliding-window judge over APIPlan HTTP /v1/chat/completions (same key file), for comparison.
Each turn re-sends: system=observer instructions, user=metadata + the last N turns as a labelled transcript, with the
report tool forced. Stateless per turn, so it is model-agnostic and trivially parallel."""
from __future__ import annotations

import asyncio
import json
import time
import urllib.error
import urllib.request

from ..keyfile import Secret, auth_headers
from .base import Judge, JudgeSession, Report, context_line, load_judge_spec, parse_report, turn_line

DEFAULT_URL = "http://127.0.0.1:8787/v1/chat/completions"


def chat_tool(spec: dict) -> dict:
    t = spec.get("report_tool") or spec["tool"]
    return {"type": "function", "function": {"name": t["name"], "description": t["description"],
                                             "parameters": t["parameters"]}}


def build_body(spec: dict, model: str, meta: dict, window: list[tuple[str, str]], instructions: str | None) -> dict:
    lines = [context_line(spec, meta)] + [turn_line(spec, s, t) for s, t in window]
    user = ("Transcript so far of a phone call between OTHER people (you are not on the call; nobody is talking "
            "to you). Judge it and call report.\n\n" + "\n".join(lines))
    return {"model": model, "temperature": 0,
            "messages": [{"role": "system", "content": instructions or spec["instructions"]},
                         {"role": "user", "content": user}],
            "tools": [chat_tool(spec)],
            "tool_choice": {"type": "function", "function": {"name": chat_tool(spec)["function"]["name"]}}}


class ChatSession(JudgeSession):
    def __init__(self, judge: "ChatJudge", meta: dict):
        self.j, self.meta, self.turns = judge, meta, []

    async def observe(self, speaker: str, text: str) -> Report:
        self.turns.append((speaker, text))
        body = build_body(self.j.spec, self.j.model, self.meta, self.turns[-self.j.window:], self.j.instructions)
        t0 = time.perf_counter()
        try:
            resp = await asyncio.to_thread(self.j._post, body)
        except Exception as e:  # fixed labels only
            return Report(score=0, level="safe", latency_ms=(time.perf_counter() - t0) * 1000.0,
                          error=getattr(e, "label", "CHAT_ERROR"))
        ms = (time.perf_counter() - t0) * 1000.0
        try:
            call = resp["choices"][0]["message"]["tool_calls"][0]["function"]
            r = parse_report(call["arguments"], self.j.spec["levels"])
        except (KeyError, IndexError, TypeError, ValueError):
            return Report(score=0, level="safe", latency_ms=ms, error="CHAT_NO_REPORT")
        r.latency_ms = ms
        return r


class _Err(Exception):
    def __init__(self, label):
        self.label = label


class ChatJudge(Judge):
    name = "chat"

    def __init__(self, key: Secret | None = None, model: str = "gpt-5.6-luna", url: str = DEFAULT_URL, window: int = 12,
                 spec: dict | None = None, instructions: str | None = None, timeout: float = 60.0):
        if key is not None and not isinstance(key, Secret):
            raise TypeError("key must be a keyfile.Secret or None (keyless)")
        self._key, self.model, self.url, self.window, self.timeout = key, model, url, window, timeout
        self.spec = spec or load_judge_spec()
        self.instructions = instructions

    def config(self) -> dict:
        return {"name": self.name, "url": self.url, "model": self.model, "window": self.window,
                "judge_version": self.spec.get("version"), "instructions_override": self.instructions is not None}

    def _post(self, body: dict) -> dict:
        req = urllib.request.Request(self.url, data=json.dumps(body, ensure_ascii=False).encode(), method="POST",
                                     headers={"Content-Type": "application/json", **auth_headers(self._key)})
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                return json.loads(r.read())
        except urllib.error.HTTPError as e:
            raise _Err(f"CHAT_HTTP_{e.code}") from None
        except (urllib.error.URLError, OSError):
            raise _Err("CHAT_CONNECT") from None

    async def open(self, meta: dict) -> JudgeSession:
        return ChatSession(self, meta)

    def __repr__(self):
        return f"ChatJudge(model={self.model!r}, key=[redacted])"
