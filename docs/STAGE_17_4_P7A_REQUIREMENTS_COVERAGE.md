# P7A requirements coverage and gap closure — candidate
Baseline c79c9bd0c592f95d001f2095b42e98314432bb32; P6 exact-head CI 46822423324 SUCCESS. P6 automated closed, not physical acceptance.
Source authority: requirements V2 and approved plan V1; requirements draft V1 retained history. V2 requires explicit partial/insufficient and typed failures, not an explicit reason field; draft V1 proposes optional reasonCode. QA-only supplemental design uses mandatory enum reason in schema v2, prompt 174103; status-to-reason mapping strict, no arbitrary uncited prose. App-generated no-candidate result defaults to NO_SUPPORTING_EVIDENCE; budget errors remain typed failures. Existing summary and runtime contracts unchanged. No history persistence or database migration. One additional codec test; existing fixtures updated.
Coverage:
- Single recording/effective lineage, anchored evidence, scoped candidate allowlist, no cross-recording: implemented, regression fixtures pending P7B/C.
- Chinese lexical retrieval and bounded packing: implemented; numeric-unit and Chinese-only quantity gaps remain, labeled recall pending.
- Status/reason, malformed output, bounded repair: implemented candidate, schema v2 native compatibility not verified; review repair catch scope/release contract P7E.
- Per-claim evidence, numeric guard: structural only; semantic truth and Chinese numeral equivalence not guaranteed, P7C.
- Follow-ups: bounded history and scope isolation, ordinal standalone classification and ambiguity review P7D.
- Shared task admission: summary/QA lease implemented; cancellation/persistence and protected speech races P7E.
- UI and canonical seek: automated P6 pass, no true-device focus/FGS/layout/latency proof; Room notifications and cross-module deletion asynchronous, P7E/F and P8.
- No cloud, no extra native owner, Room v17, M4B1 safety: static audit P7F pending.
- Acceptance metrics not measured yet; no PASS claim for recall/support/refusal or physical audio accuracy.
P7A1 exact-head CI 46874856933 SUCCESS; diagnostic 46874857118 and observation 46874857198 SUCCESS. P7A2 triage archived in STAGE_17_4_P7A2_STATIC_AUDIT.md; P7B benchmark protocol documented. Archive commit CI pending. Stage 17.3 core real-device Freeze remains mandatory before P8. No native execution, production merge or manual QA APK.
