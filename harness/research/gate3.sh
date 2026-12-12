#!/bin/bash
# gate3 (team-lead 2026-12-12): re-gate c19_warnfix after c18's dev57 run. 1 session; HOLD-guarded (run.py exit 3 ->
# wait for HOLD clear, resume same tag). Steps: dev57 full (scam recall/TTD/TTW + benign) -> 3x benign -> blind -> slice.
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
until grep -q "C18DEV_END" research/logs/c18dev.out 2>/dev/null; do sleep 15; done
step() { local t=$1; shift
  while true; do
    while [ -e "$HOLDF" ]; do sleep 15; done
    uv run python research/run.py --config research/candidates/c19_warnfix.json "$@" --conc 1 --tag $t >> research/logs/$t.log 2>&1; rc=$?
    [ $rc -eq 3 ] && { echo "$(date '+%F %T') $t HELD; waiting" | tee -a research/logs/HOLD_RESUME.log; continue; }
    echo "DONE $t rc=$rc"; grep -E "^recall|^TTD|^missed|^fps" research/logs/$t.log | tail -4 | sed "s/^/  [$t] /"; return $rc
  done; }
step c19_warnfix_dev57_r1 --set dev --reps 1 --ids-file research/dev57_ids.txt || { echo GATE3_FAILED; exit 1; }
step c19_warnfix_ben3 --set dev --reps 3 --ids-file research/dev57_benign_ids.txt || { echo GATE3_FAILED; exit 1; }
uv run python research/worstrep.py research/runs/c19_warnfix_ben3.jsonl | head -4 | sed "s/^/  [c19_ben3] /"
step c19_warnfix_blind_r1 --set snap:holdout-v2-blind --reps 1 || { echo GATE3_FAILED; exit 1; }
step c19_warnfix_sko1_r1 --set snap:slice-known-outgoing-v1 --reps 1 || { echo GATE3_FAILED; exit 1; }
echo GATE3_END
