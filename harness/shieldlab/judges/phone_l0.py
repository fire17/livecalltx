"""Faithful Python port of the phone's L0 engine: shield/Rules.kt (parse + pattern compiler + ShieldText) and
shield/ShieldEngine.kt (scoring), driven by app/src/main/assets/shield/rules.json (format in its `_doc`).

Parity notes (Kotlin/Java regex -> Python re):
- Java `\\d` / `\\S` are ASCII-only by default; we use [0-9] and the normaliser leaves only single spaces, so `\\S` == [^ ].
- Java `\\p{L}` -> Python `[^\\W\\d_]` (letters only).
- Kotlin `roundToInt()` = Math.round (half up) -> floor(x + 0.5) for the non-negative totals here.
- The anchor prefilter in Rules.Matcher is a pure speed-up (the anchor word is always a substring of any match),
  so it is omitted.
Speakers: corpus "caller" = FAR, "user" = ME.
Context: corpus number_kind private -> HIDDEN, foreign -> FOREIGN, anything else -> LOCAL; known_contact -> known.
"""
from __future__ import annotations

import json
import math
import re
from dataclasses import dataclass, field
from pathlib import Path

# ---------------- ShieldText ----------------

FINALS = {"ך": "כ", "ם": "מ", "ן": "נ", "ף": "פ", "ץ": "צ"}
DROP = set("׳״'\"`‘’“”´")
DIGIT_WORDS = {"אפס": "0", "אחת": "1", "אחד": "1", "שתיימ": "2", "שתימ": "2", "שניימ": "2", "שנימ": "2",
               "שלוש": "3", "שלש": "3", "ארבע": "4", "חמש": "5", "שש": "6", "שבע": "7", "שמונה": "8", "תשע": "9"}
SENTENCE = re.compile(r"[!?;:\n\r]+|(?<![0-9])\.|\.(?![0-9])")


def _is_digits(t: str) -> bool:
    return all(c.isdigit() for c in t)


def chars(s: str) -> str:
    out, space = [], True
    for ch0 in s:
        ch = ch0.lower() if len(ch0.lower()) == 1 else ch0
        if "֑" <= ch <= "ׇ" and ch != "־":
            continue  # niqqud / cantillation (not maqaf)
        if ch in DROP:
            continue
        if ch.isalnum():
            out.append(FINALS.get(ch, ch))
            space = False
        elif not space:
            out.append(" ")
            space = True
    return "".join(out).rstrip()


def normalise(s: str) -> str:
    toks = [t for t in chars(s).split(" ") if t]
    if not toks:
        return ""
    dig = [DIGIT_WORDS.get(t) or (DIGIT_WORDS.get(t[1:]) if len(t) > 2 and t[0] == "ו" else None) for t in toks]
    out, i = [], 0
    while i < len(toks):
        if dig[i] is not None:
            j = i
            while j < len(toks) and (dig[j] is not None or _is_digits(toks[j])):
                j += 1
            words = sum(1 for k in range(i, j) if dig[k] is not None)
            if words >= 3:
                out.append("".join(dig[k] if dig[k] is not None else toks[k] for k in range(i, j)))
                i = j
                continue
        out.append(toks[i])
        i += 1
    merged: list[str] = []
    for t in out:
        if _is_digits(t) and merged and _is_digits(merged[-1]):
            merged[-1] += t
        else:
            merged.append(t)
    return " ".join(merged)


def sentences(text: str) -> list[str]:
    return [n for n in (normalise(p) for p in SENTENCE.split(text)) if n]


# ---------------- pattern compiler (Rules.compile / phrase) ----------------

PREFIX = "[והבלשמכ]{0,3}"
GAP = "(?: [^ ]+){0,3}"
LETTERS = r"[^\W\d_]*"


def phrase(p: str) -> str:
    parts: list[str] = []
    for raw in p.strip().split():
        if raw == "..":
            parts.append(GAP)
        elif raw == "<code>":
            parts.append("[0-9]{4,8}")
        elif raw == "<long>":
            parts.append("[0-9]{9,19}")
        elif raw == "<num>":
            parts.append("[0-9]+")
        else:
            star = raw.endswith("*")
            words = [w for w in chars(raw[:-1] if star else raw).split(" ") if w]
            for i, w in enumerate(words):
                heb = "א" <= w[0] <= "ת"
                tail = LETTERS if (star and i == len(words) - 1) else ""
                parts.append((PREFIX if heb else "") + re.escape(w) + tail)
    while parts and parts[0] == GAP:
        parts.pop(0)
    while parts and parts[-1] == GAP:
        parts.pop()
    if not parts:
        raise ValueError(f"empty pattern {p!r}")
    sb, first = ["(?<![^ ])"], True
    for part in parts:
        if part == GAP:
            sb.append(GAP)
            continue
        if not first:
            sb.append(" ")
        sb.append(part)
        first = False
    sb.append("(?![^ ])")
    return "".join(sb)


