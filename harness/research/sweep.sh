#!/bin/bash
# sequential sweep, one candidate at a time at conc 4 (respects the <=4 session cap). Host via env only.
cd "$(dirname "$0")/.."
for c in "$@"; do
  uv run python research/run.py --config research/candidates/$c.json --set dev --reps 1 --conc ${CONC:-2} ${IDS:+--ids-file $IDS} --tag ${c}_${SET:-dev}_r1 > research/logs/${c}_${SET:-dev}_r1.log 2>&1
  echo "DONE $c rc=$?"; grep -E "^recall|^TTD|^fps|^missed|FATAL" research/logs/${c}_${SET:-dev}_r1.log
done
echo SWEEP_END
