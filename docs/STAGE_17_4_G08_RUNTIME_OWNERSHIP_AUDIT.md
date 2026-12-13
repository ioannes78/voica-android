# G08 — runtime ownership and state publication audit

Source: exact parent 5b0f567639ba9403967546e654532904cf36fe86. G07 CI evidence: run 49108256495, Fast PR Gate 151061810037 SUCCESS. This is independent static-audit maintenance, not formal P7E acceptance.

## Confirmed source ordering
- engine/local-llm/.../LocalLlmRuntimeCoordinator.kt: generate rejects poison, tries native ownerMutex, rechecks poison under ownership, writes ACQUIRING and phase states. Finally publishes RELEASING (or POISONED), unlocks ownerMutex, then writes IDLE (or POISONED).
- Possible interleaving: owner A unlocks; B locks and publishes ACQUIRING/GENERATING; A publishes IDLE. This is a state visibility risk, not proof of concurrent native inference. No reproduced physical race; Mutex still rejects overlapping native attempts. Sticky poison checks are not removed.
- app/.../AppLocalLlmRuntime.kt: container-scoped runtime registry, generate calls executionController and closes model-use lease in finally. No changes here.
- app/.../OfflineSummaryCoordinator.kt and OfflineQaCoordinator.kt: both factory paths pass container.offlineAiTaskAdmission. Summary retains lease across Direct/Long node gaps and terminal cleanup; QA across retrieval, generation, repair, source validation and finally. A stale IDLE read cannot bypass another product's held lease.
- Stage17P1LocalLlmActivity.kt: QA-only entry (.qa application ID, non-exported manifest activity) calls shared AppLocalLlmRuntime.generate directly in startRequest, not the product task admission. Current P2-D backend denial occurs before diagnostic observers/native execution. Stage17P0LocalLlmActivity.kt is a separate QA probe and calls Stage17LocalLlmProbe.run. Neither path is covered by the product integration proof. No QA entry, observer, backend, IPC or fault switch changes.

## Regression
Use actual OfflineSummaryCoordinator and OfflineQaCoordinator with one admission and synthetic generator/persistence ports. Deliberately report IDLE to QA even when Summary owns generation; check QA RUNTIME_BUSY before source read or inference, verify owner identity and successful QA after release. Reverse direction: cancel QA during generation and suspend its NonCancellable cleanup; Summary start/resume reject before input or persistence, then succeed after release. This models stale state, not a deterministic reproduction of the engine race. Existing owner CAS and native coordinator tests remain unchanged.

## Decision
G08 PARTIAL / product containment verification pending exact-head CI. No mutation of frozen engine or Runtime. No claim of global state linearizability or physical native owner release. A permanent native fix must coordinate final state publication with ownership handoff and preserve sticky poison, cancellation and diagnostic contracts, and requires separate approval and real-device requalification. P1/P0 isolation needs its own review; do not re-enable diagnostic features. P7B remains NO-GO, R6 flags off, Room v17 unchanged, Stage17.3 physical Freeze pending, P2-M4B1 DEFERRED/NOT CLOSED. No merge/release authorization.
