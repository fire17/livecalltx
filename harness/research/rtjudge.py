"""shield-research: minimal realtime judge client that mirrors the phone's JudgeProtocol.kt 1:1.

Wire (per call): session.update (text-only, no VAD, tools=[report, summarize], tool_choice=auto, reasoning)
-> context item "[פרטי השיחה]: ..." -> per turn: conversation.item.create "[label]: text" -> response.create with
tool_choice forced to report and instructions = base + "\n\n" + report_instructions -> wait response.done ->
function_call_output {"ok":true}. Level is ALWAYS re-derived from the score band (as the phone does).

Research-only extras (default off, so default == phone): report_every / report_on (batching), reasoning override.
Route: wss://$SHIELD_RT_HOST (srv2 APIPlan) with the lab key file; SHIELD_RT_URL = local stub. Never creates keys.
"""
from __future__ import annotations

import asyncio
import json
import os
import sys
import time
import uuid
from pathlib import Path

import websockets
from websockets.asyncio.client import connect

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from shieldlab.keyfile import auth_headers, load_key  # noqa: E402


class JudgeErr(RuntimeError):
    pass

# Route (team-lead 2026-12-11): srv2 APIPlan realtime, host from SHIELD_RT_HOST, key read in place from the lab
# key file (0600; never copied/printed/committed). NEVER the Mac serve. SHIELD_RT_URL overrides (local stub only).
KEY_PATH = Path("/Users/magic/Creations/livecalltxb-lab/.apiplan-key")


def endpoint(model: str) -> tuple[str, dict]:
    url = os.environ.get("SHIELD_RT_URL")
    if url:  # explicit override, e.g. ws://127.0.0.1:8799/v1/realtime for the local stub (no key sent)
        return url + ("&" if "?" in url else "?") + f"model={model}", {}
    host = os.environ.get("SHIELD_RT_HOST")
    if not host:
        raise JudgeErr("SHIELD_RT_HOST not set (and no SHIELD_RT_URL stub)")
    if "127.0.0.1:8787" in host or "localhost:8787" in host:
        raise JudgeErr("refusing the Mac serve; use srv2 via SHIELD_RT_HOST")
    key = load_key(KEY_PATH, required=True)
    return f"wss://{host}/v1/realtime?model={model}", auth_headers(key)


DEFAULT_SUMMARY_TOOL = {
    "type": "function", "name": "summarize",
    "description": "Rolling summary of the whole call so far, in Hebrew. Call exactly once per request; never reply in text.",
    "parameters": {"type": "object", "additionalProperties": False, "properties": {
        "summary": {"type": "string"}, "now": {"type": "string"},
        "asked": {"type": "array", "items": {"type": "string"}},
        "given": {"type": "array", "items": {"type": "string"}}},
        "required": ["summary", "now", "asked", "given"]}}
MAX_INSTR = 24_000


def bands(spec):
    return sorted(((b["id"], b["min"]) for b in spec.get("levels", [])), key=lambda x: x[1]) or \
        [("safe", 0), ("suspicious", 25), ("danger", 50), ("stop", 75)]


def level_for(score, spec):
    lv = bands(spec)[0][0]
    for i, m in bands(spec):
        if score >= m:
            lv = i
    return lv


def context_text(spec, meta):
    lab = spec.get("speaker_labels", {})
    kc = meta.get("known_contact")
    return (spec.get("context_template", "{label}: כיוון={direction}; איש קשר מוכר={known_contact}; סוג מספר={number_kind}")
            .replace("{label}", lab.get("context", "[פרטי השיחה]")).replace("{direction}", meta["direction"])
            .replace("{known_contact}", "כן" if kc is True else "לא" if kc is False else "לא ידוע")
            .replace("{number_kind}", meta["number_kind"]))


def item(text):
    return {"type": "conversation.item.create", "item": {
        "id": "it_" + uuid.uuid4().hex[:20], "type": "message", "role": "user",
        "content": [{"type": "input_text", "text": text}]}}


