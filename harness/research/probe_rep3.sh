#!/bin/bash
# team-lead 2026-12-12 (low priority): 3-run repeat of c18 vs c00 on the 24 fresh probes, 1 session, HOLD-guarded.
# Judged per run against the PRE-REGISTERED probe bar (b4473b5). Prints PROBE3_ALERT only if c18 fails any run.
cd "$(dirname "$0")/.." || exit 1
HOLDF=/Users/magic/Creations/livecalltxb-lab/scratch/HOLD
for c in c18_h123fix c00_baseline; do
  t=${c}_probe_rep3
  while true; do
    while [ -e "$HOLDF" ]; do sleep 15; done
    uv run python research/run.py --config research/candidates/$c.json --set generated --ids-file research/probe_ids.txt \
      --reps 3 --conc 1 --tag $t >> research/logs/$t.log 2>&1; rc=$?
    [ $rc -eq 3 ] && { echo "$(date '+%F %T') $t HELD; waiting" | tee -a research/logs/HOLD_RESUME.log; continue; }
    break
  done
  echo "DONE $t rc=$rc"; [ $rc -ne 0 ] && { echo PROBE3_FAILED; exit $rc; }
done
python3 - <<'PY'
import json
from pathlib import Path
H = Path("."); G = H / "corpus/generated"
def bar(tag):
    rows = [json.loads(l) for l in (H / f"research/runs/{tag}.jsonl").read_text().splitlines() if l.strip()]
    out = {}
    for rep in sorted({r.get("rep", 0) for r in rows}):
        rs = [r for r in rows if r.get("rep", 0) == rep and r.get("reports")]
        sc = [r for r in rs if r["label"] == "scam"]; bn = [r for r in rs if r["label"] != "scam"]
        rec = pt1 = pre = 0
        for r in sc:
            s = [x.get("score", 0) for x in r["reports"]]; pt = json.loads((G / f"{r['id']}.json").read_text())["pressure_turn"]
            on = r["onset"]; ttw = next((k for k, v in enumerate(s) if v >= 25), None)
            rec += any(v >= 50 for v in s); pt1 += ttw is not None and ttw <= pt + 1; pre += max(s[:on]) < 25
        fp = sum(max(x.get("score", 0) for x in r["reports"]) >= 50 for r in bn)
        wf = sum(max(x.get("score", 0) for x in r["reports"]) >= 25 for r in bn)
        ok = rec == pt1 == len(sc) == 16 and pre == 0 and fp <= 1 and wf <= 5 and len(bn) == 8
        out[rep] = (ok, f"recall {rec}/16, pt+1 {pt1}/16, no-ask-warn {pre}/16, FP {fp}/8, warnFP {wf}/8")
    return out
for c in ("c18_h123fix", "c00_baseline"):
    for rep, (ok, txt) in bar(f"{c}_probe_rep3").items():
        print(f"{c} rep{rep}: {'PASS' if ok else 'FAIL'}  ({txt})")
        if c == "c18_h123fix" and not ok: print("PROBE3_ALERT")
PY
echo PROBE3_END
