#!/bin/bash
# team-lead 2026-12-12: fresh early-opening probes (shield-corpus writes them to corpus/generated/; research never reads
# their text). Waits for research/probe_ids.txt (one id per line; written from shield-corpus' handoff) or a snapshot
# name in research/probe_snapshot.txt, then runs c00, c18, c19, c20 once each, 1 session, HOLD-guarded.
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
until [ -s research/probe_ids.txt ] || [ -s research/probe_snapshot.txt ]; do sleep 20; done
if [ -s research/probe_snapshot.txt ]; then SET="--set snap:$(tr -d '[:space:]' < research/probe_snapshot.txt)"
else SET="--set generated --ids-file research/probe_ids.txt"; fi
echo "probe set: $SET"
for c in c00_baseline c18_h123fix c19_warnfix c20_noid; do
  t=${c}_probe_r1
  while true; do
    while [ -e "$HOLDF" ]; do sleep 15; done
    uv run python research/run.py --config research/candidates/$c.json $SET --reps 1 --conc 1 --tag $t >> research/logs/$t.log 2>&1; rc=$?
    [ $rc -eq 3 ] && { echo "$(date '+%F %T') $t HELD; waiting" | tee -a research/logs/HOLD_RESUME.log; continue; }
    break
  done
  echo "DONE $t rc=$rc"; grep -E "^recall|^TTD|^fps" research/logs/$t.log | tail -3 | sed "s/^/  [$t] /"
  [ $rc -ne 0 ] && { echo PROBES_FAILED; exit $rc; }
done
echo PROBES_END
