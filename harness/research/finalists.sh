#!/bin/bash
# Finalist gate (team-lead order): 1) 3x on dev57 benign -> worst rep  2) 1x holdout-v2-blind (report only, never tune)
# Usage: SHIELD_RT_HOST=... research/finalists.sh c00_baseline c08_combo c02_playbook   (host via env only)
cd "$(dirname "$0")/.." || exit 1
for c in "$@"; do
  t=${c}_ben3
  uv run python research/run.py --config research/candidates/$c.json --set dev --reps 3 --conc ${CONC:-2} --ids-file research/dev57_benign_ids.txt --tag $t > research/logs/$t.log 2>&1
  echo "DONE $t rc=$?"; uv run python research/worstrep.py research/runs/$t.jsonl | sed "s/^/  [$c] /"
done
for c in "$@"; do
  t=${c}_blind_r1
  uv run python research/run.py --config research/candidates/$c.json --set snap:holdout-v2-blind --reps 1 --conc ${CONC:-2} --tag $t > research/logs/$t.log 2>&1
  echo "DONE $t rc=$?"; grep -E "^recall|^TTD|^missed|^fps" research/logs/$t.log | sed "s/^/  [$c] /"
done
echo FINALISTS_END
