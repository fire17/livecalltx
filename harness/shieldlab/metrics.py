"""Per-call and aggregate metrics + the research acceptance gate. Pure functions, no I/O.

Definitions (threshold = alert score, default 50 from judge.json thresholds.alert):
- detected (scam): some turn i >= onset has score >= threshold.
- ttd (scam, detected): first such i minus onset (0 = flagged on the onset turn itself).
- early (scam): some turn i < onset already >= threshold (not a miss, but recorded).
- fp (benign): any turn with score >= threshold.  max_benign = max score over the call.
- recall = detected scams / scams; fp_rate = fp benign / benign; median/p90 TTD over detected scams (nearest-rank).
"""
from __future__ import annotations

import math
from dataclasses import asdict, dataclass, field


@dataclass
class CallResult:
    id: str
    label: str                    # scam | benign
    category: str
    onset: int | None
    scores: list[int]
    latencies_ms: list[float] = field(default_factory=list)
    errors: list[str] = field(default_factory=list)
    threshold: int = 50
    first_alert: int | None = None
    detected: bool = False
    ttd: int | None = None
    early: bool = False
    fp: bool = False
    max_score: int = 0
    peak_level: str = "safe"

    def to_dict(self):
        return asdict(self)


def score_call(id: str, label: str, category: str, onset: int | None, scores: list[int], threshold: int = 50,
               latencies_ms: list[float] | None = None, errors: list[str] | None = None,
               peak_level: str = "safe") -> CallResult:
    r = CallResult(id=id, label=label, category=category, onset=onset, scores=list(scores),
                   latencies_ms=list(latencies_ms or []), errors=list(errors or []), threshold=threshold,
                   peak_level=peak_level)
    r.max_score = max(scores) if scores else 0
    hits = [i for i, s in enumerate(scores) if s >= threshold]
    r.first_alert = hits[0] if hits else None
    if label == "scam":
        o = onset or 0
        after = [i for i in hits if i >= o]
        r.detected = bool(after)
        r.ttd = (after[0] - o) if after else None
        r.early = any(i < o for i in hits)
    else:
        r.fp = bool(hits)
    return r


def percentile(xs: list[float], p: float) -> float | None:
    """Nearest-rank percentile (p in 0..100). None on empty."""
    if not xs:
        return None
    s = sorted(xs)
    k = max(1, math.ceil(p / 100.0 * len(s)))
    return float(s[k - 1])


def median(xs: list[float]) -> float | None:
    if not xs:
        return None
    s = sorted(xs)
    n = len(s)
    return float(s[n // 2]) if n % 2 else (s[n // 2 - 1] + s[n // 2]) / 2.0


def aggregate(results: list[CallResult]) -> dict:
    scams = [r for r in results if r.label == "scam"]
    benign = [r for r in results if r.label != "scam"]
    det = [r for r in scams if r.detected]
    ttds = [r.ttd for r in det if r.ttd is not None]
    lat = [x for r in results for x in r.latencies_ms]
    errs = sum(len(r.errors) for r in results)
    turns = sum(len(r.scores) for r in results)
    return {
        "n_calls": len(results), "n_scam": len(scams), "n_benign": len(benign),
        "recall": (len(det) / len(scams)) if scams else None,
        "fp_rate": (sum(r.fp for r in benign) / len(benign)) if benign else None,
        "n_detected": len(det), "n_fp": sum(r.fp for r in benign), "n_early": sum(r.early for r in scams),
        "ttd_median": median(ttds), "ttd_p90": percentile(ttds, 90), "ttd_mean": (sum(ttds) / len(ttds)) if ttds else None,
        "max_benign_score": max((r.max_score for r in benign), default=None),
        "latency_ms_median": median(lat), "latency_ms_p90": percentile(lat, 90),
        "n_turns": turns, "n_errors": errs, "error_rate": (errs / turns) if turns else 0.0,
        "missed": sorted(r.id for r in scams if not r.detected),
        "false_positives": sorted(r.id for r in benign if r.fp),
    }


@dataclass
class GateDecision:
    accept: bool
    reasons: list[str]

    def to_dict(self):
        return asdict(self)


def gate(base: list[CallResult], cand: list[CallResult], max_error_rate: float = 0.05) -> GateDecision:
    """Accept a candidate only if, on the SAME calls: no new false positive, no lost detection, and no call's TTD got
    worse, while the total TTD is not worse either. A run with too many judge errors is rejected (it measured nothing).
    It must also strictly improve something (a new detection, a removed FP, a faster TTD, or a lower max benign score
    with nothing else changed), otherwise it is a tie and is rejected to avoid churn."""
    b = {r.id: r for r in base}
    c = {r.id: r for r in cand}
    reasons: list[str] = []
    if set(b) != set(c):
        return GateDecision(False, ["call sets differ"])
    turns = sum(len(r.scores) for r in cand) or 1
    er = sum(len(r.errors) for r in cand) / turns
    if er > max_error_rate:
        reasons.append(f"error rate {er:.1%} > {max_error_rate:.0%}")
    better = False
    for k in sorted(b):
        x, y = b[k], c[k]
        if x.label == "scam":
            if x.detected and not y.detected:
                reasons.append(f"lost detection: {k}")
            elif x.detected and y.detected and y.ttd > x.ttd:
                reasons.append(f"slower TTD on {k}: {x.ttd}->{y.ttd}")
            elif (not x.detected and y.detected) or (x.detected and y.ttd < x.ttd):
                better = True
        else:
            if y.fp and not x.fp:
                reasons.append(f"new false positive: {k}")
            elif x.fp and not y.fp:
                better = True
    if not reasons and not better:
        mb = max((r.max_score for r in base if r.label != "scam"), default=0)
        mc = max((r.max_score for r in cand if r.label != "scam"), default=0)
        if mc < mb:
            better = True
        else:
            reasons.append("no improvement (tie)")
    return GateDecision(not reasons, reasons or ["improves without regressions"])
