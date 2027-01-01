# CQ6 QA1 — preparation and external weight acquisition

Date: 2027-01-01 Asia/Shanghai. This record is not P6 authorization or an APK handoff.

## Tested baseline and acquired input

Exact source baseline 602118d3140710bf8335a27089cf43ddc3530b71: Android PR CI #3367 (53005713054), Quality Diagnostic #555 (53005713038), Cloud Observation #200 (53005713031), all PASS. Production #1968 SKIPPED. Main 28ec9a837c5b0debac8e6d32ab99e0cf8d80be12, PR #37 OPEN/DRAFT/UNMERGED.

Separately approved acquisition ONLY: candidate-small-bilingual-r1, release asset 603834461, zipformer-small-bilingual-2023-02-16-voica-r1.zip. Published size/digest verified via release metadata; downloaded bytes independently observed 52405607, SHA256 8e75023f9929d7a5866c8b988f6a99be22ca450580cdf41aa1b6964450cb30e9, identical. Exact external ZIP privately retained; no extraction, install, activation, transfer to device, or inference. No weights committed or fetched by CI. Approval does not extend to another model.

## QA1 build evidence

Reuse the already required Fast PR Gate CoreQA Product compilation, v97/1.1.0-core-qa-lock-r8. Existing merged manifest, signer, ABI, release security, source boundary, and all named tests remain required. Add exact first-model descriptor checks using the already pinned APK catalog, plus absence of exact first-model package/file payloads as individual archive entries. Report actual ephemeral APK length and SHA256 with checkout commit/tree and PR head. This check is not a scan for arbitrary encoded/nested payloads. CI embeds ci-fast rather than release SHA; this is NOT the separately deliverable QA1 APK. No artifact upload, extra APK compile, or device action.

## Serial admission checklist (not authorized by this record)

1. Review the precise QA1 build/source scope: allow only exact first-model local provider import and data-only unconfirmed installation as separately authorized; retain shared existing ModelStorage, transaction journal, cache, lease and provider checks. All other model import/installation, activation, confirmation, native validation and inference must remain denied. Current source still hard-denies these operations; this gate does not change that.
2. Before opening any scoped path, review exact source policy and adapter graph, transition tests, interruption, storage budget, prior same-package data and cache retention; no old QA overwrite, automatic cleanup or retry.
3. Separate exact candidate APK generation/handoff requires approved source/variant/signer/manifest/ABI/hash and explicit artifact retention, no historical preflight substitution. Separate device execution approval, then model import/installation approval. Verify disk evidence without activation. Further activation and CPU runtime tests require independent approval and trusted release/owner proof.
4. Preserve Stage17.3 physical QA/Freeze, P7B NO-GO, P2-M4B1 deferral and historical Poison, Room17, Direct/Long contracts and no network fallback.

No production behavior change, no model storage write, no permission relaxation in this preparation commit. CI results for this commit pending.
