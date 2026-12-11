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


# Whole spoken numbers (Rules.kt @2472a0a: ShieldText.group). Masculine counting forms; "שמונה" shared.
UNITS = {**DIGIT_WORDS, "שלושה": "3", "שלשה": "3", "ארבעה": "4", "חמישה": "5", "חמשה": "5", "שישה": "6",
         "ששה": "6", "שבעה": "7", "תשעה": "9"}
TENS = {"עשרימ": 2, "שלושימ": 3, "שלשימ": 3, "ארבעימ": 4, "חמישימ": 5, "חמשימ": 5, "שישימ": 6, "ששימ": 6,
        "שבעימ": 7, "שמונימ": 8, "תשעימ": 9}
TEN = {"עשר", "עשרה"}
HUNDRED = {"מאה": 1, "מאתימ": 2, "מאתיימ": 2}
HUNDREDS = "מאות"


def _vav(t: str) -> str | None:
    return t[1:] if len(t) > 2 and t[0] == "ו" else None


def _unit(t: str | None) -> int | None:
    return int(UNITS[t]) if t is not None and t in UNITS else None


def _group(toks: list[str], i: int) -> tuple[str, bool, int] | None:
    """One spoken number group at toks[i] -> (digits, compound, next) or None. Whole numbers up to 999; a tens word
    may not START a group with "ו" ("שבע ועשרים" is a time)."""
    n, j, value, compound = len(toks), i, 0, False
    h = HUNDRED.get(toks[j])
    if h is not None:
        value, j, compound = h * 100, j + 1, True
    else:
        u = _unit(toks[j])
        if u is not None and u > 0 and j + 1 < n and toks[j + 1] == HUNDREDS:
            value, j, compound = u * 100, j + 2, True
    if j < n:
        raw = toks[j]
        after = compound
        tok = (_vav(raw) or raw) if after else raw
        tens = TENS.get(tok)
        if after:
            u = _unit(_vav(raw))
        else:
            u = _unit(raw)
            if u is None:
                u = _unit(_vav(raw))
        if tens is not None:
            value += tens * 10
            j += 1
            compound = True
            tail = _unit(_vav(toks[j])) if j < n else None
            if tail is not None and tail > 0:
                value += tail
                j += 1
        elif tok in TEN:
            value += 10
            j += 1
            compound = True
        elif u is not None and j + 1 < n and toks[j + 1] in TEN and u > 0:
            value += 10 + u
            j += 2
            compound = True
        elif u is not None and after:
            value += u
            j += 1
        elif u is not None:
            return str(u), False, j + 1
    return None if j == i else (str(value), compound, j)


def normalise(s: str) -> str:
    toks = [t for t in chars(s).split(" ") if t]
    if not toks:
        return ""
    out, i = [], 0
    while i < len(toks):
        if _group(toks, i) is not None:
            sb, j, words, compound = "", i, 0, False
            while j < len(toks):
                g = _group(toks, j)
                if g is not None:
                    sb += g[0]
                    words += 1
                    compound = compound or g[1]
                    j = g[2]
                    continue
                if _is_digits(toks[j]):
                    sb += toks[j]
                    j += 1
                    continue
                break
            if (len(sb) >= 4) if compound else (words >= 3):
                out.append(sb)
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


# b9 (cardwarn_09): comma clauses, for rules with "guardScope": "clause". Commas between digits ("1,000") don't split.
CLAUSE = re.compile(r"[!?;:\n\r]+|(?<![0-9])\.|\.(?![0-9])|(?<![0-9]),|,(?![0-9])|،")


def clauses(text: str) -> list[str]:
    return [n for n in (normalise(p) for p in CLAUSE.split(text)) if n]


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
    near: Matcher | None = None  # b3: `unlessNear` guards, checked on every sentence of this turn and the previous one
    clause: bool = False  # b9: "guardScope": "clause" -> also fires on a comma clause whose own text has no guard hit

    def matches_speaker(self, who: str) -> bool:
        return self.speaker == "any" or self.speaker == who

    def fires_on(self, sentence: str) -> bool:
        return self.pattern.matches(sentence) and not (self.guard is not None and self.guard.matches(sentence))

    def blocked_near(self, near: list[str]) -> bool:
        return self.near is not None and any(self.near.matches(s) for s in near)


@dataclass
class OutgoingKnown:
    """b3 `scoring.outgoingKnown`: the user dialled a saved contact, so identity claims and verification are expected."""
    critical_floor: bool
    ignore_kinds: frozenset
    max: int | None = None


@dataclass
class Cap:
    """b3 `caps[]`: when every kind in `kinds` is active and none of `unless`, the (non-critical) score is <= max."""
    id: str
    kinds: frozenset
    unless: frozenset
    max: int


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
    outgoing_known: OutgoingKnown | None = None
    caps: list[Cap] = field(default_factory=list)

    def level_for(self, score: int) -> str:
        b = self.bands
        return "stop" if score >= b["stop"] else "danger" if score >= b["danger"] else \
            "suspicious" if score >= b["suspicious"] else "safe"


