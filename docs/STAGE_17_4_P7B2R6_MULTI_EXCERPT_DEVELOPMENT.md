# Stage 17.4 P7B2R6A — multi-excerpt development diagnostic

Status: R6A/R6B/R6C placement diagnostics PASS; R6C opt-in implementation candidate pending CI. P7B NO-GO.

R2 single-excerpt stress: 50/50 positive hits, 42/50 hard negatives return topical candidates. R4B competition 36/36 hits largely uses shared lexical features. Neither resolves fixed holdout .8529/.8387 versus .90 each.

## Protocol

12 original synthetic question/gold pairs, four each colloquial, additional domains and composite constraints. One answer-bearing excerpt, four case-specific distractors and twelve unrelated background excerpts per scenario. Gold insertion positions 0/8/16: 36 positive ranking runs, not independent cases. Remove gold for 12 paired hard negatives. Report isolated coverage, seed top1/3/12, production retrieval with neighbors, packed gold recall, negative empty and candidate counts, budget failures. Log only case IDs and metrics. Check deterministic order, cap, unique refs, lineage, packing subset, no budget failures. Exact question/gold overlap guard against fixed development and R2, not semantic independence. Labels are authored here, not independently reviewed.

No new acceptance threshold. Negative candidate return is not a model hallucination. No production code, scoring, holdout, model, Room, Runtime, native code, real external corpus or cloud fallback changes. No physical device evidence.

## Next decision

Use development-only results to distinguish lexical gaps from ranking competition before proposing a candidate. Preserve scope, stable ranking, numeric-only guard, regression and resource diagnostics. Frozen holdout remains unchanged gate, never a tuning set. Independent external corpus remains blocked pending approved provenance and exact-input-hash review.

## R6A exact-head baseline and R6B attribution

R6A exact HEAD 4d4fcf6deadf47002c718d743a46a0ad4fb08391: PR CI 48810568831 / Fast PR Gate 150072516560 SUCCESS; diagnostic 48810568834 SUCCESS, safe observation 48810569395 SUCCESS, production 48810568878 SKIPPED. Actual QA_R6 all 36 runs isolated21 seed1=9 seed3=19 seed12=21 retrieved25 packed25, negative empty0/12, negative candidates50, budget0. Colloquial 5/12 retrieved, unseen_domain8/12, composition12/12. Five unique cases lack lexical seeds (15 repeated runs); neighbors rescue4, final misses11. No seed cap losses among isolated matches; 12/21 seeded runs rank below first. Packing loss0. Fixed holdout .8529/.8387 unchanged; R2 50/50 positive, 8/50 hard-negative empty. R6A automated diagnostic PASS, quality is not PASS. R6B adds automated attribution counters and test-only standalone seed backoff experiments (rare Han characters or skip-one Han pairs, bounded to 12, preserve baseline seed prefix, scope/numeric guards). Compare seed/packing gains and added negative candidates on R6 development only. No production algorithm or holdout changes. Exact-head CI pending.

| Category | Isolated | Top1 | Top3 | Top12 | Retrieved | Packed | Negative candidates |
|---|---:|---:|---:|---:|---:|---:|---:|
| All (36 runs) |21|9|19|21|25|25|50|
| Colloquial (12)|3|1|3|3|5|5|15|
| Unseen domain (12)|6|6|6|6|8|8|15|
| Composition (12)|12|2|10|12|12|12|20|

R6B probe is deliberately an append-only standalone seed experiment, not a complete production retrieval alternative (no neighbor expansion or follow-up history). Compare with neighbor-disabled baseline; packing uses the original snapshot and request. Rare Han requires two distinct non-stop/non-numeric characters, at least one rare within eligible scope; skip-one bigram requires a rare pair. No gold used in selection, no source mutation, no model. Small synthetic development dataset and authored stop characters limit generalization; candidates may be semantically irrelevant. No promotion unless evaluated against broader development data and resource/safety contracts. No real corpus imported. R6B results pending.


## R6B results and R6C placement comparison

R6B exact HEAD 6af311cbdbca67bfa781154aa94e0c3dd06de293: Android PR CI 48820090869 / Fast PR Gate 150106265281 SUCCESS; quality diagnostic 48820090806 SUCCESS, safe observation 48820090855 SUCCESS, production 48820090950 SKIPPED. Actual QA_R6_PROBE BASELINE seed/packed21/36, top1=9, negative candidates32; RARE_HAN seed/packed27/36, top1=9, added12, negative candidates34 (+2); SKIP_BIGRAM identical to baseline. All budget failures0. R6B PASS as diagnostic; reject SKIP_BIGRAM, retain RARE_HAN only for further test. Fixed holdout .8529/.8387, R2 50/50 and 8/50 empty unchanged. R6C candidate placement comparison implemented on fixed development119, R2 development100, R6 development48 (36 positive position runs,12 negatives); compares actual production, append after neighbors, and rare seeds before existing neighbors. Tracks added/removed candidates and gold, packed gains/losses, negative-empty losses, negative additions/removals, top1, budget, stable order and scope; standalone backoff guards numeric/counter-only and unresolved references. This is test-only, no promotion, no production change, no holdout row inspection/tuning. Exact-head CI pending; P7B NO-GO.

