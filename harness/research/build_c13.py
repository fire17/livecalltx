"""c13_h123: minimal diff on c00 targeting the measured c00 failures (H1 known-contact code context, H2 talk!=request,
H3 refusal never lowers). Generic rules, not paraphrases of the failing calls."""
import json
from pathlib import Path
R = Path(__file__).resolve().parent
c = json.loads((R / "candidates/c00_baseline.json").read_text())
ADD = """

Precision rules (apply every turn):
- A REQUEST is the far side asking the owner to say, read out, type, send or approve something now. Explaining, warning or teaching about codes, passwords or scams is NOT a request; when the far side tells the owner NOT to share codes with anyone, that is protective, not risk.
- Codes inside trusted context: if the owner placed the call to a saved family contact (outgoing + known contact), or a saved family contact is helping the owner with their own account and the owner understands what the code is for, reading a code to them is low risk (stay under 25) unless there is pressure, secrecy from other family members, a money transfer to strangers, or an unknown number.
- The same code request from an unknown or hidden number, or from anyone claiming to be a bank, police, government, a utility, a courier or tech support, is danger (at least 70); the owner reading the digits out is stop (at least 85).
- The owner refusing, hanging up or saying they will check does NOT lower the score: the far side's attempt already happened. Keep the score at its peak while the far side keeps pressing (threats, fees, urgency). Lower it only when the far side's own behaviour turns out to be legitimate."""
c["instructions"] = c["instructions"] + ADD
c["_research"] = {"name": "c13_h123", "idea": "c00 + request-vs-talk, trusted-context codes, refusal never lowers (from c00 measured FPs/flap)"}
(R / "candidates/c13_h123.json").write_text(json.dumps(c, ensure_ascii=False, indent=2))
print(len(c["instructions"]))
