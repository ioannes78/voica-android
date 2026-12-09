# Stage 17.4 R5E — Comprehensive automated acceptance

Status: PASS WITH RESTRICTIONS / Stage 17.4 NOT CLOSED.

Evaluated code HEAD: 3fd85e8c168a1827127d08edeccc6bae3d78e765  
R5E archive HEAD: 6af62087167831ac4621315bb6fa1d0946069a77  
Android PR CI: 48221250834 SUCCESS; Fast PR Gate: 148021739657 SUCCESS.  
Base/main: 28ec9a837c5b0debac8e6d32ab99e0cf8d80be12  
PR #37: OPEN / DRAFT / UNMERGED.

## 1. Automated acceptance matrix

| Node | Acceptance evidence | Result |
|---|---|---|
| P7B2R5B6 | Python importer tests, original synthetic CLI/JSONL, Kotlin JSONL consumer, Retrieval and Context Packer | PASS |
| R5C | Production vs BM25_BINARY vs HYBRID_BINARY comparison on development-only corpora | PASS — retain production |
| R5D | Frozen-reference exact ranking parity, scope/follow-up/packer checks, 100–10,000-unit resource measurements | PASS |
| Android PR CI | Exact-head Fast PR Gate, all core/app unit tests and debug build gates | SUCCESS |
| Python importer | 5 unit tests and 16-row original synthetic corpus smoke | PASS |
| Stage 17.3 Quality Diagnostic APK | R5D code HEAD 3fd85e8, run 48220036289 | SUCCESS; R5E archive run 48221250783 was IN_PROGRESS |
| P2-M4B1 static safety fixture | Process/native/manifest/poison isolation source gate | PASS |
| Android Production Gate | Exact-head workflow | SKIPPED — not a pass |
| QA APK Gate / Isolated M4B Lab Handoff | No explicit handoff title edit | SKIPPED; neither handoff job ran |

## 2. Offline data-path evidence

P7B2R5B6 verifies Python → JSONL → Kotlin → Retrieval → Context Packer using original synthetic data only:
- Python importer: 5/5 unit tests.
- Synthetic importer output: Development 8 rows and synthetic Holdout 8 rows; deterministic manifest/JSONL bytes, disjoint IDs/groups/context hashes, valid Unicode code-point answer spans and license gate.
- Kotlin smoke: Development 8/8 and synthetic Holdout 8/8 coverable/retrieved/packed.
- Tampered JSONL/hash is rejected.

The importer-generated synthetic Holdout is only a cross-language smoke split. It is NOT the frozen P7B quality-validation holdout and is not external generalization evidence.

CMRC 2018 real data was not imported. The upstream license evidence remains unresolved; a procedural manifest assertion is not legal approval. No external corpus was redistributed or bundled.

## 3. Retrieval decision and quality boundary

R5C compares the current production algorithm with BM25_BINARY and HYBRID_BINARY on 119 fixed-benchmark development fixtures and 100 independently authored R2 development cases. BM25 is materially worse on R2; Hybrid is identical to Production. The production retrieval policy is retained.

R5D changes only the implementation strategy. Exact ordered evidence IDs match the frozen pre-R5D reference across the development/R2/ranking/follow-up/scope/scale suites. Host JVM allocation fell approximately 56–60% and median retrieval time fell approximately 17–57% over 100–10,000 synthetic units.

The fixed P7B validation gate remains NO-GO:
- Micro Recall: 85.29% (required 90%).
- Macro Recall: 83.87% (required 90%).
- Previous full benchmark: Micro 96.05%, Macro 95.62%.
- Development split: Micro 99.15%, Macro 99.06%.
- Frozen holdout: Micro 85.29%, Macro 83.87%.
- R2: 48/50 positive hits; 8/50 hard negatives returned empty; 42/50 had topical unsupported candidates; support-labelled candidate precision 48/90 = 53.33%.

The 42 topical candidates are not automatically irrelevant, but they do show that lexical retrieval is not evidence entailment. No semantic-support or real-world generalization claim is made. No holdout-specific tuning or relabeling is permitted. P7B remains NO-GO / NOT CLOSED.

## 4. Security, privacy and frozen contracts

- Fully offline: no cloud fallback, network dependency or embedding model introduced.
- Room v17 unchanged.
- Frozen model and Runtime contracts unchanged.
- No production engine/native/JNI/GPU diagnostic change.
- P2-M4B1 static safety fixture passed. IPC_ADMISSION_ENABLED=false, FAULT_INJECTION_ENABLED=false and trustedEnrollment=false remain enforced; no Owner Seed, fault injection or enrollment path was re-enabled.
- P2-M4B1 remains DEFERRED / NOT CLOSED.
- main remains unchanged; PR #37 remains OPEN / DRAFT / UNMERGED.
- No real-device Stage 17.4 acceptance is claimed.

## 5. Remaining blockers and decision

R5E automated acceptance is PASS WITH RESTRICTIONS for the importer, offline retrieval, evidence packing, algorithm selection, resource optimization and static safety gates.

It does NOT close Stage 17.4:
1. P7B fixed validation recall remains below the 90% gate (NO-GO).
2. CMRC 2018 licensing is unresolved; real external data remains excluded.
3. Stage 17.3 real-device Freeze has not occurred; Stage 17.4 physical acceptance remains open.
4. P2-M4B1 remains DEFERRED / NOT CLOSED.

The previously confirmed overall Stage 17.4 progress was 70%; this acceptance does not invent a new percentage or claim full stage completion. The safe Cloud Emulator Observation on the R5E archive head was still in progress and is not evidence of physical Freeze or P2-M4B1 closure. No PR merge or release authorization is granted.
