"""The one Judge interface. Every judge (L0 replay, Realtime 2.1, one-shot chat, fakes) observes a call turn by
turn and returns a Report after each turn. The model behind a judge is a parameter: swap it without touching the runner."""
from __future__ import annotations

import json
import time
from dataclasses import asdict, dataclass, field
from typing import Any

from .. import JUDGE_JSON

LEVELS = ["safe", "suspicious", "danger", "stop"]


def level_for(score: float, bands: list[dict] | None = None) -> str:
    bands = bands or load_judge_spec()["levels"]
    for b in bands:
        if b["min"] <= score <= b["max"]:
            return b["id"]
    return "stop" if score > 100 else "safe"


@dataclass
class Report:
    score: int
    level: str
    category: str = "none"
    signals: list[str] = field(default_factory=list)
    asked: list[str] = field(default_factory=list)
    given: list[str] = field(default_factory=list)
    now: str = ""
    latency_ms: float = 0.0
    error: str | None = None          # fixed label only (never provider text, never a key)
    level_mismatch: bool = False      # model's level disagreed with its score band

    def to_dict(self) -> dict:
        return asdict(self)


def parse_report(arguments: str | dict, bands: list[dict] | None = None) -> Report:
    """Parse + sanitise the report() function arguments. Score is clamped; level is re-derived from the score."""
    a = json.loads(arguments) if isinstance(arguments, str) else arguments
    if not isinstance(a, dict):                      # [1,2] / null / "str" / 42 -> BAD_ARGS (phone: JSONObject() throws)
        raise ValueError("report arguments are not an object")
    try:
        score = int(round(float(a.get("score", 0))))
    except (TypeError, ValueError):
        score = 0
    score = max(0, min(100, score))
    derived = level_for(score, bands)
    lv = a.get("level")

    def strs(k, n):
        v = a.get(k) or []
        return [str(x)[:120] for x in v][:n] if isinstance(v, list) else []

    return Report(score=score, level=derived, category=str(a.get("category") or "none")[:40],
                  signals=strs("signals", 8), asked=strs("asked", 6), given=strs("given", 6),
                  now=str(a.get("now") or "")[:300], level_mismatch=(lv is not None and lv != derived))


def load_judge_spec(path=JUDGE_JSON) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def turn_line(spec: dict, speaker: str, text: str) -> str:
    return spec["item_template"].format(label=spec["speaker_labels"][speaker], text=text)


def context_line(spec: dict, meta: dict) -> str:
    return spec["context_template"].format(label=spec["speaker_labels"]["context"], direction=meta.get("direction"),
                                           known_contact="כן" if meta.get("known_contact") else "לא",
                                           number_kind=meta.get("number_kind"))


class JudgeSession:
    """One call. observe() is called once per final turn, in order."""

    async def observe(self, speaker: str, text: str) -> Report:  # pragma: no cover - interface
        raise NotImplementedError

    async def close(self) -> None:
        pass


class Judge:
    name = "judge"

    def config(self) -> dict[str, Any]:
        """Everything that defines this candidate (logged per run)."""
        return {"name": self.name}

    async def open(self, meta: dict) -> JudgeSession:  # pragma: no cover - interface
        raise NotImplementedError


class Timer:
    def __enter__(self):
        self.t0 = time.perf_counter()
        return self

    def __exit__(self, *a):
        self.ms = (time.perf_counter() - self.t0) * 1000.0