def _scope(rid: str, v) -> bool:
    if v not in ("sentence", "clause"):
        raise ValueError(f"rule {rid}: bad guardScope {v}")
    return v == "clause"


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
        def resolve(lst: list[str]) -> list[str]:
            out: list[str] = []
            for u in lst:
                if u.startswith("@"):
                    if u[1:] not in guards:
                        raise ValueError(f"rule {rid}: unknown guard {u}")
                    out += guards[u[1:]]
                else:
                    out.append(u)
            return out
        unless = resolve(r.get("unless", []))
        near = resolve(r.get("unlessNear", []))
        a = r.get("after")
        sp = r.get("speaker", "far")
        if sp not in ("far", "me", "any"):
            raise ValueError(f"rule {rid}: bad speaker")
        rules.append(Rule(rid, cat, sp, r.get("kind", rid), int(r["weight"]), r["label"], bool(r.get("critical", False)),
                          r.get("advice") or None, bool(r.get("booster", False)),
                          (frozenset(a["kinds"]), int(a["withinTurns"])) if a else None,
                          Matcher(patterns), Matcher(unless) if unless else None, Matcher(near) if near else None,
                          _scope(rid, r.get("guardScope", "sentence"))))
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
    ok = None
    if isinstance(sc.get("outgoingKnown"), dict):
        okj = sc["outgoingKnown"]
        ign = frozenset(okj.get("ignoreKinds", []))
        for k in ign:
            if k not in kinds:
                raise ValueError(f"scoring.outgoingKnown: unknown kind {k}")
        ok = OutgoingKnown(bool(okj.get("criticalFloor", True)), ign,
                           int(okj["max"]) if okj.get("max") is not None else None)
    caps = []
    for x in o.get("caps", []):
        ks, un = frozenset(x["kinds"]), frozenset(x.get("unlessKinds", []))
        if not ks:
            raise ValueError(f"cap {x['id']}: empty kinds")
        for k in ks | un:
            if k not in kinds:
                raise ValueError(f"cap {x['id']}: unknown kind {k}")
        caps.append(Cap(x["id"], ks, un, int(x["max"])))
    return Rules(int(o.get("version", 1)), bands, float(sc["repeatDecay"]), stack, int(sc["criticalFloor"]),
                 int(sc.get("comboCap", 100)), sc["criticalAdvice"], ctx, o.get("fallbackCategory", ""), cats, rules,
                 combos, raw=o, outgoing_known=ok, caps=caps)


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
        self.prev_sents: list[str] = []

    def on_turn(self, speaker: str, text: str, ctx: dict) -> Assessment:
        self.turn += 1
        who = SPEAKER[speaker]
        sents = sentences(text)
        if not sents:
            return self.last
        near = self.prev_sents + sents
        self.prev_sents = sents
        now, cls = [], None
        for r in self.r.rules:
            if not r.matches_speaker(who):
                continue
            if r.after is not None:
                kinds, within = r.after
                if not any(k in self.last_kind_turn and self.turn - self.last_kind_turn[k] <= within for k in kinds):
                    continue
            hit = any(r.fires_on(s) for s in sents)
            if not hit and r.clause:
                if cls is None:
                    cls = clauses(text)
                hit = any(r.fires_on(c) for c in cls)
            if hit and not r.blocked_near(near):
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
        ok = self.r.outgoing_known if (ctx.get("direction") == "outgoing" and ctx.get("known") is True) else None
        fired = [r for r in self.fired.values() if not (ok is not None and r.kind in ok.ignore_kinds)]
        any_primary = any(not r.booster for r in fired)
        active = [r for r in fired if any_primary or not r.booster]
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
        if ok is not None:
            critical = critical and ok.critical_floor and any(r.critical for r in active)
        score = max(0, min(100, _round(total)))
        if critical:
            score = max(score, self.r.critical_floor)
        else:
            for cap in self.r.caps:
                if cap.kinds <= kinds and not (cap.unless & kinds):
                    score = min(score, cap.max)
            if ok is not None and ok.max is not None:
                score = min(score, ok.max)
        level = self.r.level_for(score)
        if critical and level in ("safe", "suspicious"):
            level = "danger"
        if score == 0 and not critical:
            return Assessment()
        by_cat: dict[str, float] = {}
        for r in active:
            if r.weight > 0:  # b3: weight-0 marker rules never pick the category
                by_cat[r.category] = by_cat.get(r.category, 0.0) + contrib[r.id]
        non_fb = {k: v for k, v in by_cat.items() if k != self.r.fallback}
        pool = non_fb or by_cat
        category = max(pool, key=pool.get) if pool else ""
        sig = [(r.critical and critical, _round(contrib[r.id]), r.id) for r in active if r.weight > 0] + \
              [(False, c[2], c[0]) for c in combos]
        seen, uniq = set(), []          # Kotlin: distinctBy { id } first (keeps first), then a stable sort
        for s in sig:
            if s[2] not in seen:
                seen.add(s[2])
                uniq.append(s)
        top = [s[2] for s in sorted(uniq, key=lambda x: (not x[0], -x[1]))]
        return Assessment(score, level, category, top[:MAX_SIGNALS], critical)
