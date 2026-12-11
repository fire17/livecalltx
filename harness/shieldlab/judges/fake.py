"""Offline judges for tests and the dry-run research loop: no network, deterministic."""
from __future__ import annotations

from .base import Judge, JudgeSession, Report, level_for


class ScriptedSession(JudgeSession):
    def __init__(self, scores):
        self.scores, self.i = list(scores), 0

    async def observe(self, speaker, text):
        s = self.scores[min(self.i, len(self.scores) - 1)] if self.scores else 0
        self.i += 1
        return Report(score=s, level=level_for(s, _BANDS))


_BANDS = [{"id": "safe", "min": 0, "max": 24}, {"id": "suspicious", "min": 25, "max": 49},
          {"id": "danger", "min": 50, "max": 74}, {"id": "stop", "min": 75, "max": 100}]


class ScriptedJudge(Judge):
    """Returns a fixed score list per call id (meta['_id']), or `default` for unknown ids."""
    name = "scripted"

    def __init__(self, by_id: dict[str, list[int]], default: list[int] | None = None):
        self.by_id, self.default = by_id, default or [0]

    async def open(self, meta):
        return ScriptedSession(self.by_id.get(meta.get("_id"), self.default))


class OracleJudge(Judge):
    """Cheats with the label (upper bound): jumps to 80 at the onset turn of scams; 0 on benign calls."""
    name = "oracle"

    def __init__(self, lag: int = 0):
        self.lag = lag

    async def open(self, meta):
        onset = meta.get("_onset")
        n = meta.get("_n", 50)
        scores = [0] * n if onset is None else [0 if i < onset + self.lag else 80 for i in range(n)]
        return ScriptedSession(scores)
