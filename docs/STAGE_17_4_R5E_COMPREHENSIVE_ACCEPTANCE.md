# Stage 17.4 R5E — Comprehensive automated acceptance

Status: PASS WITH RESTRICTIONS / Stage 17.4 NOT CLOSED.

Evaluated code HEAD: 09158e652ab3f29d4d2cc8a5342c06e192b0989e  
Android PR CI: 48277075362 / Fast PR Gate 148209534319 — SUCCESS.  
Base/main: 28ec9a837c5b0debac8e6d32ab99e0cf8d80be12  
PR #37: OPEN / DRAFT / UNMERGED.

## 1. Automated acceptance matrix

| Node | Acceptance evidence | Result |
|---|---|---|
| P7B2R5B6 | Python importer tests, original synthetic CLI/JSONL, Kotlin JSONL consumer, Retrieval and Context Packer | PASS |
| R2 data hygiene | Exact-text/question de-overlap with fixed development, internal uniqueness guard | PASS |
| R5C | Production vs BM25_BINARY vs HYBRID_BINARY on fixed development and corrected R2 development only | PASS — retain production |
| R5D | Frozen-reference exact ranking parity, scope/follow-up/packer checks, 100–10,000-unit resource measurements | PASS |
| Android PR CI | Exact-head Fast PR Gate, all core/app unit tests and debug build gates | SUCCESS |
| Python importer | 5 unit tests and 16-row original synthetic corpus smoke | PASS |
| Kotlin synthetic JSONL smoke | Development 8/8 and synthetic Holdout 8/8 coverable/retrieved/packed | PASS |
| P2-M4B1 static safety fixture | Process/native/manifest/poison isolation source gate | PASS |
| Stage 17.3 Quality Diagnostic APK | Run 48277074929 | IN PROGRESS at this record |
| P2-M4B1 Cloud Emulator Observation | Run 48277075108 | IN PROGRESS at this record; not physical Freeze |
| Android Production Gate | Exact-head workflow | SKIPPED — not a pass |
| QA APK Gate / Isolated M4B Lab Handoff | No explicit handoff authorization | SKIPPED |

## 2. Offline data-path evidence

P7B2R5B6 verifies Python → JSONL → Kotlin → Retrieval → Context Packer using original synthetic data only:
- Python importer: 5/5 unit tests.
- Synthetic importer output: Development 8 rows and synthetic Holdout 8 rows; deterministic manifest/JSONL bytes, disjoint IDs/groups/context hashes, valid Unicode code-point answer spans and license gate.
- Kotlin smoke: Development 8/8 and synthetic Holdout 8/8 coverable/retrieved/packed.
- Tampered JSONL/hash is rejected.

The importer-generated synthetic Holdout is only a cross-language smoke split. It is NOT the frozen P7B quality-validation holdout and is not external generalization evidence.

CMRC 2018 real data was not imported. The official project homepage declares CC BY-SA 4.0; the pinned repository commit contains the corresponding LICENCE file. The README badge points to a missing LICENSE path, while the actual file is LICENCE. This corrects the source-evidence gap, but human review of attribution/share-alike obligations and approval bound to the exact input SHA remains pending. The importer lock remains REVIEW_PENDING_DO_NOT_IMPORT; no external corpus was redistributed or bundled.

## 3. Retrieval decision and quality boundary

R5C compares production retrieval, BM25_BINARY and HYBRID_BINARY on 119 valid fixed-benchmark development fixtures and the corrected 100-case R2 synthetic development stress set. R2 now has no exact question/excerpt overlap with fixed development, and this is enforced by test. R2 is still synthetic development data, not external/blind validation.

Corrected R2 production results: 50/50 positive hits; 8/50 hard negatives empty; 42/50 hard negatives returned topical candidates; candidate precision 50/92 = 54.35%; packing preservation 100%; budget failures 0. Topical candidates are not proof of evidence entailment.

R5D changes only implementation strategy. Exact ordered evidence IDs match the frozen pre-R5D reference across development/R2/ranking/follow-up/scope/scale suites. Prior host-JVM diagnostics showed approximately 56–60% lower allocation and 17–57% lower median retrieval time over 100–10,000 synthetic units. These are host measurements, not Android peak-memory or device-performance results.

The fixed P7B validation gate remains NO-GO:
- Micro Recall: 85.29% (required 90%).
- Macro Recall: 83.87% (required 90%).
- Fixed development split: Micro 99.15%, Macro 99.06%.
- Frozen holdout: Micro 85.29%, Macro 83.87%.
- Overall paraphrase category: 14/20; fixed-development paraphrase: 14/15; frozen-holdout paraphrase: 0/5.

No frozen holdout row details were inspected or used for tuning. The only fixed-development miss is paraphrase-15 (“文件需主管签字” / “材料谁批准”); this is a potential annotation ambiguity because signing is not universally equivalent to approval. The fixed fixture label remains unchanged and no sign→approve synonym was added.

R2 hard-negative candidates may be topical without containing answer-bearing facts. Retrieval relevance is not entailment; no semantic-support, refusal-accuracy or real-world generalization claim is made. P7B remains NO-GO / NOT CLOSED.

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

R5E automated acceptance is PASS WITH RESTRICTIONS for importer, offline retrieval, evidence packing, algorithm selection, resource optimization, R2 data hygiene and static safety gates.

It does NOT close Stage 17.4:
1. P7B fixed validation recall remains below the 90% gate (NO-GO).
2. CMRC 2018 upstream declares CC BY-SA 4.0, but project legal review/approval for attribution and share-alike obligations remains pending; real external data remains excluded.
3. Stage 17.3 real-device Freeze has not occurred; Stage 17.4 physical acceptance remains open.
4. P2-M4B1 remains DEFERRED / NOT CLOSED.

No PR merge or release authorization is granted.
