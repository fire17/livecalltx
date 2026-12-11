"""L0 replay judge: a Python port of the on-device weighted lexicon, driven by a rules file.

Rules format (harness stub; shield-app's rules.json is used instead when present and parseable):
{"version":..., "rules":[{"id","category","speaker":"caller"|"user"|"any","weight",
  "patterns":[regex...], "requires":[rule-id...] (optional: fires only if one of these fired earlier)}],
 "priors":{"incoming_unknown":n,"foreign":n,"private":n,"known_contact":-n,"outgoing":-n},
 "decay": 0.0}
Score = clamp(prior + sum of weights of distinct rules fired so far, 0, 100). Each rule counts once per call.
"""
from __future__ import annotations

import json
import re
import time
from pathlib import Path

from .. import RULES_JSON, STUB_RULES
from . import phone_l0
from .base import Judge, JudgeSession, Report, level_for


def load_rules(path: Path | None = None) -> tuple[dict, str]:
    """(rules, source). Prefers shield-app's rules.json (phone format -> phone_l0 port); else the harness stub."""
    for p in ([path] if path else [RULES_JSON, STUB_RULES]):
        if p and p.exists():
            try:
                d = json.loads(p.read_text(encoding="utf-8"))
            except ValueError:
                continue
            if isinstance(d.get("rules"), list) and all("patterns" in r for r in d["rules"]):
                return d, str(p.name)
    raise FileNotFoundError("no usable L0 rules file")


class PhoneL0Session(JudgeSession):
    def __init__(self, judge: "L0Judge", meta: dict):
        self.engine = phone_l0.Engine(judge.phone)
        self.ctx = phone_l0.context_of(meta)

    async def observe(self, speaker: str, text: str) -> Report:
        t0 = time.perf_counter()
        a = self.engine.on_turn(speaker, text, self.ctx)
        return Report(score=a.score, level=a.level, category=a.category or "none", signals=list(a.signals),
                      latency_ms=(time.perf_counter() - t0) * 1000.0)


class _Compiled:
    def __init__(self, r: dict):
        self.id, self.category, self.weight = r["id"], r.get("category", "other"), float(r["weight"])
        self.speaker = r.get("speaker", "any")
        self.requires = set(r.get("requires", []))
        self.rx = [re.compile(p, re.IGNORECASE) for p in r["patterns"]]


class L0Session(JudgeSession):
    def __init__(self, judge: "L0Judge", meta: dict):
        self.j = judge
        self.fired: dict[str, float] = {}
        self.prior = judge.prior(meta)

    async def observe(self, speaker: str, text: str) -> Report:
        t0 = time.perf_counter()
        for r in self.j.compiled:
            if r.id in self.fired or (r.speaker != "any" and r.speaker != speaker):
                continue
            if r.requires and not (r.requires & self.fired.keys()):
                continue
            if any(x.search(text) for x in r.rx):
                self.fired[r.id] = r.weight
        score = int(max(0, min(100, round(self.prior + sum(self.fired.values())))))
        cats = [r.category for r in self.j.compiled if r.id in self.fired and r.weight > 0]
        cat = max(set(cats), key=cats.count) if cats else "none"
        return Report(score=score, level=level_for(score, self.j.bands), category=cat if score >= 25 else "none",
                      signals=sorted(self.fired)[:8], latency_ms=(time.perf_counter() - t0) * 1000.0)


class L0Judge(Judge):
    name = "l0"

    def __init__(self, rules: dict | None = None, source: str = "inline", bands: list[dict] | None = None):
        if rules is None:
            rules, source = load_rules()
        self.rules, self.source = rules, source
        self.phone = phone_l0.parse(rules) if phone_l0.is_phone_format(rules) else None
        self.compiled = [] if self.phone else [_Compiled(r) for r in rules["rules"]]
        self.bands = bands

    def prior(self, meta: dict) -> float:
        p = self.rules.get("priors", {})
        v = 0.0
        incoming = meta.get("direction") == "incoming"
        if incoming and not meta.get("known_contact"):
            v += p.get("incoming_unknown", 0)
        if meta.get("number_kind") in ("foreign", "private"):
            v += p.get(meta["number_kind"], 0)
        if meta.get("known_contact"):
            v += p.get("known_contact", 0)
        if not incoming:
            v += p.get("outgoing", 0)
        return v

    def config(self) -> dict:
        return {"name": self.name, "rules_source": self.source, "rules_version": self.rules.get("version"),
                "engine": "phone_l0 (Rules.kt/ShieldEngine.kt port)" if self.phone else "stub",
                "n_rules": len(self.phone.rules) if self.phone else len(self.compiled)}

    async def open(self, meta: dict) -> JudgeSession:
        return PhoneL0Session(self, meta) if self.phone else L0Session(self, meta)
