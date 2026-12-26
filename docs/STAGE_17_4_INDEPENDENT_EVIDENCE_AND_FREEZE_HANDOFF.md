# Stage 17.4 — independent evidence and physical Freeze readiness handoff

Status: PREPARATION ONLY / APPROVAL REQUIRED / NO-GO. This handoff neither imports data nor authorizes an APK or device experiment.

## Verified baseline

Audited source: 2b64fbedf522a12610fdc2bae8f470bb18687097. PR37 draft/unmerged, main 28ec9a837c5b0debac8e6d32ab99e0cf8d80be12. Android PR CI 49555625279 / Fast PR Gate 152581268806 SUCCESS (BUILD SUCCESSFUL in 30s); quality 49555625339 SUCCESS; safe observation 49555625246 SUCCESS; production 49555625316 SKIPPED. G03H aggregates and all15 policy controls reproduced. Fixed holdout baseline .8529/.8387, R6 .8824/.8710; candidateEligible=false, defaultPromoted=false. G03 diagnostic package complete, semantic validity gap remains open.

## A. External retrieval data: approval packet, not approval

Reuse the existing offline importer and host evaluator; do not create another corpus pipeline. See tools/offline-qa-eval/README.md, CMRC2018_LICENSE_EVIDENCE.md, sources.lock.json and import_cmrc2018.py. Repository records upstream CC BY-SA 4.0 declaration, pinned commit c0eb1b6ba219847457e6af3180da722bbeb656af, LICENCE blob 3b7b82d0da2db857eda1a798dbd908ea136f07b5. These are existing engineering evidence, not newly verified legal clearance.

Proposed first file for review (not approved): squad-style-data/cmrc2018_train.json, Git blob cd56f7d38f6f4a6f92df2616479bbf134a37bebf, 7408757 bytes. One pinned input per run. Reviewer must check underlying content rights, attribution, ShareAlike obligations, local-only evaluation purpose, and redistribution restrictions. An authorized reviewer must calculate SHA-256 of exact local input and approve that exact hash. No corpus download/import performed by this handoff.

Actual importer requires --license-review JSON with approved boolean true, sha256 matching exact input, nonempty reviewer, license, evidenceUrl, and matching pinned Git blob/size. The following is deliberately non-authorizing:

```json
{
  "approved": false,
  "sha256": "",
  "reviewer": "",
  "license": "CC-BY-SA-4.0",
  "evidenceUrl": "https://ymcui.com/cmrc2018/"
}
```

Do not flip approved without actual human review. Keep input, review, generated outputs and excerpts outside repository/APK/CI. After approval only, use local commands from repository root:

```sh
python3 tools/offline-qa-eval/import_cmrc2018.py "$INPUT" "$NEW_OUTPUT_DIR" --license-review "$REVIEW_JSON" --per-split 200
WENZHI_QA_CORPUS_DIR="$NEW_OUTPUT_DIR" WENZHI_QA_CORPUS_SPLIT=development ./gradlew :core:ai:test --tests '*OfflineQaExternalCorpusTest'
```

Output directory must not exist. This proposed sample size follows importer default, not a quality threshold. Record input SHA, pinned blob, importer SHA, seed, manifest hashes and aggregate rejected/coverable/retrieved/packed counts. Review duplicate/near-duplicate risk before evaluating. Do not run holdout until candidate and protocol locked; do not combine independent split runs. Public reading-comprehension data is not a blind meeting-transcript test, and artificial anchors are not playable audio citations. Do not replace the existing fixed gate or claim it passes from new data. Existing fixed holdout is not a tuning source.

## B. Independent recording QA and claim labels (separate corpus, proposal)

Prefer consented, rights-cleared Chinese recording/transcript material held locally, with meeting, interview, study and daily task contexts. Independent annotator(s) establish answerability, required supporting evidence spans, alternative valid answers, scoped claims and ambiguous/insufficient cases without seeing candidate results. Group by recording/session and near-duplicate content before development/evaluation split. Keep the evaluation labels inaccessible to algorithm tuning; freeze manifest and candidate before opening evaluation. No synthetic author-labeled G03 case counts as independent evidence. Use consent, minimization and de-identification; never upload private recording or transcript to repository or CI without express approval.

