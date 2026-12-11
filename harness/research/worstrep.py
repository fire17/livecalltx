"""Per-rep FP / warnFP for a multi-rep benign run: python research/worstrep.py runs/X.jsonl [--ids-file f]"""
import json, sys, collections
f = sys.argv[1]; ids = None
if "--ids-file" in sys.argv: ids = set(open(sys.argv[sys.argv.index("--ids-file")+1]).read().split())
rows = [json.loads(l) for l in open(f) if l.strip()]
by = collections.defaultdict(dict)
for r in rows:
    if ids and r.get("id") not in ids: continue
    if r.get("label") != "benign": continue
    sc = [t.get("score") for t in r.get("reports", []) if isinstance(t.get("score"), (int, float))]
    by[r.get("rep", 0)][r["id"]] = max(sc) if sc else None
callmax = collections.defaultdict(list)
for k in sorted(by):
    d = by[k]; n = len(d)
    fp = sorted(i for i, v in d.items() if v is not None and v >= 50)
    wf = sum(1 for v in d.values() if v is not None and v >= 25)
    print(f"rep{k}: n={n} FP={len(fp)}/{n} warn={wf}/{n} fps={fp}")
    for i, v in d.items(): callmax[i].append(v)
flaky = {i: v for i, v in callmax.items() if any(x is not None and x >= 25 for x in v)}
print("per-call maxima (>=25 in any rep):"); [print(f"  {i:24s} {v}") for i, v in sorted(flaky.items())]
