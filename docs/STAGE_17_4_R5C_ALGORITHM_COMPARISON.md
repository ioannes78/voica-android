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

## Results

Exact-head CI results to be appended after the candidate commit completes. These development-only results are not blind validation and cannot change the frozen holdout decision. The P7B fixed holdout remains NO-GO at Micro Recall 85.29% / Macro Recall 83.87%.

## Decision

Select an alternative only if it improves both development datasets without worsening hard-negative behavior, scope/lineage invariants, packing preservation or resource characteristics. Otherwise retain production lexical retrieval and record the comparison as a negative result. R5D resource optimization is a separate node and must preserve the selected algorithm's ranking exactly.
