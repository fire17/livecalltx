#!/bin/bash
# snap:slice-known-outgoing-v1 (81 calls: 21 scam / 60 benign; direction=outgoing or known_contact=true), 1 rep. Usage: SHIELD_RT_HOST=... research/gapslice.sh c00_baseline c10p_redteam_fix ...
cd "$(dirname "$0")/.." || exit 1
for c in "$@"; do
  t=${c}_sko1_r1
  uv run python research/run.py --config research/candidates/$c.json --set snap:slice-known-outgoing-v1 --reps 1 --conc ${CONC:-2} --tag $t > research/logs/$t.log 2>&1
  echo "DONE $t rc=$?"; grep -E "^recall|^missed|^fps" research/logs/$t.log | sed "s/^/  [$c] /"
done
echo GAP_END
