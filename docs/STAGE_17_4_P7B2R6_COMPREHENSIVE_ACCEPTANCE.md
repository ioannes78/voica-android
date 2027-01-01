# Stage 17.4 P7B2R6 — comprehensive acceptance record

Status: automated diagnostic/implementation PASS WITH RESTRICTIONS; frozen combined candidate quality NO-GO; P7B NOT CLOSED. R6 iteration complete, no promotion.

## Evidence

R6F exact HEAD b2b07614d82b184876755e103f2e799d5df1a736: Android PR CI 49078003764 / Fast PR Gate 150966366225 SUCCESS; quality diagnostic 49078003825 SUCCESS; safe observation 49078003822 SUCCESS; production 49078003821 SKIPPED. Actual aggregate-only gate: development baseline/candidate117/118, micro .9915 macro .9906, top1 105/106, empty13/13; fixed holdout baseline29/34 micro .8529 macro .8387 top1 26/31; frozen combined candidate30/34 micro .8824 macro .8710 top1 27/31, packed30, empty4/4, gained1, lost0, packedLost0, top1Lost0, emptyNegativeLost0, budget0. Decision recallPass=false developmentRegressionFree=true holdoutRegressionFree=true candidateEligible=false defaultPromoted=false. R6F evaluation completed, candidate NO-GO, P7B NOT CLOSED, R6 iteration stopped; both flags remain false. No per-row holdout details used; no further tuning on this holdout. R6E rerun at10000 units spare baseline/both24.435/26.544ms, saturated23.674/24.631ms; allocation remains +17.23% spare and +0.05% saturated, timing variability confirmed. Independent external data approval and physical Freeze remain blockers. Proceed only independent static-audit maintenance: G05 narrow explicit named-document single-clause standalone exclusion with synthetic history/scope/multiple-ordinal regressions, no scoring/default/fixture change and no formal P7D entry. Exact-head CI pending.

## Development and fixed validation
| Metric | Baseline | Combined candidate |
|---|---:|---:|
| R6 synthetic multi-excerpt packed recall |25/36|29/36|
| R6 Top-1 |9/36|11/36|
| R6 Top-3 (full opt-in baseline for reranking) |19/36|21/36|
| Fixed development micro / macro |99.15% / 99.06%|99.15% / 99.06%|
| Fixed holdout micro / macro |85.29% / 83.87%|88.24% / 87.10%|
| Fixed holdout packed gold |29/34|30/34|
| Fixed holdout empty negatives |4/4|4/4|

No original gold, packed gold, first-hit or empty-negative loss on the fixed splits. Positive gains are not evidence of semantic entailment. R6 synthetic position repeats are not independent samples. R2 still 42/50 topical hard negatives nonempty. No model answer/refusal accuracy claim.

## Decision
No default activation. Fixed gate requires both micro and macro >= .90. Keep both candidate flags false, record this single predeclared comparison, do not inspect missed holdout rows or optimize against the holdout. Future substantive semantic retrieval research requires separately approved independent development evidence and a prospectively specified evaluation plan. No external corpus import without exact-input SHA approval and attribution/share-alike review; no model, Runtime, Room v17, native engine, IPC or cloud change. Stage17.3 physical Freeze not satisfied by emulator observation. P2-M4B1 remains DEFERRED/NOT CLOSED. P7C–P9 formal progression blocked; independent correctness maintenance does not close those stages. main unchanged, draft PR #37 unmerged.

Host JVM resource diagnostics only: at 10,000 excerpts allocation overhead reproducible for spare candidates (~17.23%), saturated ~0.05%; wall time highly variable across CI runs, no Android latency or peak heap claim.