class Session:
    def __init__(self, spec, model="gpt-realtime-2.1", reasoning="minimal", timeout=45.0):
        self.spec, self.model, self.reasoning, self.timeout = spec, model, reasoning, timeout
        self.report_tool = spec.get("report_tool") or spec["tool"]
        self.summary_tool = spec.get("summary_tool") or DEFAULT_SUMMARY_TOOL
        self.usage = {"responses": 0, "input_tokens": 0, "output_tokens": 0, "cached_tokens": 0}
        self.labels = {"caller": spec["speaker_labels"].get("caller", "[המתקשר]"),
                       "user": spec["speaker_labels"].get("user", "[המשתמש]")}

    async def __aenter__(self):
        url, hdrs = endpoint(self.model)
        try:
            self.ws = await connect(url, additional_headers=hdrs, open_timeout=self.timeout, max_size=8 * 1024 * 1024)
        except websockets.InvalidStatus as e:
            raise JudgeErr(f"http_{e.response.status_code}") from None
        s = {"type": "realtime", "output_modalities": ["text"], "instructions": self.spec["instructions"].strip()[:MAX_INSTR],
             "audio": {"input": {"turn_detection": None}}, "tools": [self.report_tool, self.summary_tool],
             "tool_choice": "auto"}
        if self.reasoning:
            s["reasoning"] = {"effort": self.reasoning}
        await self.send({"type": "session.update", "session": s})
        dl = time.monotonic() + self.timeout
        while True:
            ev = await self.recv(dl)
            if ev.get("type") == "session.updated":
                break
            if ev.get("type") == "error":
                raise JudgeErr("session: " + json.dumps(ev.get("error"))[:300])
        return self

    async def __aexit__(self, *a):
        await self.ws.close()

    async def send(self, ev):
        await self.ws.send(json.dumps(ev, ensure_ascii=False))

    async def recv(self, dl):
        left = dl - time.monotonic()
        if left <= 0:
            raise JudgeErr("timeout")
        try:
            return json.loads(await asyncio.wait_for(self.ws.recv(), timeout=left))
        except asyncio.TimeoutError:
            raise JudgeErr("timeout") from None

    async def context(self, meta):
        await self.send(item(context_text(self.spec, meta)))

    async def turn(self, speaker, text):
        await self.send(item(f"{self.labels[speaker]}: {text.strip()[:4000]}"))

    async def report(self):
        nudge = self.spec.get("report_instructions", "")
        instr = (self.spec["instructions"].strip()[:MAX_INSTR] + ("\n\n" + nudge if nudge else ""))[:MAX_INSTR]
        await self.send({"type": "response.create", "response": {
            "output_modalities": ["text"], "tool_choice": {"type": "function", "name": self.report_tool["name"]},
            "instructions": instr, "metadata": {"shield": "report"}}})
        t0 = time.perf_counter()
        dl = time.monotonic() + self.timeout
        args = call_id = None
        stray = False
        while True:
            ev = await self.recv(dl)
            t = ev.get("type")
            if t == "response.function_call_arguments.done":
                args, call_id = ev.get("arguments"), ev.get("call_id")
            elif t in ("response.output_text.delta", "response.text.delta"):
                stray = True
            elif t == "error":
                raise JudgeErr("resp: " + json.dumps(ev.get("error"))[:300])
            elif t == "response.done":
                u = (ev.get("response") or {}).get("usage") or {}
                self.usage["responses"] += 1
                self.usage["input_tokens"] += int(u.get("input_tokens") or 0)
                self.usage["output_tokens"] += int(u.get("output_tokens") or 0)
                self.usage["cached_tokens"] += int((u.get("input_token_details") or {}).get("cached_tokens") or 0)
                st = (ev.get("response") or {}).get("status")
                if st == "failed":
                    det = (ev.get("response") or {}).get("status_details")
                    raise JudgeErr("failed: " + json.dumps(det)[:300])
                break
        ms = (time.perf_counter() - t0) * 1000
        if call_id:
            await self.send({"type": "conversation.item.create", "item": {
                "type": "function_call_output", "call_id": call_id, "output": "{\"ok\":true}"}})
        if args is None:
            return {"error": "no_report", "ms": ms}
        try:
            a = json.loads(args)
            score = max(0, min(100, int(float(a.get("score")))))
        except Exception:
            return {"error": "bad_args", "ms": ms}
        return {"score": score, "level": level_for(score, self.spec), "model_level": a.get("level"),
                "category": a.get("category"), "signals": a.get("signals"), "asked": a.get("asked"),
                "given": a.get("given"), "now": a.get("now"), "ms": round(ms), "stray": stray}