class Matcher:
    def __init__(self, patterns: list[str]):
        self.rx = [re.compile(phrase(p)) for p in patterns]

    def matches(self, s: str) -> bool:
        return any(r.search(s) for r in self.rx)


# ---------------- Rules.parse ----------------

@dataclass
class Rule:
    id: str
    category: str
    speaker: str  # far | me | any
    kind: str
    weight: int
    label: str
    critical: bool
    advice: str | None
    booster: bool
    after: tuple[frozenset, int] | None
    pattern: Matcher
    guard: Matcher | None

    def matches_speaker(self, who: str) -> bool:
        return self.speaker == "any" or self.speaker == who

    def fires_on(self, sentence: str) -> bool:
        return self.pattern.matches(sentence) and not (self.guard is not None and self.guard.matches(sentence))


@dataclass
class Rules:
    version: int
    bands: dict
    repeat_decay: float
    stack: list[float]
    critical_floor: int
    combo_cap: int
    critical_advice: str
    context: dict
    fallback: str
    categories: dict
    rules: list[Rule]
    combos: list[tuple[str, frozenset, int, str]]
    raw: dict = field(repr=False, default_factory=dict)

    def level_for(self, score: int) -> str:
        b = self.bands
        return "stop" if score >= b["stop"] else "danger" if score >= b["danger"] else \
            "suspicious" if score >= b["suspicious"] else "safe"


def parse(o: dict) -> Rules:
    b = o["bands"]
    bands = {"safe": b.get("safe", 0), "suspicious": b["suspicious"], "danger": b["danger"], "stop": b["stop"]}
    if not (bands["suspicious"] < bands["danger"] < bands["stop"]):
        raise ValueError("bands out of order")
    sc = o["scoring"]
    stack = [float(x) for x in sc["stack"]]
    if not stack:
        raise ValueError("scoring.stack is empty")
    c = o["context"]
    ctx = {"known": float(c["known"]), "stranger": float(c["stranger"]), "foreign": float(c["foreign"]),
           "hidden": float(c["hidden"]), "outgoing": float(c.get("outgoing", 1.0))}
    cats = {k: v for k, v in o["categories"].items() if not k.startswith("_")}
    guards = {k: list(v) for k, v in o.get("guards", {}).items() if not k.startswith("_")}
    rules: list[Rule] = []
    for r in o["rules"]:
        rid, cat = r["id"], r["category"]
        if cat not in cats:
            raise ValueError(f"rule {rid}: unknown category {cat}")
        if any(x.id == rid for x in rules):
            raise ValueError(f"duplicate rule id {rid}")
        patterns = list(r["patterns"])
        if not patterns:
            raise ValueError(f"rule {rid} has no patterns")
        unless: list[str] = []
        for u in r.get("unless", []):
            if u.startswith("@"):
                if u[1:] not in guards:
                    raise ValueError(f"rule {rid}: unknown guard {u}")
                unless += guards[u[1:]]
            else:
                unless.append(u)
        a = r.get("after")
        sp = r.get("speaker", "far")
        if sp not in ("far", "me", "any"):
            raise ValueError(f"rule {rid}: bad speaker")
        rules.append(Rule(rid, cat, sp, r.get("kind", rid), int(r["weight"]), r["label"], bool(r.get("critical", False)),
                          r.get("advice") or None, bool(r.get("booster", False)),
                          (frozenset(a["kinds"]), int(a["withinTurns"])) if a else None,
                          Matcher(patterns), Matcher(unless) if unless else None))
    kinds = {x.kind for x in rules}
    for x in rules:
        if x.after:
            for k in x.after[0]:
                if k not in kinds:
                    raise ValueError(f"rule {x.id}: after.kinds has unknown kind {k}")
    combos = []
    for x in o.get("combos", []):
        al = frozenset(x["all"])
        for k in al:
            if k not in kinds:
                raise ValueError(f"combo {x['id']}: unknown kind {k}")
        combos.append((x["id"], al, int(x["bonus"]), x.get("label", "")))
    return Rules(int(o.get("version", 1)), bands, float(sc["repeatDecay"]), stack, int(sc["criticalFloor"]),
                 int(sc.get("comboCap", 100)), sc["criticalAdvice"], ctx, o.get("fallbackCategory", ""), cats, rules,
                 combos, raw=o)


