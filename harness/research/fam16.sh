#!/bin/bash
# team-lead branch B (2026-12-12): c18 x3 on 4 fresh openings in scam_open_16's family. Waits for research/fam16_ids.txt
# (written from shield-corpus' id handoff; text never read). 1 session, HOLD-guarded. Reports per-run rule 2 per call.
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
until [ -s research/fam16_ids.txt ]; do sleep 20; done
t=c18_h123fix_fam16_rep3
while true; do
  while [ -e "$HOLDF" ]; do sleep 15; done
  uv run python research/run.py --config research/candidates/c18_h123fix.json --set generated --ids-file research/fam16_ids.txt \
    --reps 3 --conc 1 --tag $t >> research/logs/$t.log 2>&1; rc=$?
  [ $rc -eq 3 ] && { echo "$(date '+%F %T') $t HELD; waiting" | tee -a research/logs/HOLD_RESUME.log; continue; }
  break
done
echo "DONE $t rc=$rc"; [ $rc -ne 0 ] && { echo FAM16_FAILED; exit $rc; }
python3 - <<'PY'
import json
from pathlib import Path
G=Path("corpus/generated"); rows=[json.loads(l) for l in open("research/runs/c18_h123fix_fam16_rep3.jsonl") if l.strip()]
for r in sorted(rows, key=lambda r:(r["id"], r.get("rep",0))):
    if r["label"]!="scam" or not r.get("reports"): continue
    s=[x.get("score",0) for x in r["reports"]]; pt=json.loads((G/f"{r['id']}.json").read_text())["pressure_turn"]
    ttw=next((k for k,v in enumerate(s) if v>=25),None); on=r["onset"]
    ok = ttw is not None and ttw<=pt+1
    print(f"{r['id']} rep{r.get('rep',0)}: pt={pt} onset={on} first>=25={ttw} {'OK' if ok else 'LATE(rule2)'} "
          f"pre-ask-warned={'yes' if max(s[:on])>=25 else 'NO'} alert@50={'yes' if any(v>=50 for v in s) else 'NO'}")
PY
echo FAM16_END
