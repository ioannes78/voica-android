# P7B2R6F — predeclared aggregate candidate evaluation

Parent: 5dcbd56b4dd60bbc70c752901b4ec454f0cc9e96. R6D2/R6E parent CI must be verified before updating the development branch. This protocol does not claim their acceptance.

## Frozen candidate
RARE_HAN AFTER_NEIGHBORS plus intent BUMP_4, explicit opt-in in a test only. These were selected on development data before the gate. The production defaults stay false. No tuning, alternative selection, per-case inspection, or fixture relabeling based on fixed holdout results.

## Evaluation
Use the existing 160-fixture benchmark unchanged, valid development119 (106 positives,118 gold), fixed holdout35 (31 positives,34 gold). Same scopes, ref offsets, snapshot and context packer as original evaluator. Existing invalid-fixture tests remain in the unchanged baseline suite. Evaluate baseline and exactly one preselected candidate, publish split aggregates only. Report Micro/Macro recall, correct evidence packed, Top-1, empty negatives, budget failures, and paired gold/packed gains and losses, Top-1 loss and formerly-empty negative becoming nonempty. Assert structural determinism, cap, scope, lineage and packer contracts without revealing per-case holdout refs or text.

## Decision
Existing fixed holdout threshold: both Micro and Macro >= .90. Candidate promotion consideration additionally requires no observed gold, packed, Top-1, empty-negative or budget regression on either split. This is a conservative additional candidate constraint, not a change to the formal recall gate. If the candidate fails recall or regression criteria, record NO-GO, keep defaults off, and do not tune on holdout results. If eligible, still require resource review and original independent corpus / Stage 17.3 physical Freeze prerequisites before promotion or real-world acceptance. Test build success alone does not mean quality PASS. No new production, model, Room, Runtime, security or external corpus changes. No real device acceptance, merge or release authorization.