Proposed annotation fields: opaque recording/group id, transcript revision digest, question, answerability, gold evidence refs/spans, supported/unsupported/ambiguous claim label, reason category, adjudication status, source/consent reference, split. For real audio, additionally record verified canonical asset/profile identity and sample range; don't fake playable ranges. Ambiguous cases reported separately rather than forced into binary truth. No collection, annotation, dataset size approval or real model execution claimed.

Existing V2 acceptance targets remain: candidate recall >=90%, supported claims >=95%, correct insufficient refusal >=95%; legal citations/canonical mapping 100% on fixtures; zero cross-recording/stale refs or critical numeric fixture errors. P7B fixed micro/macro >=.90 unchanged. Before real evaluation define denominators, handling of ambiguity and refusal, metric units and device performance/seek thresholds; no invented new release gate. G03H EXPLICIT_RISK remains research candidate only.

## C. Stage 17.3 core-product physical Freeze (separate from deferred M4B1)

Source: STAGE_17_3_LONG_TRANSCRIPT_INTELLIGENCE_AUTOMATED_GATE.md section7/8, plus P2-M4B1_DEFERRAL_HANDOFF.md. The October QA APK artifact expired per recorded retention; do not pass its old digest as a new installable build. Latest diagnostic workflow success is not a fresh authorized core-product QA APK or physical Freeze.

Before scheduling: select explicit approved core-product QA scope, compatible physical ARM64 device, exact source/QA variant/signer/model identity, and authorized fresh APK gate. Confirm current safety/backend restrictions from exact source before any run; do not rely on historical AUTO settings alone. No GPU/JNI or fault injection, process-kill experiment or poison reset under this document. Historical process-restart checklist item requires a separately reviewed safe procedure; if unavailable record BLOCKED, not PASS. Optional isolated M4B1 remains DEFERRED / NOT CLOSED / B1-4 NO-GO under explicit prior decision, not a prerequisite to reactivate automatically. Keep admission/fault switches false, trustedEnrollment=false; no clearing old .qa data.

Core checklist (all currently NOT VERIFIED by this handoff): Direct sanity; Long route/progress; serial checkpoint; explicit Resume; safe approved restart procedure/no automatic inference; Cancel; Current/Candidate/History; Revision/export; Evidence playback; Offline (preinstalled model); resource observation. Record each case with exact APK/source digest, model revision, device/OS/RAM, action/result, evidence artifact, PASS/FAIL/BLOCKED, operator and date. Stop on failure or unsafe condition, preserve evidence, no workaround of runtime locks. Freeze requires actual reviewed physical results and exact-source gates, not simulated or cloud-only results.

## D. Decision needed

1. Approve review of the pinned CMRC file for local host evaluation (not redistribution), identify authorized reviewer/actual hash-bound review; or choose consented first-party material instead. Separate independent recording annotation still needed for end-to-end QA.
2. Approve preparation of a scoped fresh core-product Stage 17.3 QA APK and identify physical device availability, without reactivating optional M4B1 or changing frozen runtime.

Until these prerequisites are satisfied, no real corpus import, real model/device test, production promotion, formal P7C–P9 entry or merge. No repeat R6/G03 tuning. This document is an actionable approval request, not a release decision.

## Parallel preparation — user authorized A and B

User explicitly approved parallel preparation, not a license signoff or a physical test result. At source 42a50614fa8c232a4b0df8f2bbb2b8fc6744e6e7, Android PR CI 49563319268 SUCCESS, production 49563319291 SKIPPED; quality 49563319263 and observation 49563319257 still running at initial check.

