"""Cycle-2 combos (from the dev57 sweep + shield-lab's 4-rep benign data):
c14_pm13 = c00 + c02 playbook + c13 precision rules + identity-claim-alone-stays-safe (shield-lab rubric line)
c15_pm13meta = c14 + c03 metadata weighting
c16_pm13lad = c14 + a GENERIC evidence ladder (no paraphrase of dev calls, unlike c04)"""
import json
from pathlib import Path
R = Path(__file__).resolve().parent
C = lambda n: json.loads((R / f"candidates/{n}.json").read_text())
base = C("c00_baseline")
B = base["instructions"]
delta = lambda n: C(n)["instructions"][len(B):]
IDENT = """
- An identity claim alone (the bank, a clinic, the municipality, a company, an authority) from an unknown number, with nothing asked and nothing given, stays safe (24 or less). Suspicion comes from what the far side asks for or pushes (codes, card details, ID, transfers, installs, secrecy, threats), not from who they say they are."""
LADDER = """

Score ladder (evidence, not topic):
- ordinary call, nothing asked beyond scheduling, address or an ordinary favour: 0-15
- unusual but unpressured (unknown authority asks you to verify details it should already have, offers you money): 25-40
- concrete threat or windfall plus pressure from an unknown authority or "relative": 50-60
- the far side asks for a code, card, ID, password, remote access, or money to an unfamiliar destination: 70-80
- the owner starts complying (reading digits, giving card numbers, installing, agreeing to transfer): 85-95
- transfer to a "safe account", cash to a courier, or secrecy from family combined with a request: 90-100"""
def mk(name, idea, parts):
    c = dict(base)
    c["instructions"] = B + "".join(parts)
    c["_research"] = {"name": name, "idea": idea}
    assert len(c["instructions"]) < 24000
    (R / f"candidates/{name}.json").write_text(json.dumps(c, ensure_ascii=False, indent=2))
    print(name, len(c["instructions"]))
p13 = delta("c13_h123") + IDENT
mk("c14_pm13", "c00 + playbook(c02) + precision rules(c13) + identity-claim-alone stays safe", [delta("c02_playbook"), p13])
mk("c15_pm13meta", "c14 + metadata weighting(c03)", [delta("c02_playbook"), delta("c03_meta"), p13])
mk("c16_pm13lad", "c14 + generic evidence score ladder (non-dev-paraphrase anchors)", [delta("c02_playbook"), p13, LADDER])
