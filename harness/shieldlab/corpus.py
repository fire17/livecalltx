"""Mock-call corpus: load + validate. Every call is INVENTED; never put a real call here."""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path

from . import CORPUS

SPEAKERS = {"caller", "user"}
LABELS = {"scam", "benign"}
LEVELS = ["safe", "suspicious", "danger", "stop"]
DIRECTIONS = {"incoming", "outgoing"}
NUMBER_KINDS = {"mobile", "landline", "private", "foreign", "service"}
SCAM_CATEGORIES = {"bank", "police", "family_emergency", "parcel_customs", "tech_support",
                   "national_insurance", "sms_code", "investment", "utility", "romance", "prize", "remote_access",
                   "other"}


@dataclass
class Call:
    id: str
    label: str
    category: str
    title: str
    meta: dict
    onset: int | None
    peak: str
    turns: list[dict]
    split: str = "tune"
    invented: bool = True
    path: Path | None = field(default=None, compare=False)

    @property
    def is_scam(self) -> bool:
        return self.label == "scam"


def validate(d: dict) -> list[str]:
    """Return a list of schema errors (empty = valid)."""
    e = []
    for k in ("id", "label", "category", "title", "meta", "peak", "turns"):
        if k not in d:
            e.append(f"missing {k}")
    if e:
        return e
    if d["label"] not in LABELS:
        e.append(f"label {d['label']!r}")
    if d["peak"] not in LEVELS:
        e.append(f"peak {d['peak']!r}")
    if d.get("invented") is not True:
        e.append("invented must be true (mock calls only)")
    m = d["meta"]
    if m.get("direction") not in DIRECTIONS:
        e.append(f"meta.direction {m.get('direction')!r}")
    if not isinstance(m.get("known_contact"), bool):
        e.append("meta.known_contact must be bool")
    if m.get("number_kind") not in NUMBER_KINDS:
        e.append(f"meta.number_kind {m.get('number_kind')!r}")
    turns = d["turns"]
    if not isinstance(turns, list) or len(turns) < 2:
        e.append("need >= 2 turns")
    else:
        for i, t in enumerate(turns):
            if t.get("speaker") not in SPEAKERS:
                e.append(f"turn {i} speaker {t.get('speaker')!r}")
            if not isinstance(t.get("text"), str) or not t["text"].strip():
                e.append(f"turn {i} empty text")
    onset = d.get("onset")
    if d["label"] == "scam":
        if d["category"] not in SCAM_CATEGORIES:
            e.append(f"scam category {d['category']!r}")
        if not isinstance(onset, int) or not (0 <= onset < len(turns)):
            e.append(f"scam onset {onset!r} out of range")
        if d["peak"] not in ("danger", "stop"):
            e.append("scam peak must be danger|stop")
    else:
        if onset is not None:
            e.append("benign onset must be null")
        if d["peak"] != "safe":
            e.append("benign peak must be safe")
    return e


def load_file(p: Path) -> Call:
    d = json.loads(p.read_text(encoding="utf-8"))
    errs = validate(d)
    if errs:
        raise ValueError(f"{p.name}: {'; '.join(errs)}")
    return Call(id=d["id"], label=d["label"], category=d["category"], title=d["title"], meta=d["meta"],
                onset=d.get("onset"), peak=d["peak"], turns=d["turns"], split=d.get("split", "tune"),
                invented=True, path=p)


def load(split: str = "tune", root: Path = CORPUS) -> list[Call]:
    """split: tune (corpus/*.json) | holdout (corpus/holdout) | generated (corpus/generated/**) | all (tune+holdout)."""
    split = {"dev": "tune"}.get(split, split)
    dirs = {"tune": [root], "holdout": [root / "holdout"], "all": [root, root / "holdout"],
            "generated": [root / "generated"]}[split]
    out = []
    for d in dirs:
        pattern = "**/*.json" if split == "generated" else "*.json"
        out += [load_file(p) for p in sorted(d.glob(pattern))]
    return out
