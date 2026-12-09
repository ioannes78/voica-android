# Stage 17.4 R5D — Retrieval resource optimization

Status: BITSET FOLLOW-UP IMPLEMENTED / EXACT-HEAD CI PENDING. The first query-set projection passed exact parity but increased measured per-thread allocation by approximately 4.4%; see progress log. This follow-up removes per-document HashSet projection allocations.

## Selected algorithm

R5C retained the existing production lexical retrieval. BM25_BINARY was materially worse on the independently authored R2 development set; HYBRID_BINARY was identical to production. R5D therefore optimizes allocations and ranking work without changing scoring policy.

## Implementation

1. Replace retained full per-document tokenizer feature sets with query-projected features only: phrase-hit count and matched query bigram/word/number/concept/topic features.
2. Build the same within-scope query-feature document-frequency weights from projected matches.
3. Keep only the best top-K scored seeds during one pass, ordered by the same descending integer score and ascending snapshot index comparator; avoid full seed sorting.
4. Resolve immediate neighbors directly from the immutable snapshot with the same speaker/time scope predicate; avoid an eligible-index map.
5. Keep follow-up claim anchors, direct/contextual score composition, numeric-only guard, cap, neighbor order, source identity and Context Packer contract unchanged.

## Regression oracle

A test-only frozen copy of the pre-R5D implementation is compared against the optimized implementation across:
- 119 fixed-benchmark development fixtures;
- 100 independently authored R2 development fixtures;
- 36 ranking-competition positions;
- follow-up history, speaker and time scopes;
- synthetic recordings with 100, 500, 1,000, 5,000 and 10,000 units.

Compare exact ordered evidence refs for topK 1/3/12 and neighbor radius 0/1 where applicable. Measure host-JVM median wall time and optional per-thread allocated bytes; no flaky timing threshold. Allocation measurements are host diagnostics, not Android peak-memory measurements.

## Acceptance

Exact output parity is mandatory. Packer lineage, allowlist and budget remain mandatory. Report before/after measurements at each scale. No Room v17, model, Runtime, native, UI, network or dependency changes. No holdout tuning. Physical acceptance remains blocked on Stage 17.3 Freeze.
