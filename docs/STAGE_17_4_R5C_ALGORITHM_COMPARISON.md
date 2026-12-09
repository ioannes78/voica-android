# Stage 17.4 R5C — Retrieval algorithm comparison

Status: IMPLEMENTED / EXACT-HEAD CI PENDING. Test-only experiment; no production retrieval algorithm changes.

## Scope and data discipline

Compare the current production lexical retrieval against two deterministic host-JVM alternatives:
- PRODUCTION: current production OfflineQaRetrieval, including lexical/concept/topic scoring, scoped document-frequency ranking and one-neighbor expansion.
- BM25_BINARY: BM25-style ranking over the existing tokenizer's binary phrase, CJK-bigram and Latin-word features. Because the tokenizer exposes sets rather than occurrence frequencies, term frequency is binary/field-weighted; this is explicitly not a full term-frequency BM25 implementation.
- HYBRID_BINARY: BM25_BINARY plus the existing finite concept/topic-hint features and a bounded exact-number boost. Numeric terms cannot seed retrieval without a lexical or concept/topic match.

All variants use the same candidate scope, top-12 cap, deterministic tie break, one-neighbor expansion and existing Context Packer. No embedding, model, network, new dependency or production behavior change.

Datasets:
1. Frozen 160-case synthetic benchmark, development split only (expected 119 valid cases; no holdout examples are passed to the comparator).
2. Independently authored 100-case R2 development corpus (50 answerable and 50 hard negatives).

Metrics: micro/macro candidate recall, all-gold hit rate, top-1, MRR, candidate precision, negative empty rate, packed recall, conditional preservation and budget failures. Per-category metrics are diagnostic. Hard invariants cover deterministic ranking, source/ref integrity, candidate cap, packing allowlist/budget, numeric-only non-seeding and speaker scope.

## Results — exact-head CI

Candidate commit: 7a40d7fa747fe6c27dd93e926c377bbe41accd1f  
Android PR CI: 48215003369 SUCCESS; Fast PR Gate: 148000458120 SUCCESS.

| Development dataset / metric | PRODUCTION | BM25_BINARY | HYBRID_BINARY |
|---|---:|---:|---:|
| Fixed development micro recall | 0.9915 | 0.8729 | 0.9915 |
| Fixed development macro recall | 0.9906 | 0.8585 | 0.9906 |
| R2 development positive recall | 0.9600 | 0.1000 | 0.9600 |
| R2 hard-negative empty rate | 0.1600 | 0.2800 | 0.1600 |
| R2 candidate precision | 0.5333 | 0.1220 | 0.5333 |
| Conditional packing preservation | 1.0000 | 1.0000 | 1.0000 |
| Budget failures | 0 | 0 | 0 |

All variants passed deterministic replay, top-12 cap, exact snapshot resolution, candidate lineage and packer budget/allowlist assertions. Numeric-only non-seeding and speaker-scope tests passed for all three variants.

The benchmark comparator consumes only the 119 valid fixed-development fixtures and the independently authored 100-case R2 development corpus. No frozen holdout fixture is passed to this comparator. These synthetic development results are not blind validation.

## Decision — retain production

PRODUCTION and HYBRID_BINARY are numerically identical on both datasets; the hybrid adds complexity without measurable benefit. BM25_BINARY is substantially worse on the independently authored R2 corpus. Retain the existing production retrieval unchanged. R5C is PASS / CLOSED as a test-only algorithm comparison, not a claim that the P7B quality gate is met.

The P7B fixed holdout remains NO-GO: Micro Recall 85.29% and Macro Recall 83.87%. R5D resource optimization is separate and must preserve the selected production algorithm's exact ranking, scope, tie order, neighbor behavior and evidence lineage.
