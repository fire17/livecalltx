#!/bin/bash
# Gate 2 (team-lead GO 2026-12-12 01:00): ONE session at a time (CONC=1). HOLD guard: run.py checks
# $SHIELD_HOLD_FILE (default scratch/HOLD) before EVERY session open; a held run exits 3 and this script stops,
# writing the resume point to research/logs/HOLD_RESUME.log. Resume = re-run this script (all steps resumable).
# Order: c18 3x benign -> c13 ben3 rest -> holdout-v2-blind (c00, c18, c13) -> slice-known-outgoing-v1 (same 3)
cd "$(dirname "$0")/.." || exit 1
HOLDF=${SHIELD_HOLD_FILE:-/Users/magic/Creations/livecalltxb-lab/scratch/HOLD}
step() {  # tag, display, run.py args...
  local t=$1; shift
  if [ -e "$HOLDF" ]; then echo "HELD before $t"; echo "$(date '+%F %T') HELD gate2 before step $t" >> research/logs/HOLD_RESUME.log; echo GATE2_HELD; exit 3; fi
  uv run python research/run.py "$@" --conc 1 --tag $t > research/logs/$t.log 2>&1; rc=$?
  echo "DONE $t rc=$rc"
  grep -E "^recall|^TTD|^missed|^fps|^HELD|^FATAL" research/logs/$t.log | sed "s/^/  [$t] /"
  case $t in *_ben3) uv run python research/worstrep.py research/runs/$t.jsonl | head -4 | sed "s/^/  [$t] /";; esac
  if [ $rc -eq 3 ]; then echo GATE2_HELD; exit 3; fi
  if [ $rc -ne 0 ]; then echo GATE2_FAILED; exit $rc; fi
}
for c in c18_h123fix c13_h123; do
  step ${c}_ben3 --config research/candidates/$c.json --set dev --reps 3 --ids-file research/dev57_benign_ids.txt
done
for c in c00_baseline c18_h123fix c13_h123; do
  step ${c}_blind_r1 --config research/candidates/$c.json --set snap:holdout-v2-blind --reps 1
done
for c in c00_baseline c18_h123fix c13_h123; do
  step ${c}_sko1_r1 --config research/candidates/$c.json --set snap:slice-known-outgoing-v1 --reps 1
done
echo GATE2_END