def load(path: Path) -> Rules:
    return parse(json.loads(Path(path).read_text(encoding="utf-8")))


def is_phone_format(d: dict) -> bool:
    return all(k in d for k in ("bands", "scoring", "context", "categories", "rules"))


# ---------------- ShieldEngine ----------------

def _round(x: float) -> int:
    return int(math.floor(x + 0.5))


@dataclass
class Assessment:
    score: int = 0
    level: str = "safe"
    category: str = ""
    signals: list[str] = field(default_factory=list)
    critical: bool = False


SPEAKER = {"caller": "far", "user": "me", "far": "far", "me": "me"}
MAX_SIGNALS = 5


def context_of(meta: dict) -> dict:
    nk = meta.get("number_kind")
    kind = "hidden" if nk in ("private", "hidden") else "foreign" if nk == "foreign" else "local"
    known = meta.get("known_contact")
    return {"direction": meta.get("direction", "unknown"), "known": None if known is None else bool(known),
            "kind": kind}


class Engine:
    def __init__(self, rules: Rules):
        self.r = rules
        self.hits: dict[str, int] = {}
        self.last_kind_turn: dict[str, int] = {}
        self.fired: dict[str, Rule] = {}
        self.turn = 0
        self.crit_advice: str | None = None
        self.last = Assessment()

    def on_turn(self, speaker: str, text: str, ctx: dict) -> Assessment:
        self.turn += 1
        who = SPEAKER[speaker]
        sents = sentences(text)
        if not sents:
            return self.last
        now = []
        for r in self.r.rules:
            if not r.matches_speaker(who):
                continue
            if r.after is not None:
                kinds, within = r.after
                if not any(k in self.last_kind_turn and self.turn - self.last_kind_turn[k] <= within for k in kinds):
                    continue
            if any(r.fires_on(s) for s in sents):
                now.append(r)
        for r in now:
            self.hits[r.id] = self.hits.get(r.id, 0) + 1
            self.last_kind_turn[r.kind] = self.turn
            self.fired[r.id] = r
            if r.critical:
                self.crit_advice = r.advice or self.r.critical_advice
        if self.fired:
            self.last = self.assess(ctx)
        return self.last

    def contribution(self, r: Rule) -> float:
        n = self.hits.get(r.id, 0)
        if n == 0:
            return 0.0
        d = self.r.repeat_decay
        geo = float(n) if d == 1.0 else (1 - d ** n) / (1 - d)
        return r.weight * geo

    def context_factor(self, ctx: dict) -> float:
        w = self.r.context
        if ctx.get("known") is True:
            f = w["known"]
        else:
            f = w["stranger"] * {"foreign": w["foreign"], "hidden": w["hidden"]}.get(ctx.get("kind"), 1.0)
        if ctx.get("direction") == "outgoing":
            f *= w["outgoing"]
        return f

    def assess(self, ctx: dict) -> Assessment:
        any_primary = any(not r.booster for r in self.fired.values())
        active = [r for r in self.fired.values() if any_primary or not r.booster]
        if not active:
            return Assessment()
        contrib = {r.id: self.contribution(r) for r in active}
        total = 0.0
        for i, c in enumerate(sorted(contrib.values(), reverse=True)):
            total += c * self.r.stack[min(i, len(self.r.stack) - 1)]
        kinds = {r.kind for r in active}
        combos = [c for c in self.r.combos if c[1] <= kinds]
        total += min(float(self.r.combo_cap), float(sum(c[2] for c in combos)))
        total *= self.context_factor(ctx)
        critical = self.crit_advice is not None
        score = max(0, min(100, _round(total)))
        if critical:
            score = max(score, self.r.critical_floor)
        level = self.r.level_for(score)
        if critical and level in ("safe", "suspicious"):
            level = "danger"
        if score == 0 and not critical:
            return Assessment()
        by_cat: dict[str, float] = {}
        for r in active:
            by_cat[r.category] = by_cat.get(r.category, 0.0) + contrib[r.id]
        non_fb = {k: v for k, v in by_cat.items() if k != self.r.fallback}
        pool = non_fb or by_cat
        category = max(pool, key=pool.get) if pool else ""
        sig = [(r.critical, _round(contrib[r.id]), r.id) for r in active] + [(False, c[2], c[0]) for c in combos]
        seen, uniq = set(), []          # Kotlin: distinctBy { id } first (keeps first), then a stable sort
        for s in sig:
            if s[2] not in seen:
                seen.add(s[2])
                uniq.append(s)
        top = [s[2] for s in sorted(uniq, key=lambda x: (not x[0], -x[1]))]
        return Assessment(score, level, category, top[:MAX_SIGNALS], critical)
