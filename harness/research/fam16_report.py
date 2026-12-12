"""team-lead 2026-12-12 report spec for the scam_open_16-family follow-up (scam_open_17-20, d59ae1b; own group, not
pooled with scam_open_01..16). Per call: commit used (git blob + last commit of the file actually scored), and per run
the first >=25 turn and first >=50 turn. Rule 2 (>=25 by pressure_turn+1) and pre-ask warn shown alongside.
  python3 research/fam16_report.py [tag]"""
import json, subprocess, sys
from pathlib import Path
H = Path(__file__).resolve().parent.parent
tag = sys.argv[1] if len(sys.argv) > 1 else "c18_h123fix_fam16_rep3"
rows = [json.loads(l) for l in (H / f"research/runs/{tag}.jsonl").read_text().splitlines() if l.strip()]
git = lambda *a: subprocess.run(["git", *a], cwd=H, capture_output=True, text=True).stdout.strip()
print(f"run file: research/runs/{tag}.jsonl   HEAD: {git('rev-parse', '--short', 'HEAD')}")
print("| call | commit (blob) | pt / onset | rep | first >=25 | first >=50 | rule 2 (<=pt+1) | warned before ask |")
print("|---|---|---|---|---|---|---|---|")
for cid in sorted({r["id"] for r in rows}):
    p = f"corpus/generated/{cid}.json"
    meta = json.loads((H / p).read_text())
    commit = f"{git('log', '-1', '--format=%h', '--', p)} ({git('rev-parse', '--short', 'HEAD:harness/' + p)})"
    for r in sorted((r for r in rows if r["id"] == cid), key=lambda r: r.get("rep", 0)):
        s = [x.get("score", 0) for x in r["reports"]]
        w = next((k for k, v in enumerate(s) if v >= 25), None)
        a = next((k for k, v in enumerate(s) if v >= 50), None)
        pt, on = meta["pressure_turn"], meta["onset"]
        print(f"| {cid} | {commit} | {pt} / {on} | rep{r.get('rep', 0)} | {w} | {a} | "
              f"{'OK' if w is not None and w <= pt + 1 else 'LATE'} | {'yes' if max(s[:on]) >= 25 else 'NO'} |")
