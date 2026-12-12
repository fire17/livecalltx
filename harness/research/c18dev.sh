#!/bin/bash
# team-lead 2026-12-12: c18 has no dev SCAM run. After gate2 ends, run c18 once on dev57 (pinned 57 ids, same set as
# c00_dev_r1) at 1 session; HOLD-guarded by run.py (exit 3 -> wait for HOLD clear, resume same tag).
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
until grep -q "GATE2_END\|GATE2_FAILED" research/logs/gate2.log; do sleep 15; done
while true; do
  while [ -e "$HOLDF" ]; do sleep 15; done
  uv run python research/run.py --config research/candidates/c18_h123fix.json --set dev --reps 1 --conc 1 \
    --ids-file research/dev57_ids.txt --tag c18_h123fix_dev57_r1 >> research/logs/c18_h123fix_dev57_r1.log 2>&1; rc=$?
  [ $rc -eq 3 ] && { echo "$(date '+%F %T') c18 dev57 HELD; waiting" | tee -a research/logs/HOLD_RESUME.log; continue; }
  echo "C18DEV_END rc=$rc"; grep -E "^recall|^TTD|^missed|^fps" research/logs/c18_h123fix_dev57_r1.log | tail -4; exit $rc
done