| Seed-only probe | Gold hits / 36 | Packed | Top1 | Extra positive candidates | Negative candidates |
|---|---:|---:|---:|---:|---:|
| Baseline |21|21|9|0|32|
| Rare Han |27|27|9|12|34|
| Skip bigram |21|21|9|0|32|

R6C compares against full production with neighbors rather than the R6B seed-only baseline. AFTER_NEIGHBORS preserves all production refs in order and appends rare seeds only when spare capacity remains. BEFORE_NEIGHBORS preserves original lexical seeds but lets rare matches compete for remaining capacity with already-selected production neighbors. Neither expands neighbors around rare seeds. Both are standalone test simulations; follow-up references and numeric-only/counter-only inputs are left to existing production behavior. Fixed development fixture scopes and long-case ref offsets follow the R5C evaluator. Report all candidate additions/removals (including hard negatives), actual retrieval and packed gold gains/losses; never equate negative candidates with hallucinations. No acceptance threshold revised. Results pending. Candidate selection requires checking regression tradeoffs before any implementation in production; broader synthetic development is not independent validation.


## R6C measured selection and implementation

R6C exact HEAD e65b2df12f362c339c22b2f4175c468a82e2c238: Android PR CI 48829116903 / Fast PR Gate 150138368304 SUCCESS; quality diagnostic 48829116800 and safe observation 48829116725 still running at initial check; production 48829116718 SKIPPED. Actual QA_R6_PLACEMENT: fixed development117/118 and R2 50/50 unchanged with zero candidate additions/removals; R6 production25/36, AFTER and BEFORE29/36 retrieved/packed, +4 gold, zero losses, +8 total candidates including +1 hard-negative candidate, Top1 unchanged9/36, budget failures0. No newly nonempty negative. Fixed holdout remains .8529/.8387. Select AFTER_NEIGHBORS due to prefix preservation. R6C implementation candidate: opt-in config rareHanBackoff=false by default, actual retrieval path appends only after baseline neighbors, only standalone and scoped excerpts, no source rewrite, two-pass query projection and bounded spare-capacity rank list. New tests compare exact ordered refs against R6C test oracle across 267 development items and check cap/determinism/numeric/reference/scope guards. Default app behavior unchanged; no promotion or resource/holdout acceptance claimed. Exact-head CI pending. P7B remains NO-GO.

R6C opt-in implementation does not expose a UI or change the default. Actual path reuses the scoped projected normalized text, calculates query-character frequency over all eligible excerpts, then scans unselected excerpts with a bounded ranking list; no full per-document character sets or extra retrieval pass. Stable score-desc/index-asc order, baseline prefix and cap retained. The oracle's truncated extra seeds followed by filtering already-selected neighbors has the same capacity bound as directly choosing the best unselected candidates. Resource diagnostics and broader safety/quality decision still pending; this is not semantic entailment or real-world generalization.

## R6C2 acceptance and R6D1 ordering diagnostic

R6C2 exact HEAD 1c97dec4b266bd98635e1c0305694f2188073613: Android PR CI 48830147814 / Fast PR Gate 150142026183 SUCCESS, actual IMPLEMENTED_AFTER_NEIGHBORS exactOrder=true fixed dev119, R2 100, R6 48, R6 gained4/lost0; actual full unit tests/debug compile successful. Quality diagnostic 48830147695 and safe observation 48830147816 still running at initial check; production 48830147734 SKIPPED. Default remains false; fixed holdout .8529/.8387 unchanged. R6D1 adds test-only intent-shape bounded reranking over actual opt-in candidate refs: date, duration, person, cause, upper/lower limit cues with lexical overlap guard, unknown cue suppression, unique-intent and standalone guard. Compares unchanged candidate order vs rank bonuses2 and4 across 267 development items; same candidate set, stable ties, reports top1/top3/MRR, gains/losses, packed gold and negative reorder effects, budget. No production scoring/default/holdout change, no semantic support claim. Exact-head CI pending, P7B remains NO-GO.

R6D1 uses only already retrieved refs, not new candidates. Lexical overlap is required to promote an evidence shape; ambiguous multi-intent queries, numeric/counter-only and unresolved references are left unchanged. Ranking key is original index minus bounded cue bonus, ties by original index. This is a heuristic probe, not an answerability or contradiction checker; date/role/numeric shapes can still be unrelated to the required fact. Compare gains and regressions separately and do not promote based on aggregate improvement alone. R6D1 results pending.

## R6D1 compile and subject-overlap correction

