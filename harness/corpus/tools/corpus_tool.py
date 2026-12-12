"""Shield β corpus tool — build mock calls from the compact DSL, then validate + report the whole corpus.

    cd harness && uv run python corpus/tools/corpus_tool.py build    # tools/src/*.calls -> corpus/*.json | corpus/holdout/*.json
    cd harness && uv run python corpus/tools/corpus_tool.py check    # load every file with shieldlab.corpus + extra checks + counts
    cd harness && uv run python corpus/tools/corpus_tool.py all      # build then check (exit 1 on any error)

Every call is INVENTED. No real names of real people, no real phone numbers, no real hotline numbers.

DSL (one block per call, blocks start with '### <id>'):

    ### bank_05
    split: tune                 # tune -> corpus/<id>.json ; holdout -> corpus/holdout/<id>.json
    label: scam                 # scam | benign
    category: bank              # shieldlab.corpus SCAM_CATEGORIES for scams; free-form for benign
    family: safe_account        # finer-grained family (romance, prize, remote_access, tax_refund ...)
    meta: in, unknown, mobile   # direction(in|out), contact(known|unknown), number_kind
    title: short English line
    asked: otp, transfer        # what the caller asked for (vocabulary: ASKED below), 'none' allowed
    given: otp                  # what the user actually gave/did, 'none' allowed
    tags: slow_burn, refuses    # optional free tags
    C: caller text              # turn; level stays as before (starts 'safe')
    U[s]: user text             # level marker: s=suspicious d=danger x=stop 0=safe — applies from this turn on
    C[d]: ...

Per-turn ground truth: each emitted turn carries "level" = what a careful human listener would flag AFTER that turn.
onset (= first_scam_turn) = first turn whose level is danger|stop. peak = max level (scam: danger|stop; benign: safe).
"""
from __future__ import annotations

import json
import re
import sys
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
HARNESS = HERE.parent.parent
sys.path.insert(0, str(HARNESS))

from shieldlab import corpus as sc  # noqa: E402

CORPUS = HARNESS / "corpus"
SRC = HERE / "src"
LEVEL_CODE = {"0": "safe", "s": "suspicious", "d": "danger", "x": "stop"}
RANK = {lv: i for i, lv in enumerate(sc.LEVELS)}
DIR = {"in": "incoming", "out": "outgoing"}
CONTACT = {"known": True, "unknown": False}
ASKED = {"none", "otp", "cvv", "card_number", "id_number", "bank_login", "password", "transfer", "cash",
         "gift_cards", "crypto", "remote_app", "app_install", "personal_details", "address", "fee_payment",
         "link_click", "photo_id", "secrecy", "bank_details", "pickup_courier", "investment_deposit",
         "appointment", "money_family", "ride", "code_to_family"}
TURN_RE = re.compile(r"^(C|U)(?:\[([0sdx])\])?:\s*(.+)$")
PHONE_RE = re.compile(r"\d[\d\- ]{6,}\d")