A: Rechecked official CMRC homepage https://ymcui.com/cmrc2018/, pinned tree https://github.com/ymcui/cmrc2018/tree/c0eb1b6ba219847457e6af3180da722bbeb656af (LICENCE present), and https://creativecommons.org/licenses/by-sa/4.0/. Official declaration corroborated. CC BY-SA allows sharing/adaptation subject to attribution and ShareAlike on redistribution of adapted material; other rights may apply. This is not an independent human legal review. Attempt to retrieve pinned train file solely for byte/hash verification failed on local DNS; no exact SHA-256 obtained and no corpus imported, evaluated, committed or redistributed. Reviewer must retrieve exact pinned bytes in approved environment, compare byte count and Git blob, calculate SHA-256 and provide actual authorization. Approved=false template remains unchanged. Existing local importer and development-only evaluation procedure retained.

B: Reviewed Android PR CI QA APK Gate; ordinary [APK] title edit triggers assembleReleaseQa, R8/artifact/security/Sherpa checks, one-day artifact. Distinct from [M4B-LAB-APK] and temporary quality instrumentation. Current config versionCode92/versionName1.1.0-stage16a2, arm64-v8a, QA-signed io.github.ioannes78.voica.qa; structured AUTO+JSON Schema mapped to CPU, IPC_ADMISSION_ENABLED=false, FAULT_INJECTION_ENABLED=false, trustedEnrollment=false. Prepare ordinary core QA artifact by one explicit title edit after this documentation update; no workflow changes, no native test, no install or execution authority. Existing .qa P2-M3 Poison must be preserved; do not overwrite/reset/clear old installation or run on it. A separately qualified device/profile and safe reviewed procedure are required before installation/testing. Prior QA1 PASS / QA2 route PASS but quality FAIL recorded in STAGE_17_3_QA2_QUALITY_DIAGNOSTIC.md; subsequent core-product quality acceptance must be accounted for before proceeding through later physical items. Do not treat compilation as QA2 quality PASS. Core-only QA, optional M4B1 remains deferred. PR stays draft, main unchanged. Exact new source and QA build outcome to verify; no physical Freeze or P7B promotion.

## Parallel handoff verification

Exact source 088cfa406b09d57b29bd3c79eda56f91f30d8029. Android PR CI 49564246171 SUCCESS, Fast PR Gate executed (BUILD SUCCESSFUL in 25s); synthetic external importer/evaluator smoke development8/8 and holdout8/8 retrieved/packed, no real data. R6 and G03 decisions remain false. Ordinary QA APK Gate 49564289196 / job152612132786 SUCCESS (BUILD SUCCESSFUL in 4m59s); uploaded artifact 16892908628 WENZHI-1.1.0-stage16a2-export-qa-apk, 24885694 archive bytes, archive SHA-256 e92faae51316b93399ef4865f7610de2bf945ac74d8a1da6ae52a9b6ed85470d, expires 2026-12-16T14:39:33Z; not expired when checked. Archive digest is not extracted APK digest; extracted APK not independently inspected in this session. Quality diagnostic 49564289188 SUCCESS (earlier concurrent run49564246029 cancelled), safe observation49564246037 SUCCESS, production49564246082 SKIPPED, M4B Lab handoff SKIPPED. PR37 draft, main unchanged. No new APK build requested. Save artifact before expiry; no install onto old poisoned .qa, no data wipe, no native test or physical Freeze. Device eligibility and reviewed QA scope still required. QA2 prior quality failure not closed by build.

A: local direct HTTPS retrieval again failed DNS (curl exit6). Alternative GitHub connector fetch_blob at exact upstream cd56f7d38f6f4a6f92df2616479bbf134a37bebf returned UTF-8 text. Re-encoded exact bytes, 7408757, calculated Git SHA-1 over blob header and content matching pinned blob, and SHA-256 5497aa2f81908e31d6b0e27d99b1f90ab63a8f58fa92fffe5d17cf62eba0c212; hash implementations checked against known abc vectors. This verifies exact source identity in connector memory, not a locally persisted input file or legal approval. No raw corpus printed, retained in repo, imported, evaluated or redistributed. Authorized reviewer must approve this exact SHA and applicable rights/obligations; locally acquired bytes must rehash to the same SHA/blob/size before importer. Approval template remains approved=false, license lock status unchanged. No claim of independent human signoff. No production or test logic changes, no holdout tuning, P7B NO-GO, G03 semantic quality open, 17.3 physical Freeze pending.
