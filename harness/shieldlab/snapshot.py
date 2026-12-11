"""Freeze / verify corpus snapshots. Every gate comparison runs on a NAMED snapshot (team-lead decision 2026-12-11).

  uv run python -m shieldlab.snapshot make dev-v1 --ids-file research/dev57_ids.txt --note "..."
  uv run python -m shieldlab.snapshot make holdout-v1 --set holdout
  uv run python -m shieldlab.snapshot verify dev-v1
  uv run python -m shieldlab.run --judge rt21 --set snap:dev-v1
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from .corpus import SNAPSHOTS, SnapshotError, load, load_snapshot, make_snapshot


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="shieldlab.snapshot", description=__doc__,
                                 formatter_class=argparse.RawTextHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    mk = sub.add_parser("make")
    mk.add_argument("name")
    mk.add_argument("--set", default="dev")
    mk.add_argument("--ids-file", type=Path)
    mk.add_argument("--note", default="")
    mk.add_argument("--force", action="store_true", help="overwrite an existing snapshot (normally: never)")
    vf = sub.add_parser("verify")
    vf.add_argument("name")
    a = ap.parse_args(argv)

    if a.cmd == "verify":
        try:
            calls = load_snapshot(a.name)
        except SnapshotError as e:
            print(f"FAIL {e}", file=sys.stderr)
            return 1
        print(f"OK {a.name}: {len(calls)} calls intact")
        return 0

    out = SNAPSHOTS / f"{a.name}.json"
    if out.exists() and not a.force:
        print(f"{out} exists; snapshots are frozen (use a new name, e.g. -v2)", file=sys.stderr)
        return 2
    calls = load(a.set)
    if a.ids_file:
        want = [x.strip() for x in a.ids_file.read_text(encoding="utf-8").split() if x.strip()]
        have = {c.id: c for c in calls}
        missing = [i for i in want if i not in have]
        if missing:
            print(f"ids not in set {a.set}: {missing}", file=sys.stderr)
            return 2
        calls = [have[i] for i in want]
    snap = make_snapshot(a.name, calls, a.note)
    SNAPSHOTS.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(snap, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    print(f"wrote {out}: {snap['n']} calls ({snap['n_scam']} scam / {snap['n_benign']} benign)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
