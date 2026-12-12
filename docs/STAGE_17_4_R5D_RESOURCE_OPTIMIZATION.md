# Stage 17.4 R5D — Retrieval resource optimization

Status: PASS / CLOSED — exact ranking parity and measured Host JVM resource improvement.

## Selected algorithm and implementation

R5C retained the existing production lexical retrieval. BM25_BINARY was materially worse on the independently authored R2 development set; HYBRID_BINARY was identical to production. R5D therefore optimizes execution and transient allocations without changing scoring policy.

The final implementation:
1. Uses a specialized tokenizer projection to extract only query-matching CJK bigrams, Latin words, numbers, concepts and directional topic hints directly from each normalized excerpt.
2. Avoids materializing full document vocabulary sets for each candidate.
3. Retains a bounded top-K seed list with the same integer score descending / snapshot index ascending ordering.
4. Resolves immediate neighbors directly from the immutable snapshot using the same speaker/time scope predicate.
5. Preserves follow-up claim anchors, direct/contextual score composition, numeric-only guard, candidate cap, neighbor order, source identity and Context Packer contract.

Two intermediate approaches were measured and rejected before the final direct projection: retaining full tokenizer features plus set projections increased allocation ~4.4%; bitset projections improved latency but reduced allocation only ~0.4–0.9%. Both passed exact parity. The final direct tokenizer projection removed full document feature materialization.

## Regression oracle and exact-head CI

Final candidate: 3fd85e8c168a1827127d08edeccc6bae3d78e765  
Android PR CI: 48220036431 SUCCESS; Fast PR Gate: 148017573219 SUCCESS.  
Stage 17.3 Quality Diagnostic APK: 48220036289 SUCCESS.  
Production Gate: 48220036272 SKIPPED (not counted as a pass).

A frozen test-only copy of the pre-R5D implementation was compared with the optimized implementation across:
- 119 fixed-benchmark development fixtures;
- 100 independently authored R2 development fixtures;
- 36 ranking-competition positions;
- follow-up history, speaker and time scopes;
- synthetic recordings with 100, 500, 1,000, 5,000 and 10,000 units.

Exact ordered evidence refs matched for topK 1/3/12 and neighbor radius 0/1. Existing packer lineage, allowlist and budget tests remained green. No holdout rows were used for tuning or resource comparison.

## Host JVM resource measurements

Five timed samples per scale. Allocated bytes are per-thread allocations during one retrieval call, not retained heap or peak memory.

| Units | Reference median ms | Optimized median ms | Reference allocated bytes | Optimized allocated bytes | Allocation reduction |
|---:|---:|---:|---:|---:|---:|
| 100 | 6.719 | 3.185 | 1,305,616 | 575,640 | 55.9% |
| 500 | 12.515 | 10.365 | 6,528,544 | 2,837,544 | 56.5% |
| 1,000 | 24.928 | 17.759 | 12,994,224 | 5,212,456 | 59.9% |
| 5,000 | 103.112 | 47.674 | 64,632,952 | 26,081,656 | 59.6% |
| 10,000 | 210.153 | 89.915 | 129,303,584 | 52,168,336 | 59.7% |

Wall-time reduction ranged from 17.2% to 57.2%. These measurements are host-JVM diagnostics and do not establish Android device peak memory, battery use, thermal behavior or end-to-end recording performance.

## Decision

R5D PASS / CLOSED. The existing production retrieval algorithm is retained with exact ordered-ref parity and materially lower host allocation/latency. No Room v17, model, Runtime, native, UI, network or dependency changes. Stage 17.3 real-device Freeze remains a prerequisite for Stage 17.4 physical acceptance.
