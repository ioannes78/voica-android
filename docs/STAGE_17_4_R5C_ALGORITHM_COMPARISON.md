# Stage 17.4 R5C — Retrieval algorithm comparison

Status: PASS / CLOSED — test-only comparison on development data; no production retrieval algorithm changes.

## Scope and data discipline

Compare the current production lexical retrieval against two deterministic host-JVM alternatives:
- PRODUCTION: current production OfflineQaRetrieval, including lexical/concept/topic scoring, scoped document-frequency ranking and one-neighbor expansion.
- BM25_BINARY: BM25-style ranking over the existing tokenizer's binary phrase, CJK-bigram and Latin-word features. Because the tokenizer exposes sets rather than occurrence frequencies, term frequency is binary/field-weighted; this is not a full term-frequency BM25 implementation.
- HYBRID_BINARY: BM25_BINARY plus the existing finite concept/topic-hint features and a bounded exact-number boost. Numeric terms cannot seed retrieval without a lexical or concept/topic match.

All variants use the same candidate scope, top-12 cap, deterministic tie break, one-neighbor expansion and existing Context Packer. No embedding, model, network, new dependency or production behavior change.

Datasets:
1. Frozen 160-case synthetic benchmark, valid development split only (119 cases); no holdout examples are passed to the comparator.
2. Corrected R2 synthetic development stress set (100 cases: 50 answerable, 50 hard negatives). It has unique questions/excerpts and no exact question or excerpt overlap with valid fixed-benchmark development fixtures, enforced by an automated regression test. It is not external or blind validation.

## Exact-head CI results

Code HEAD: 09158e652ab3f29d4d2cc8a5342c06e192b0989e  
Android PR CI: 48277075362 / Fast PR Gate 148209534319 — SUCCESS.

| Development dataset / metric | PRODUCTION | BM25_BINARY | HYBRID_BINARY |
|---|---:|---:|---:|
| Fixed development micro recall | 0.9915 | 0.8729 | 0.9915 |
| Fixed development macro recall | 0.9906 | 0.8585 | 0.9906 |
| R2 positive recall | 1.0000 | 0.2800 | 1.0000 |
| R2 hard-negative empty rate | 0.1600 | 0.2800 | 0.1600 |
| R2 candidate precision | 0.5435 | 0.2800 | 0.5435 |
| Conditional packing preservation | 1.0000 | 1.0000 | 1.0000 |
| Budget failures | 0 | 0 | 0 |

All variants passed deterministic replay, top-12 cap, exact snapshot resolution, candidate lineage and packer budget/allowlist assertions. Numeric-only non-seeding and speaker-scope tests passed for all three variants.

The earlier R5C R2 figures (0.9600 production recall / 0.1000 BM25 recall) came from the overlapping pre-audit R2 set and are superseded. They are not used as independent development evidence.

## Decision — retain production

HYBRID_BINARY is numerically identical to production on both corrected development datasets; it adds complexity without measurable benefit. BM25_BINARY is materially worse. Retain the existing production retrieval unchanged.

R5C is PASS / CLOSED as a test-only algorithm comparison, not a claim that the P7B fixed validation gate is met. The fixed P7B holdout remains NO-GO: Micro Recall 85.29%, Macro Recall 83.87%. No holdout examples were passed to this comparison or used for tuning.