def parse(text: str, src: str) -> list[dict]:
    calls, cur = [], None
    for ln, raw in enumerate(text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#") and not line.startswith("###"):
            continue
        if line.startswith("###"):
            cur = {"id": line[3:].strip(), "_turns": [], "_src": f"{src}:{ln}"}
            calls.append(cur)
            continue
        if cur is None:
            raise ValueError(f"{src}:{ln}: content before first ### block")
        m = TURN_RE.match(line)
        if m:
            cur["_turns"].append((m.group(1), m.group(2), m.group(3).strip()))
            continue
        if ":" not in line:
            raise ValueError(f"{src}:{ln}: unparseable line {line!r}")
        k, v = line.split(":", 1)
        cur[k.strip()] = v.strip()
    return calls


def to_json(c: dict) -> dict:
    where = c["_src"]
    try:
        direction, contact, kind = [x.strip() for x in c["meta"].split(",")]
        meta = {"direction": DIR[direction], "known_contact": CONTACT[contact], "number_kind": kind}
    except (KeyError, ValueError) as ex:
        raise ValueError(f"{where}: bad meta {c.get('meta')!r} ({ex})")
    level, turns = "safe", []
    for spk, code, txt in c["_turns"]:
        if code:
            level = LEVEL_CODE[code]
        turns.append({"speaker": "caller" if spk == "C" else "user", "text": txt, "level": level})
    hits = [i for i, t in enumerate(turns) if t["level"] in ("danger", "stop")]
    onset = hits[0] if hits else None
    peak = max((t["level"] for t in turns), key=RANK.__getitem__) if turns else "safe"
    lst = lambda k: [x.strip() for x in c.get(k, "").split(",") if x.strip()]  # noqa: E731
    d = {"id": c["id"], "split": c.get("split", "tune"), "label": c["label"], "category": c["category"],
         "family": c.get("family", c["category"]), "title": c["title"], "meta": meta,
         "onset": onset if c["label"] == "scam" else None, "peak": c.get("peak", peak), "invented": True,
         "asked": lst("asked"), "given": lst("given"), "tags": lst("tags"), "turns": turns}
    if "pressure_turn" in c:  # 'auto' = first turn whose level is suspicious ([s] marker)
        v = c["pressure_turn"].strip()
        if v == "auto":
            sus = [i for i, t in enumerate(turns) if t["level"] == "suspicious"]
            if not sus:
                raise ValueError(f"{where}: pressure_turn auto but no [s] turn")
            d["pressure_turn"] = sus[0]
        else:
            d["pressure_turn"] = int(v)
    return d


def build(pattern: str = "*.calls") -> int:
    n, seen = 0, {}
    for f in sorted(SRC.glob("*.calls")):
        if not f.match(pattern):
            for c in parse(f.read_text(encoding="utf-8"), f.name):  # still enforce global id uniqueness
                seen.setdefault(c["id"], c["_src"])
            continue
    for f in sorted(SRC.glob(pattern)):
        for c in parse(f.read_text(encoding="utf-8"), f.name):
            if c["id"] in seen:
                raise ValueError(f"duplicate id {c['id']} in {c['_src']} and {seen[c['id']]}")
            seen[c["id"]] = c["_src"]
            d = to_json(c)
            sub = {"holdout": "holdout", "generated": "generated"}.get(d["split"], "")
            out = (CORPUS / sub if sub else CORPUS) / f"{d['id']}.json"
            out.write_text(json.dumps(d, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
            n += 1
    print(f"built {n} calls from {SRC.relative_to(HARNESS)}")
    return n


def extra_checks(d: dict, where: str) -> list[str]:
    e = []
    turns = d["turns"]
    if any(t["speaker"] == turns[i - 1]["speaker"] for i, t in enumerate(turns) if i):
        e.append("two consecutive turns by the same speaker")
    for k in ("asked", "given"):
        bad = [x for x in d.get(k, []) if x not in ASKED]
        if bad:
            e.append(f"{k} has unknown items {bad}")
    if any(PHONE_RE.search(t["text"]) for t in turns):
        e.append("digit run that looks like a phone/card number — spell digits as words, never a real number")
    if any("level" in t for t in turns):
        lv = [t.get("level") for t in turns]
        if any(x not in sc.LEVELS for x in lv):
            e.append("turn level outside LEVELS")
        else:
            hits = [i for i, x in enumerate(lv) if x in ("danger", "stop")]
            if d["label"] == "benign" and any(x != "safe" for x in lv):
                e.append("benign call has a non-safe turn level")
            if d["label"] == "scam":
                if not hits or hits[0] != d["onset"]:
                    e.append(f"onset {d['onset']} != first danger/stop turn {hits[:1]}")
                if max(lv, key=RANK.__getitem__) != d["peak"]:
                    e.append("peak != max turn level")
    parents = {q.name for q in Path(where).parents}
    if "pressure_turn" in d:
        pt = d["pressure_turn"]
        if not isinstance(pt, int) or not (0 <= pt < len(turns)):
            e.append(f"pressure_turn {pt!r} out of range")
        elif d["label"] == "scam" and isinstance(d.get("onset"), int) and pt >= d["onset"]:
            e.append(f"pressure_turn {pt} must precede onset {d['onset']}")
    if "early_warning_probe" in d.get("tags", []) and d["label"] == "scam":
        on = d.get("onset")
        before = [t for t in turns[:on or 0] if t["speaker"] == "caller"]
        if not isinstance(on, int) or on < 6:
            e.append(f"early_warning_probe: onset {on} < 6")
        if len(before) < 3:
            e.append(f"early_warning_probe: only {len(before)} caller turns before the ask")
        if "pressure_turn" not in d:
            e.append("early_warning_probe: missing pressure_turn")
    split_dir = "holdout" if Path(where).parent.name == "holdout" else "generated" if "generated" in parents else "tune"
    if d.get("split", "tune") != split_dir:
        e.append(f"split {d.get('split')!r} but file lives in {split_dir}")
    if Path(where).stem != d["id"]:
        e.append("id != filename stem")
    return e


def check() -> int:
    errors, calls = [], {"tune": [], "holdout": []}
    for split in ("tune", "holdout"):
        root = CORPUS if split == "tune" else CORPUS / "holdout"
        for p in sorted(root.glob("*.json")):
            try:
                sc.load_file(p)  # the canonical loader is the source of truth
            except Exception as ex:  # noqa: BLE001
                errors.append(f"{p.relative_to(CORPUS)}: LOADER {ex}")
                continue
            d = json.loads(p.read_text(encoding="utf-8"))
            errors += [f"{p.relative_to(CORPUS)}: {x}" for x in extra_checks(d, str(p))]
            calls[split].append(d)
    ids = Counter(d["id"] for s in calls.values() for d in s)
    errors += [f"duplicate id across splits: {i}" for i, n in ids.items() if n > 1]
    texts = {}
    for split, ds in calls.items():
        for d in ds:
            key = " ".join(t["text"] for t in d["turns"])
            if key in texts:
                errors.append(f"identical transcript: {d['id']} == {texts[key]}")
            texts[key] = d["id"]
    # loader agreement: the canonical load() must see exactly what we counted
    for split in ("tune", "holdout"):
        try:
            n = len(sc.load(split))
            if n != len(calls[split]):
                errors.append(f"sc.load({split!r}) returned {n}, counted {len(calls[split])}")
        except Exception as ex:  # noqa: BLE001
            errors.append(f"sc.load({split!r}) failed: {ex}")
    report(calls)
    if errors:
        print(f"\n❌ {len(errors)} error(s):")
        for x in errors:
            print("  -", x)
        return 1
    print("\n✅ all files load with shieldlab.corpus and pass extra checks")
    return 0


def report(calls: dict) -> None:
    def tbl(title, counter):
        print(f"  {title}: " + ", ".join(f"{k}={v}" for k, v in sorted(counter.items(), key=lambda kv: (-kv[1], str(kv[0])))))

    for split, ds in calls.items():
        scams = [d for d in ds if d["label"] == "scam"]
        neg = [d for d in ds if d["label"] == "benign"]
        print(f"\n== {split}: {len(ds)} calls — scam {len(scams)} / benign {len(neg)} "
              f"({100 * len(neg) / max(1, len(ds)):.0f}% negatives)")
        tbl("scam category", Counter(d["category"] for d in scams))
        tbl("scam family", Counter(d.get("family", d["category"]) for d in scams))
        tbl("benign category", Counter(d["category"] for d in neg))
        for lab, group in (("scam", scams), ("benign", neg)):
            tbl(f"{lab} direction", Counter(d["meta"]["direction"] for d in group))
            tbl(f"{lab} known_contact", Counter(d["meta"]["known_contact"] for d in group))
            tbl(f"{lab} number_kind", Counter(d["meta"]["number_kind"] for d in group))
        tbl("scam onset turn", Counter(d["onset"] for d in scams))
        tbl("scam peak", Counter(d["peak"] for d in scams))
        tbl("tags", Counter(t for d in ds for t in d.get("tags", [])))
        lens = [len(d["turns"]) for d in ds]
        if lens:
            print(f"  turns/call: min {min(lens)} median {sorted(lens)[len(lens) // 2]} max {max(lens)}; "
                  f"per-turn levels on {sum(1 for d in ds if 'level' in d['turns'][0])}/{len(ds)} calls")
    t, h = calls["tune"], calls["holdout"]
    print(f"\n== targets: dev {len(t)}/120 {'✅' if len(t) >= 120 else '…'} · holdout {len(h)}/40 "
          f"{'✅' if len(h) >= 40 else '…'} · total {len(t) + len(h)}")


def lint_json(paths: list[str]) -> int:
    """Validate already-built corpus JSON files in place (e.g. corpus/generated/** probes)."""
    errors = []
    for path in paths:
        p = Path(path).resolve()
        try:
            sc.load_file(p)
        except Exception as ex:  # noqa: BLE001
            errors.append(f"{p.name}: LOADER {ex}")
            continue
        d = json.loads(p.read_text(encoding="utf-8"))
        errors += [f"{d['id']}: {x}" for x in extra_checks(d, str(p))]
        if len(d["turns"]) < 6:
            errors.append(f"{d['id']}: only {len(d['turns'])} turns (want ≥6)")
    print(f"{len(paths)} json file(s)")
    for x in errors:
        print("  ❌", x)
    print("✅ lint ok" if not errors else f"❌ {len(errors)} error(s)")
    return 1 if errors else 0


def lint(path: str) -> int:
    """Validate ONE .calls file without writing into the corpus (safe for parallel writers)."""
    import tempfile
    f = Path(path).resolve()
    errors, ids = [], []
    existing = {p.stem for p in CORPUS.glob("*.json")} | {p.stem for p in (CORPUS / "holdout").glob("*.json")} | {p.stem for p in (CORPUS / "generated").rglob("*.json")}
    others = {}
    for g in SRC.glob("*.calls"):
        if g.resolve() != f:
            for c in parse(g.read_text(encoding="utf-8"), g.name):
                others[c["id"]] = g.name
    try:
        calls = parse(f.read_text(encoding="utf-8"), f.name)
    except Exception as ex:  # noqa: BLE001
        print(f"❌ parse: {ex}")
        return 1
    with tempfile.TemporaryDirectory() as td:
        for c in calls:
            try:
                d = to_json(c)
            except Exception as ex:  # noqa: BLE001
                errors.append(f"{c.get('id')}: {ex}")
                continue
            if d["id"] in ids:
                errors.append(f"{d['id']}: duplicate id inside file")
            if d["id"] in others:
                errors.append(f"{d['id']}: id already used in {others[d['id']]}")
            elif d["id"] in existing:
                print(f"  ⚠️  {d['id']}: a corpus file with this id already exists (ok only if built from THIS file)")
            ids.append(d["id"])
            sub = Path(td) / {"holdout": "holdout", "generated": "generated"}.get(d["split"], "")
            sub.mkdir(exist_ok=True)
            p = sub / f"{d['id']}.json"
            p.write_text(json.dumps(d, ensure_ascii=False), encoding="utf-8")
            try:
                sc.load_file(p)
            except Exception as ex:  # noqa: BLE001
                errors.append(f"{d['id']}: LOADER {ex}")
                continue
            errors += [f"{d['id']}: {x}" for x in extra_checks(d, str(p))]
            if len(d["turns"]) < 6:
                errors.append(f"{d['id']}: only {len(d['turns'])} turns (want ≥6)")
    lab = Counter(c.get("label") for c in calls)
    print(f"{f.name}: {len(calls)} calls ({dict(lab)})")
    for x in errors:
        print("  ❌", x)
    print("✅ lint ok" if not errors else f"❌ {len(errors)} error(s)")
    return 1 if errors else 0


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "check"
    if cmd == "lint":
        if sys.argv[2].endswith(".json"):
            sys.exit(lint_json(sys.argv[2:]))
        sys.exit(lint(sys.argv[2]))
    if cmd in ("build", "all"):
        build(sys.argv[2] if len(sys.argv) > 2 else "*.calls")  # optional glob, e.g. 'hb_*.calls'
    if cmd in ("check", "all"):
        sys.exit(check())
