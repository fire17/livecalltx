# Shield β corpus tools

All calls are **invented**. There are no real people, phone numbers, bank hotlines or victim stories in them. Digits are spelled out as Hebrew words.

```
cd harness
uv run python corpus/tools/corpus_tool.py build   # src/*.calls -> corpus/<id>.json and corpus/holdout/<id>.json
uv run python corpus/tools/corpus_tool.py check   # validates every file with shieldlab.corpus, then prints counts
uv run python corpus/tools/corpus_tool.py all     # build + check (exits nonzero on any error)
```

## Splits
- `corpus/*.json`: **dev / tune**, used for tuning prompts and thresholds.
- `corpus/holdout/*.json`: **holdout**. NEVER look at or tune on it. Report it only for final numbers.
- `corpus/generated/**`: belongs to shield-lab (adversarial generation). This tool does not touch it.

## DSL (`src/*.calls`)
```
### <id>                      # becomes the file stem; ids are unique across both splits
split: tune|holdout
label: scam|benign
category: bank|police|family_emergency|parcel_customs|tech_support|national_insurance|sms_code|investment|utility|other   (benign: free-form)
family: <finer family, e.g. safe_account, romance, prize, remote_access, code_to_family>
meta: in|out, known|unknown, mobile|landline|private|foreign|service
title: ...
asked: otp, transfer, ...      # what the caller asked for
given: none | otp, ...         # what the user actually gave
tags: slow_burn, refuses, hard_negative, ...
C: caller turn                 # [המתקשר]
U[s]: user turn                # optional level marker [0|s|d|x] = safe|suspicious|danger|stop; it applies from this turn onward
```

The JSON that gets emitted contains:
- per-turn `level`;
- `onset`: the index of the first danger or stop turn, i.e. the earliest turn where a careful human would say "this is a scam";
- `peak`: the highest level reached;
- `family`, `asked`, `given` and `tags`.

The shieldlab loader ignores these extra fields.
