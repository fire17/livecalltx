#!/bin/bash
# team-lead 2026-12-12 (pre-authorised): ONLY if c20 ties c18 at 0/8 neg_ident warnFP on the probes, run c20 on
# dev57 (1 rep) + ben3 (3 reps) for the rule-4 tie-break. 1 session, HOLD-guarded. Otherwise skip.
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
until grep -q "PROBES_END\|PROBES_FAILED" research/logs/probes.out 2>/dev/null; do sleep 15; done
grep -q PROBES_FAILED research/logs/probes.out && { echo TIEBREAK_SKIPPED_probes_failed; exit 1; }
wf=$(python3 - <<'PY'
import json
from pathlib import Path
rs=[json.loads(l) for l in Path("research/runs/c20_noid_probe_r1.jsonl").read_text().splitlines()]
print(sum(1 for r in rs if r["label"]!="scam" and r.get("reports") and max(x.get("score",0) for x in r["reports"])>=25))
PY
)
echo "c20 neg_ident warnFP = $wf/8"
[ "$wf" != "0" ] && { echo "TIEBREAK_SKIPPED (no tie with c18 at 0/8)"; exit 0; }
step() { local t=$1; shift
  while true; do
    while [ -e "$HOLDF" ]; do sleep 15; done
    uv run python research/run.py --config research/candidates/c20_noid.json "$@" --conc 1 --tag $t >> research/logs/$t.log 2>&1; rc=$?
    [ $rc -eq 3 ] && { echo "$(date '+%F %T') $t HELD; waiting" | tee -a research/logs/HOLD_RESUME.log; continue; }
    echo "DONE $t rc=$rc"; grep -E "^recall|^TTD|^fps" research/logs/$t.log | tail -3 | sed "s/^/  [$t] /"; return $rc
  done; }
step c20_noid_dev57_r1 --set dev --reps 1 --ids-file research/dev57_ids.txt || { echo TIEBREAK_FAILED; exit 1; }
step c20_noid_ben3 --set dev --reps 3 --ids-file research/dev57_benign_ids.txt || { echo TIEBREAK_FAILED; exit 1; }
uv run python research/worstrep.py research/runs/c20_noid_ben3.jsonl | head -4 | sed "s/^/  [c20_ben3] /"
echo TIEBREAK_END
