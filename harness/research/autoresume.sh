#!/bin/bash
# Waits for scratch/HOLD to disappear, then resumes gate2 (team-lead 01:33: resume on HOLD clear, no ping needed).
# If gate2 is HELD again, loops back to waiting. Exits after GATE2_END or GATE2_FAILED.
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
while true; do
  while [ -e "$HOLDF" ]; do sleep 15; done
  echo "$(date '+%F %T') HOLD clear -> resuming gate2" | tee -a research/logs/HOLD_RESUME.log
  research/gate2.sh >> research/logs/gate2.log 2>&1; rc=$?
  [ $rc -eq 3 ] && { echo "$(date '+%F %T') gate2 HELD again; waiting"; continue; }
  echo "$(date '+%F %T') gate2 exited rc=$rc"; exit $rc
done
