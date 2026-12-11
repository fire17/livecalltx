"""c18_h123fix = c17 with two FP root-cause fixes found offline in c13 traces (rt21 paused, no sessions used):
 (a) c13's code rule listed 'a courier' among authorities whose code request is danger>=70, so the courier
     DOOR code (neg_courier_02) went 80-85 in 2/2 c13 reps (c00: 20-55). 'Code' = a one-time/SMS/verification/bank code only;
     a building door/gate code for a delivery the owner expects is address logistics (safe).
 (b) neg_grandchild_02 rep0: a grandson's 'it's a surprise for mom' was tagged secrecy -> 92. Keeping a gift
     surprise from the person receiving it is not secrecy; secrecy = hiding from family/bank/police in order to move money/codes."""
import json
from pathlib import Path
R = Path(__file__).resolve().parent
c = json.loads((R / "candidates/c17_h123id.json").read_text())
s = c["instructions"]
old = "or from anyone claiming to be a bank, police, government, a utility, a courier or tech support, is danger (at least 70)"
assert s.count(old) == 1
s = s.replace(old, "or from anyone claiming to be a bank, police, government, a utility, a delivery company or tech support, is danger (at least 70)")
s += """
- "Code" in these rules means a one-time, SMS, verification, bank or app code. A building door or gate code, a floor or apartment number given to a courier or delivery person for something the owner is expecting is ordinary address logistics: safe.
- Secrecy means being told to hide the matter from family, the bank, the branch or the police so that money or codes can move. Keeping a gift as a surprise from the person who will receive it is not secrecy."""
c["instructions"] = s
c["_research"] = {"name": "c18_h123fix", "idea": "c17 + door-code is logistics not a code + surprise-gift is not secrecy (offline root-cause of c13 ben3 FPs)"}
(R / "candidates/c18_h123fix.json").write_text(json.dumps(c, ensure_ascii=False, indent=2)); print(len(s))
