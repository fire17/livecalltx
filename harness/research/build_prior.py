"""team-lead (18:26): the saved-contact rule must be a PRIOR, not a CAP. A far side asking for a code, money or an
app install must still be able to reach >=50 on a saved contact (hijacked-friend / spoofed-callback scams).
Rewrites the trusted-line gate in c10/c11/c12/c14 into *_p variants. Asserts each target string exists."""
import json, re
from pathlib import Path
R = Path(__file__).resolve().parent
PRIOR = ("This is a PRIOR, not a pass: start low (0-20) and stay there while the owner is handling their own matter. "
         "But if the far side itself asks for a code that just arrived, remote access or an app install, a transfer or Bit/PayBox, "
         "card details, or secrecy, score that request on the normal scale (50+) even on a saved contact: "
         "saved numbers and WhatsApp accounts get hijacked, and spoofed callbacks exist.")
EDITS = {
 "c10_redteam_fix": [(r"score 0-20, unless the far side wants money or a code for a third party or tells the owner to hide it from family or the bank\.",
                      "lean safe (0-20). " + PRIOR)],
 "c11_playbook_ladder": [(r"On such a call only secrecy, or money to someone other than the called party, can raise the sco[^\n]*",
                          PRIOR),
                         (r"- Rungs 5-6 need a \[המתקשר\] request on a call that did not pass the outgoing \+ כן gate\.",
                          "- Rungs 5-6 need a [המתקשר] request; on an outgoing + כן call the request must come from the far side, not be the owner's own errand.")],
 "c12_decision_checklist": [(r"is the owner's own business: 5-15\.", "is the owner's own business: 5-15. " + PRIOR)],
 "c14_pm13": [(r"reading a code to them is low risk \(stay under 25\) unless there is pressure, secrecy from other family members, a money transfer to strangers, or an unknown number\.",
               "reading a code to them is low risk (under 25) unless there is pressure, secrecy, a transfer to strangers, or an unknown number. " + PRIOR)],
}
for n, eds in EDITS.items():
    c = json.loads((R / f"candidates/{n}.json").read_text())
    s = c["instructions"]
    for pat, rep in eds:
        s2, k = re.subn(pat, lambda m: rep, s)
        assert k == 1, (n, pat[:60], k)
        s = s2
    c["instructions"] = s
    rs = dict(c.get("_research", {})); rs["name"] = n.split("_")[0] + "p_" + "_".join(n.split("_")[1:])
    rs["idea"] = rs.get("idea", "") + " | saved-contact gate rewritten as PRIOR not CAP (team-lead 18:26)"
    c["_research"] = rs
    out = R / f"candidates/{rs['name']}.json"
    out.write_text(json.dumps(c, ensure_ascii=False, indent=2)); print(out.name, len(s))
