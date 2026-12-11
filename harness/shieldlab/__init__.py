"""shieldlab: the Mac auto-research harness for LiveCallTX Shield (invented mock calls only)."""
from pathlib import Path

HARNESS = Path(__file__).resolve().parent.parent
REPO = HARNESS.parent
ASSETS = REPO / "app" / "src" / "main" / "assets" / "shield"
JUDGE_JSON = ASSETS / "judge.json"
RULES_JSON = ASSETS / "rules.json"          # owned by shield-app; read-only here
STUB_RULES = HARNESS / "l0" / "stub_rules.json"  # harness stub until rules.json lands
CORPUS = HARNESS / "corpus"
RUNS = HARNESS / "runs"
PROPOSALS = HARNESS / "proposals"
