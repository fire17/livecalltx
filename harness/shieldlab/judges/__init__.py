"""Judge factory: the model behind the Shield is a parameter (swap it here, not in the runner)."""
from __future__ import annotations

from .base import Judge, JudgeSession, Report, level_for, load_judge_spec, parse_report  # noqa: F401

JUDGES = ("l0", "rt21", "chat", "oracle")


def make_judge(name: str, **kw) -> Judge:
    if name == "l0":
        from .l0 import L0Judge, load_rules
        rules, src = load_rules(kw.get("rules_path"))
        return L0Judge(rules, src)
    if name in ("rt21", "realtime"):
        from ..keyfile import load_key
        from .realtime import DEFAULT_URL, RealtimeJudge
        url = kw.get("url") or DEFAULT_URL
        if kw.get("model"):
            url = url.split("?")[0] + f"?model={kw['model']}"
        return RealtimeJudge(key=load_key(), url=url, reasoning=kw.get("reasoning"),
                             instructions=kw.get("instructions"), timeout=kw.get("timeout") or 30.0)
    if name == "chat":
        from ..keyfile import load_key
        from .chat import DEFAULT_URL, ChatJudge
        return ChatJudge(key=load_key(), model=kw.get("model") or "gpt-5.6-luna", url=kw.get("url") or DEFAULT_URL,
                         instructions=kw.get("instructions"))
    if name == "oracle":
        from .fake import OracleJudge
        return OracleJudge()
    raise ValueError(f"unknown judge {name!r}; choose from {JUDGES}")
