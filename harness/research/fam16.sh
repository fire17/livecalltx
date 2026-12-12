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
python3 research/fam16_report.py
echo FAM16_END
