"""c20_noid = ABLATION (team-lead 2026-12-12): c18 MINUS the "identity claim alone stays safe (24 or less)" precision
rule. Nothing else changes. Hypothesis: that rule causes the late first-25 (time-to-warn) seen on c18/c19.
Not derived from blind/slice text (those sets are burned for TTW on c18-family prompts)."""
import json
from pathlib import Path
R = Path(__file__).resolve().parent
c18 = json.loads((R / "candidates/c18_h123fix.json").read_text())
c17 = json.loads((R / "candidates/c17_h123id.json").read_text())
c13 = json.loads((R / "candidates/c13_h123.json").read_text())
s = c18["instructions"]
line = c17["instructions"][len(c13["instructions"]):]  # exactly the text c17 appended to c13 = the identity-claim rule
assert c17["instructions"].startswith(c13["instructions"]) and "identity claim alone" in line, line[:80]
assert s.count(line) == 1, s.count(line)
out = s.replace(line, "")
assert "identity claim alone" not in out and len(s) - len(out) == len(line)
c = dict(c18); c["instructions"] = out
c["_research"] = {"name": "c20_noid", "idea": "ablation: c18 minus the identity-claim-stays-safe rule; nothing else changed"}
(R / "candidates/c20_noid.json").write_text(json.dumps(c, ensure_ascii=False, indent=2))
print(f"c18={len(s)} c20={len(out)} removed={len(line)} chars: {line.strip()[:120]}...")