R6D1 exact HEAD f43373f81285decb96abf0c0851f7f66ba5fa9ca: Android PR CI 48832123072 / Fast PR Gate 150149031291 FAILURE at :core:ai:compileTestKotlin, line492 unresolved references amount月 and amount分 (Kotlin interpolation before Han suffix). No valid QA_R6_RANK measurements from failed run. Quality diagnostic 48832123510 SUCCESS, safe observation 48832122996 SUCCESS, production 48832123018 SKIPPED. Correct explicit braced interpolation. Static review also identified generic relation word overlap (安排) would allow unrelated warehouse date cue to boost; keep original unrelated-date assertion and strip intent/generic cue words from rerank-only query with separators, require remaining bigram/word/concept match; directional hints alone no longer sufficient. Add generic-only query and month/minute/unknown date cue regressions. This changes test-only R6D1 probe, not production scoring or rareHanBackoff default. Exact-head CI pending. P7B NO-GO; no holdout fixture or threshold change.

The subject filter is a conservative heuristic; it is not semantic identity or proof of support. Keep cue ranking disabled in production. No metric from the failed run is reported as valid.

## R6D1 results, R6D2 implementation and R6E resource diagnostics

R6D1 corrected exact HEAD 900914e53efa2bc28a6df7703f46f333ae8d8c54: Android PR CI 48987850885 / Fast PR Gate 150675351343 SUCCESS; quality 48987850884 SUCCESS, observation 48987850983 SUCCESS, production 48987850887 SKIPPED. QA_R6_RANK fixed dev and R2 unchanged for both boosts. R6 baseline Top1=9/36 Top3=19/36 MRR=.4343 packed29; BUMP2 Top1=11 Top3=19 MRR=.4759; BUMP4 Top1=11 Top3=21 MRR=.4833; both packed29, Top1 lost0, packed lost0, reordered12 including2 negatives, budget0. Select BUMP4 as opt-in candidate only. R6D2 copies corrected probe rules into OfflineQaIntentReranker, explicit intentReranking=false default, standalone-only and after existing selection/backoff, unchanged ref set. Tests exact order across267 development items, packed and Top1 loss guards, resolved/unresolved follow-up and scope/default parity. R6E initial host JVM resource diagnostics added (100/1000/10000 units, spare and saturated scenarios, baseline/rare/both, 5 timed samples after warmup, allocated bytes when supported). Exact-head CI pending; no default enabled, no device performance or semantic acceptance claim. Fixed holdout .8529/.8387 unchanged, P7B NO-GO; no holdout tuning or real corpus import.

Host scale fixtures are synthetic repeated text, not independent quality samples. Spare scenario explicitly exercises rare backoff; saturated scenario checks cap behavior. Sequential per-mode measurements are JIT/GC-sensitive; thread allocated bytes is not peak heap, median time is not a real-device guarantee. No arbitrary timing threshold or lowered quality gate. Both candidates remain disabled by default pending evaluation.

## R6D2 implementation parity and R6E exact-head host measurements

R6D2/R6E exact HEAD 5dcbd56b4dd60bbc70c752901b4ec454f0cc9e96: Android PR CI 49077389142 / Fast PR Gate 150964416843 SUCCESS, actual BUILD SUCCESSFUL and all 267 development items exactOrder=true for implemented BUMP4, R6 reordered12, top1Gained2/top1Lost0/packedLost0. Actual QA_R6_SCALE all18 groups emitted, caps and packing checks pass. At 10000 units spare baseline/rare/both median ms109.188/99.017/97.175, allocation bytes35364832/41445512/41458336; saturated79.289/79.416/107.274 ms, allocation33200360/33200360/33216728. Both spare allocation +17.23%, saturated +0.05%; sequential wall-clock measurements show variability, saturated both +35.3% at10000 is a follow-up device-performance risk, not a causal estimate. Host resource diagnostics PASS with restrictions, no device performance approval. Diagnostic 49077389131 and safe observation 49077389218 IN_PROGRESS at check; production 49077389146 SKIPPED. Default fixed dev .9915/.9906, holdout .8529/.8387, R2 50/50 and8/50 empty unchanged. R6F predeclared one combined opt-in candidate vs default on unchanged fixed development and holdout, aggregate-only CI output, .90 micro/macro recall gate plus separate conservative no-regression promotion checks; no selection/tuning on holdout and no default promotion. Exact-head CI pending. P7B remains NO-GO pending measured gate; no real corpus or device acceptance.

| Units | Scenario | Baseline ms / bytes | Rare Han ms / bytes | Both ms / bytes |
|---:|---|---:|---:|---:|
|100|spare|1.319 / 358680|1.415 / 420536|1.541 / 433360|
|100|saturated|1.182 / 333824|1.183 / 333824|1.317 / 350192|
|1000|spare|13.892 / 3541080|15.918 / 4150136|17.958 / 4162960|
|1000|saturated|15.792 / 3320480|17.621 / 3320360|9.017 / 3336728|
|10000|spare|109.188 / 35364832|99.017 / 41445512|97.175 / 41458336|
|10000|saturated|79.289 / 33200360|79.416 / 33200360|107.274 / 33216728|

All spare groups baseline4/rare5/both5 candidates and packed counts; saturated all12/12. Five measured samples per group, synthetic repeated excerpts. Not independent real recordings; allocation is per-thread allocated bytes, not peak heap. No claim of speed improvement based on sequential timing. See the separate R6F predeclared protocol for aggregate-only evaluation. Both flags still false by default.
