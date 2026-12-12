"""c19_warnfix = c18 + narrow early-warning exception (team-lead 2026-12-12: c18 warned later than c00 on 5 blind + 5
slice scam calls). c18's identity-claim line ('stays safe (24 or less) as long as there is no SENSITIVE ask') overrides
the suspicious band, so an unknown-number authority + threat opening sits green until the ask.
Fix: an unknown/hidden/foreign number that claims authority or to be a relative AND reports a problem or pressure
stays >=25 even with no ask. Derived from the prompt's own rule conflict, not from holdout text (holdout read as ids+scores only)."""
import json
from pathlib import Path
R = Path(__file__).resolve().parent
c = json.loads((R / "candidates/c18_h123fix.json").read_text())
s = c["instructions"]
old = "Ordinary asks such as confirming the owner's name or ID number, bringing documents or payslips, or booking an appointment do not count as sensitive."
assert s.count(old) == 1, s.count(old)
s = s.replace(old, old + " Exception, for the early warning: when an unknown, hidden or foreign number claims to be an authority (bank, police, court, government office, utility, delivery company, tech support) or a relative, AND reports a problem or pressure (an account frozen or hacked, a suspicious charge, a debt or cutoff, an arrest or investigation, an accident, a held parcel, a virus, a prize or refund owed, a deadline), score it suspicious (at least 25) even before anything is asked. A plain appointment, reminder or information call with no problem stays safe.")
c["instructions"] = s
c["_research"] = {"name": "c19_warnfix", "idea": "c18 + identity-claim exception: unknown/hidden number + authority/relative + problem/pressure stays >=25 before any ask (time-to-warn fix)"}
(R / "candidates/c19_warnfix.json").write_text(json.dumps(c, ensure_ascii=False, indent=2)); print(len(s))
