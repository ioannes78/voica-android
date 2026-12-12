# P7B2R2 — De-overlapped synthetic Chinese development corpus

This is an authored synthetic development stress set, not an external corpus, blind validation set, or evidence of real-world generalization. It is separate from the frozen 160-case P7B benchmark holdout.

## Data-overlap audit and correction

An audit against valid fixed-benchmark development fixtures at base HEAD c5ef86305a5d472748fb67ce534a33d17b9b3ce0 found that the original R2 set was not independent as previously described:
- 14 exact excerpt/question pairs overlapped;
- 15 excerpt strings overlapped;
- 17 questions overlapped;
- two positive questions were duplicated within R2;
- one hard-negative question overlapped a fixed development question.

The corrected R2 set replaces 19 rows: 15 overlapping positive rows, two duplicated positive-question rows, one overlapping hard-negative row, and one ambiguous positive example that conflated generic contract renewal with a lease. Counts remain 100 cases: 50 answerable and 50 hard negatives (25 alias-collision, 25 context-mismatch).

A regression test now requires:
- 100 unique R2 questions and 100 unique R2 excerpts;
- no exact question or excerpt overlap with valid fixed-benchmark development fixtures.

This is an exact-text/question de-overlap check only. It does not prove semantic independence, external authorship, or blindness. The set remains synthetic development data and must not be described as an external holdout.

## Semantic annotation boundary

The old positive pair “文件需主管签字” / “材料谁批准” was replaced because signature is not universally equivalent to approval. The fixed benchmark's paraphrase-15 label remains unchanged and is not used to add a signature→approval synonym. The old generic-contract-renewal / lease pair was also replaced: renewal of an unspecified contract does not establish that it is a lease.

The lexical dictionary adds 租约 to the explicit lease concept group alongside 租赁, with a positive lease-evidence test and a negative generic-contract-renewal test. It does not map generic 续约 to 租约.

## Corrected exact-head results

Code HEAD: 09158e652ab3f29d4d2cc8a5342c06e192b0989e  
Android PR CI: 48277075362 / Fast PR Gate 148209534319 — SUCCESS.

- Python importer: 5/5 unit tests; original synthetic CLI smoke 16 rows, deterministic, disjoint, valid spans and license gate.
- Kotlin synthetic cross-language smoke: development 8/8 and synthetic holdout 8/8 coverable/retrieved/packed.
- R2 production retrieval: 50/50 positive recall; hard-negative empty rate 8/50 = 16%; 42/50 hard negatives returned topical candidates; candidate precision 50/92 = 54.35%; packing budget failures 0.
- R5C production vs BM25_BINARY vs HYBRID_BINARY results are archived in STAGE_17_4_R5C_ALGORITHM_COMPARISON.md.

A non-empty lexical candidate on a hard negative is not automatically an irrelevant retrieval or a model hallucination: retrieval relevance is not evidence entailment. R2 does not measure semantic answer correctness or refusal accuracy. P7C must validate support, polarity, attribution, units and numeric equivalence separately.

No frozen holdout rows were inspected, relabeled, or used for tuning. CMRC 2018 official source declares CC BY-SA 4.0; human review of attribution/share-alike obligations remains pending, so real data remains excluded. Stage 17.3 device Freeze remains a prerequisite for formal Stage 17.4 physical acceptance; P2-M4B1 remains DEFERRED with safety controls unchanged.
