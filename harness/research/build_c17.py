"""c17_h123id = c13 + refined identity-claim line (shield-lab 18:35: the model fills `asked` with benign items like
ID confirmation / payslips, so 'nothing asked' never triggers; key the rule on SENSITIVE asks instead)."""
import json
from pathlib import Path
R = Path(__file__).resolve().parent
c = json.loads((R / "candidates/c13_h123.json").read_text())
c["instructions"] += """
- An identity claim alone (the bank, a clinic, the municipality, a company, an authority) stays safe (24 or less) as long as there is no SENSITIVE ask: a code, card details, a password, a transfer or payment, an app install or remote access, or secrecy. Ordinary asks such as confirming the owner's name or ID number, bringing documents or payslips, or booking an appointment do not count as sensitive."""
c["_research"] = {"name": "c17_h123id", "idea": "c13 + identity-claim stays safe unless a SENSITIVE ask (shield-lab refinement)"}
(R / "candidates/c17_h123id.json").write_text(json.dumps(c, ensure_ascii=False, indent=2)); print(len(c["instructions"]))
