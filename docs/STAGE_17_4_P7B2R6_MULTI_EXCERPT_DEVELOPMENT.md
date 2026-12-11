# Stage 17.4 P7B2R6A — multi-excerpt development diagnostic

Status: implemented, exact-head CI pending. P7B NO-GO.

R2 single-excerpt stress: 50/50 positive hits, 42/50 hard negatives return topical candidates. R4B competition 36/36 hits largely uses shared lexical features. Neither resolves fixed holdout .8529/.8387 versus .90 each.

## Protocol

12 original synthetic question/gold pairs, four each colloquial, additional domains and composite constraints. One answer-bearing excerpt, four case-specific distractors and twelve unrelated background excerpts per scenario. Gold insertion positions 0/8/16: 36 positive ranking runs, not independent cases. Remove gold for 12 paired hard negatives. Report isolated coverage, seed top1/3/12, production retrieval with neighbors, packed gold recall, negative empty and candidate counts, budget failures. Log only case IDs and metrics. Check deterministic order, cap, unique refs, lineage, packing subset, no budget failures. Exact question/gold overlap guard against fixed development and R2, not semantic independence. Labels are authored here, not independently reviewed.

No new acceptance threshold. Negative candidate return is not a model hallucination. No production code, scoring, holdout, model, Room, Runtime, native code, real external corpus or cloud fallback changes. No physical device evidence.

## Next decision

Use development-only results to distinguish lexical gaps from ranking competition before proposing a candidate. Preserve scope, stable ranking, numeric-only guard, regression and resource diagnostics. Frozen holdout remains unchanged gate, never a tuning set. Independent external corpus remains blocked pending approved provenance and exact-input-hash review.
