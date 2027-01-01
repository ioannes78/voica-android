#!/usr/bin/env python3
"""CQ6-R19 lexical regression tripwire, not a reachability or security proof."""
from pathlib import Path
from functools import lru_cache
import re

ROOT = Path(__file__).resolve().parents[1]
MAIN = "app/src/main/java/io/github/ioannes78/voica/"
PRODUCT = "app/src/coreQaProduct/"
HOST_FILES = {
    MAIN + name + ".kt" for name in (
        "CoreQaScopedInstallJournal", "CoreQaStorageConsistencyReview",
        "CoreQaStagingTransfer", "CoreQaStagingRollback", "CoreQaStagingPromotion",
        "CoreQaCpuRuntimeReview",
    )
}
HOST_SYMBOLS = re.compile(
    r"\b(?:CoreQaScopedInstallJournal|CoreQaStagingTransfer|CoreQaStagingRollback|"
    r"CoreQaStagingPromotion|CoreQaCpuRuntimeReview|CoreQaSyntheticCpuSession|"
    r"forSyntheticRecoveryFixture|beginSyntheticRetry|copySyntheticRetry|"
    r"releaseSyntheticStaging|promoteSyntheticStaging|exerciseSyntheticCpuLifecycle)\b"
)
# One guarded product adapter may compile, but the real installation lock is hard false.
# No alternate callers, worker, startup, confirmation or runtime admission.
PRODUCT_INSTALL_ADAPTER = PRODUCT + "java/io/github/ioannes78/voica/CoreQaAndroidModelImport.kt"
PRODUCT_GEMMA_QUARANTINE_BODY = '''    override fun stage(source: CoreQaModelImportSource, cancellation: CoreQaImportCancellation,
        progress: (Long, Long) -> Unit): CoreQaQuarantineReceipt {
        check(CoreQaPolicy.allowsProductGemmaImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        return quarantine.stage({ source.open(cancellation) }, cancellation::check, progress)
    }
    override fun discard() {
        check(CoreQaPolicy.allowsProductGemmaDiscard(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        quarantine.discard()
    }'''
PRODUCT_LOCAL_SOURCE_GATE = '''        if (speech) check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        else check(CoreQaPolicy.allowsProductGemmaImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }'''
PRODUCT_INSTALL_ADAPTER_BODY = '''    override fun installRetainedGemma(cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
        check(CoreQaPolicy.allowsProductModelInstallation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalProductManifest(
            application.packageName, application.noBackupFilesDir,
            application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME),
        )
        return transaction.installUnconfirmedLocalProduct(cancellation::check)
    }'''
PRODUCT_SPEECH_ADAPTER_BODY = '''    override fun importSpeechPackage(modelId: String, source: CoreQaModelImportSource,
        cancellation: CoreQaImportCancellation): CoreQaQuarantineReceipt {
        check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalSpeechManifest(
            application, application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME), modelId,
        )
        return transaction.importLocalSpeechPackage({ source.open(cancellation) }, cancellation::check)
    }

    override fun reviewSpeechPackage(modelId: String, cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
        check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalSpeechManifest(
            application, application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME), modelId,
        )
        return transaction.inspectUnconfirmedLocalSpeechPackage(cancellation::check)
    }

    override fun installSpeechPackage(modelId: String, cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
        check(CoreQaPolicy.allowsProductModelInstallation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalSpeechManifest(
            application, application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME), modelId,
        )
        return transaction.installUnconfirmedLocalSpeechPackage(cancellation::check)
    }'''
LOCAL_OWNER = MAIN + "CoreQaProductInstallTransaction.kt"
LOCAL_OWNER_SYMBOLS = re.compile(r"\b(?:CoreQaProductInstallTransaction|installUnconfirmedLocalProduct|inspectUnconfirmedLocalProduct|fromPinnedLocalProductManifest|forLocalProductTestFixture|fromPinnedLocalSpeechManifest|forLocalSpeechProductTestFixture|importLocalSpeechPackage|installUnconfirmedLocalSpeechPackage|inspectUnconfirmedLocalSpeechPackage)\b")
LOCAL_OWNER_HELPERS = {
    "withVerifiedLocalPackageLease": MAIN + "CoreQaModelQuarantine.kt",
    "readProductInstallSnapshots": MAIN + "CoreQaPinnedModelCatalog.kt",
}
LOCAL_STAGE_FILES = {
    "core/model/src/main/kotlin/io/github/ioannes78/voica/model/ModelStorage.kt",
    "core/model/src/main/kotlin/io/github/ioannes78/voica/model/ModelPackageIO.kt",
}
LOCAL_STAGE_CALLS = re.compile(
    r"\b(?:createFreshLocalStagingDirectory|stageVerifiedLocalPackage|extractVerifiedLocalPackage|inspectLocalUnconfirmedModel|promoteLocalUnconfirmedModel)\b"
)
# Strict journal APIs are implementation-only until a scoped owner is approved.
LOCAL_JOURNAL_FILE = MAIN + "ModelInstallJournalStore.kt"
LOCAL_JOURNAL_CALLS = re.compile(
    r"\b(?:readLocalProductInstallRecords|beginLocalProductInstall|advanceLocalProductInstall)\b"
)
# Separate disk confirmation primitives only admitted inside the fixture-gated transaction.
PRODUCT_CONFIRM_FILE = MAIN + "CoreQaProductConfirmationTransaction.kt"
PRODUCT_CONFIRM_SYMBOLS = re.compile(r"\b(?:CoreQaProductConfirmationTransaction|CoreQaProductConfirmationReview|fromPinnedProductConfirmationManifest|forProductConfirmationFixture|reviewProductConfirmation|confirmProductModelAfterValidation|activateConfirmedProductModel|recoverProductActivation)\b")
LOCAL_CONFIRM_STORAGE = "core/model/src/main/kotlin/io/github/ioannes78/voica/model/ModelStorage.kt"
LOCAL_CONFIRM_WRITE = re.compile(r"\b(?:writeLocalConfirmationMarker|writeLocalActivationPointer)\b")
LOCAL_CONFIRM_READ = re.compile(r"\b(?:inspectLocalConfirmationState|matchesLocalConfirmationRoot)\b")
LOCAL_CONFIRM_JOURNAL = re.compile(r"\b(?:advanceLocalProductConfirmationJournal|inspectLocalProductConfirmationJournal)\b")
# Product CPU policy is code-only, not an app/native admission entrance.
PRODUCT_CPU_FILE = MAIN + "CoreQaProductCpuAdmission.kt"
PRODUCT_CPU_SYMBOLS = re.compile(
    r"\b(?:CoreQaProductCpuAdmission|CoreQaProductHeavyArbiter|fromPinnedProductCpuManifest|"
    r"forPinnedProductCpuTest|reviewProductCpuBudget|reserveProductCpuTask|recordProductCpuOwnershipAttempt|"
    r"releaseUnusedProductCpuTask|finishProductCpuTask|readProductCpuDeviceResources|reserveProductCpuTaskFromStorage|"
    r"CoreQaProductCpuValidationReview|reviewProductCpuValidationObservation|CoreQaProtectedCpuTask|reserveProtectedProductCpuTask|recordProtectedCpuOwnershipAttempt|cancelUnusedProtectedCpuTask|completeProtectedCpuTask|reservePreparedFileAsrTask|requirePreparedFileModelBinding|prepareProductSummaryRuntime|reservePreparedSummaryRuntime|requirePreparedSummaryModelBinding|prepareProductValidationAttempt|requireValidationRequest)\b"
)
VALIDATION_SERVICE_FILE = MAIN + "IsolatedModelValidation.kt"
PRODUCT_VALIDATION_PROTOCOL_FILE = MAIN + "CoreQaIsolatedValidationProtocol.kt"
PRODUCT_VALIDATION_CLIENT_FILE = MAIN + "CoreQaIsolatedValidationClient.kt"
CPU_VALIDATION_OBSERVATION_FILES = {
    PRODUCT_CPU_FILE, VALIDATION_SERVICE_FILE, PRODUCT_VALIDATION_CLIENT_FILE, PRODUCT_VALIDATION_PROTOCOL_FILE,
    "core/model/src/main/kotlin/io/github/ioannes78/voica/model/CpuCandidateValidationObservation.kt",
    "engine/sherpa/src/main/kotlin/io/github/ioannes78/voica/sherpa/SherpaModelCandidateValidator.kt",
    "engine/fsmn/src/main/kotlin/io/github/ioannes78/voica/fsmn/FsmnModelCandidateValidator.kt",
    "engine/local-llm/src/main/kotlin/io/github/ioannes78/voica/localllm/LiteRtLmModelCandidateValidator.kt",
}
CPU_VALIDATION_OBSERVATION_SYMBOLS = re.compile(r"\b(?:CpuCandidateValidationObservation|CpuCandidateValidationCoverage|CpuCandidateBackendSelection|CpuCandidateCloseObservation|observeCpuCandidateValidation|observeCpuDiarizationBundleValidation)\b")
PRODUCT_EVIDENCE_FILE = MAIN + "CoreQaProductModelEvidenceReader.kt"
PRODUCT_EVIDENCE_SYMBOLS = re.compile(r"\b(?:CoreQaProductModelEvidenceReader|withVerifiedProductModelEvidence|CoreQaProtectedModelUse|acquireVerifiedProductModelUse|requireExactReadyModelBinding|requireExactValidationRecords|recheckValidationUnderParentLease|CoreQaValidationDiskCandidate)\b")
PRODUCT_VALIDATION_ATTEMPT_FILE = MAIN + "CoreQaProductValidationAttempt.kt"
PRODUCT_VALIDATION_IDENTITY = re.compile(r"\bCoreQaProductValidationAttempt\b")
PRODUCT_VALIDATION_DEATH = re.compile(r"\bCoreQaValidatorDeathObservation\b")
PRODUCT_VALIDATION_WIRE = re.compile(r"\b(?:CoreQaValidationEnvelope|CoreQaValidationRecordPin|validationJournalDigest|CoreQaValidationWire|CoreQaValidatorSessionBinder|CoreQaValidationWorkerPhase)\b")
PRODUCT_STORAGE_LEASE_FILE = MAIN + "CoreQaModelQuarantine.kt"
PRODUCT_STORAGE_LEASE_SYMBOLS = re.compile(r"\b(?:CoreQaProductStorageLease|acquireProductModelStorageLease|CoreQaProductStorageReleaseUnconfirmed)\b")
FILE_PIPELINE_RUNNER = MAIN + "FileTranscriptionPipelineRunner.kt"
FILE_PIPELINE_COORDINATOR = MAIN + "TranscriptionCoordinator.kt"
PRODUCT_DIARIZATION_COORDINATOR = MAIN + "DiarizationCoordinator.kt"
FILE_PIPELINE_SYMBOLS = re.compile(r"\b(?:runExistingFileTranscriptionPipeline|FileTranscriptionActiveModels|FileTranscriptionPipelineResult|bindExistingFilePipelineModels)\b")
PRODUCT_FILE_PREP = MAIN + "CoreQaProductFileTranscriptionPreparation.kt"
PRODUCT_FILE_PREP_SYMBOLS = re.compile(r"\b(?:CoreQaProductFileTranscriptionPreparation|CoreQaPreparedFileTranscription|prepareProductFileTranscription|fromPinnedProductFileTranscriptionManifest|forPinnedProductFilePreparationTest|requirePinnedPreparedFilePlan)\b")
PRODUCT_SUMMARY_PREP = MAIN + "CoreQaProductSummaryRuntimePreparation.kt"
PRODUCT_SUMMARY_RUNTIME = MAIN + "AppLocalLlmRuntime.kt"
PRODUCT_SUMMARY_SYMBOLS = re.compile(r"\b(?:CoreQaPreparedSummaryRuntime|CoreQaSummaryOutputShape|buildCoreQaPreparedSummaryRuntime)\b")
FROZEN_SUMMARY_GENERATE = re.compile(r"\bgenerateFrozenOfflineSummary\b")
PRODUCT_TASK_FILE = MAIN + "CoreQaProductTaskRequests.kt"
PRODUCT_TASK_SYMBOLS = re.compile(r"\b(?:buildProductFileAsrRequest|buildProductDiarizationRequest|buildProductSummaryRequest|CoreQaFileAsrSelection)\b")
# Match executable-looking direct references, including qualified constructor calls.
PRODUCT_FORBIDDEN = re.compile(
    r"\b(?:AppContainer|AppLocalLlmRuntime|LiteRtLocalLlmRuntime|LocalLlmRuntimeCoordinator|"
    r"AppModelManager|OfflineQaCoordinator|OfflineSummaryCoordinator|"
    r"DefaultModelInstallBackend|ModelStorage|IsolatedModelValidationClient|"
    r"SherpaModelCandidateValidator|LiteRtLmModelCandidateValidator|"
    r"TranscriptionCoordinator|DiarizationCoordinator|AutoDiarizationPostProcessor|"
    r"SherpaStage8TranscriptionEngineProvider|SherpaStage9DiarizationEngineProvider)\s*\("
    r"|\b(?:localLlmRuntime|createVoicaModelManager|createOfflineSummaryCoordinator|"
    r"createOfflineQaCoordinator|startForegroundService|takePersistableUriPermission)\s*\("
)
POLICY_DENIALS = (
    "allowsAutomaticModelUpdates", "allowsCustomExport", "allowsFullModelManager",
    "allowsNativeModelValidation", "allowsLocalLlmExecution", "allowsOfflineQa",
)

@lru_cache(maxsize=4096)
def validate_source_file(path, text):
    """Deterministic per-file lexical assertions. Cache only successful checks
    for identical path and immutable full text in the same Python process.
    A fresh CLI still scans every source; each mutation rechecks changed text.
    Exceptions are not cached and all cross-file checks run on every call."""
    if path not in (PRODUCT_CPU_FILE, PRODUCT_VALIDATION_ATTEMPT_FILE, PRODUCT_VALIDATION_CLIENT_FILE):
        assert PRODUCT_VALIDATION_IDENTITY.search(text) is None, f"Validation identity outside reviewed scope: {path}"
    if path not in (PRODUCT_VALIDATION_ATTEMPT_FILE, PRODUCT_VALIDATION_CLIENT_FILE):
        assert PRODUCT_VALIDATION_DEATH.search(text) is None, f"Death observation outside reviewed scope: {path}"
    if path not in (PRODUCT_VALIDATION_ATTEMPT_FILE, PRODUCT_VALIDATION_PROTOCOL_FILE, PRODUCT_EVIDENCE_FILE, VALIDATION_SERVICE_FILE, PRODUCT_VALIDATION_CLIENT_FILE):
        assert PRODUCT_VALIDATION_WIRE.search(text) is None, f"Validation protocol outside reviewed worker scope: {path}"
    if path == PRODUCT_SUMMARY_RUNTIME:
        assert PRODUCT_SUMMARY_SYMBOLS.findall(text) == ["CoreQaPreparedSummaryRuntime"]
    elif path not in (PRODUCT_SUMMARY_PREP, PRODUCT_CPU_FILE):
        assert PRODUCT_SUMMARY_SYMBOLS.search(text) is None, f"Product summary preparation outside reviewed implementation: {path}"
    assert FROZEN_SUMMARY_GENERATE.search(text) is None, f"Alternate frozen summary generation entry forbidden: {path}"
    if path == PRODUCT_SUMMARY_PREP:
        assert PRODUCT_FORBIDDEN.search(text) is None, "Summary preparation must not construct runtime owner"
        assert not re.search(r"\b(?:generate|persistCompleted|reserveProtectedProductCpuTask)\s*\(", text), "Summary preparation must not execute or persist"
    if path not in (FILE_PIPELINE_RUNNER, FILE_PIPELINE_COORDINATOR):
        assert FILE_PIPELINE_SYMBOLS.search(text) is None, f"Shared file pipeline outside existing coordinator: {path}"
    if path == PRODUCT_CPU_FILE:
        assert not re.search(r"\b(?:CoreQaProductFileTranscriptionPreparation|prepareProductFileTranscription|fromPinnedProductFileTranscriptionManifest|forPinnedProductFilePreparationTest)\b", text), "CPU policy may verify prepared metadata, not construct preparation owner"
    elif path == FILE_PIPELINE_COORDINATOR:
        assert PRODUCT_FILE_PREP_SYMBOLS.findall(text) == ["CoreQaPreparedFileTranscription"] * 2
    elif path != PRODUCT_FILE_PREP:
        assert PRODUCT_FILE_PREP_SYMBOLS.search(text) is None, f"Product file transcription outside reviewed scope: {path}"
    else:
        assert PRODUCT_FORBIDDEN.search(text) is None, "File preparation must not construct runtime owner"
        assert not re.search(r"\b(?:persistCompleted|reserveProtectedProductCpuTask|recordProtectedCpuOwnershipAttempt)\s*\(", text), "File preparation must not execute or persist"
    if path not in CPU_VALIDATION_OBSERVATION_FILES:
        assert CPU_VALIDATION_OBSERVATION_SYMBOLS.search(text) is None, f"CPU validation observation outside reviewed scope: {path}"
    if path in (PRODUCT_CPU_FILE, PRODUCT_VALIDATION_CLIENT_FILE, PRODUCT_VALIDATION_PROTOCOL_FILE):
        assert not re.search(r"\b(?:observeCpuCandidateValidation|observeCpuDiarizationBundleValidation)\b", text), "CPU policy/transport must not invoke engines"
    if path == VALIDATION_SERVICE_FILE:
        # Only the guarded worker implementation may observe native validation.
        for symbol, expected in (("CpuCandidateValidationObservation", 2),
                                 ("observeCpuCandidateValidation", 3),
                                 ("observeCpuDiarizationBundleValidation", 1)):
            assert len(re.findall(r"\b" + symbol + r"\b", text)) == expected, f"Unexpected native observation entry: {symbol}"
    if path != PRODUCT_CONFIRM_FILE:
        assert PRODUCT_CONFIRM_SYMBOLS.search(text) is None, f"Product confirmation outside reviewed scope: {path}"
    if path not in (PRODUCT_CPU_FILE, PRODUCT_EVIDENCE_FILE, PRODUCT_STORAGE_LEASE_FILE):
        assert PRODUCT_STORAGE_LEASE_SYMBOLS.search(text) is None, f"Product protected storage outside reviewed scope: {path}"
    if path not in (PRODUCT_CPU_FILE, PRODUCT_EVIDENCE_FILE, VALIDATION_SERVICE_FILE):
        assert PRODUCT_EVIDENCE_SYMBOLS.search(text) is None, f"Product evidence reader outside reviewed scope: {path}"
    if path not in (PRODUCT_CPU_FILE, PRODUCT_TASK_FILE, PRODUCT_FILE_PREP, PRODUCT_SUMMARY_PREP):
        assert PRODUCT_TASK_SYMBOLS.search(text) is None, f"Product task request outside reviewed scope: {path}"
    if path != PRODUCT_VALIDATION_CLIENT_FILE:
        assert not re.search(r"\b(?:CoreQaIsolatedValidationClient|CoreQaValidationTerminalObservation|CoreQaValidatorCallLane)\b", text), f"Validator parent outside reviewed candidate: {path}"
    if path == FILE_PIPELINE_COORDINATOR:
        assert PRODUCT_CPU_SYMBOLS.findall(text) == [
            "CoreQaProductCpuAdmission", "CoreQaProductCpuAdmission", "CoreQaProtectedCpuTask",
            "reservePreparedFileAsrTask", "recordProtectedCpuOwnershipAttempt",
            "completeProtectedCpuTask", "cancelUnusedProtectedCpuTask",
        ], "Unexpected product CPU call in the shared transcription coordinator"
        assert text.count("fun startPreparedProductFile(") == 1
        assert text.count("check(CoreQaPolicy.allowsProductFileInference(") == 3
        entry = text[text.index("fun startPreparedProductFile("):text.index("private fun startFile(")]
        assert entry.index("check(CoreQaPolicy.allowsProductFileInference(") < entry.index("return startFile(")
        assert "check(product == null) { \"CoreQA product native release is unqualified\" }" in text
        assert text.index("check(product == null)") < text.index("transcriptionRepository.persistCompleted(")
        assert "completeProtectedCpuTask(retained, releaseConfirmed = false)" in text
    elif path == PRODUCT_DIARIZATION_COORDINATOR:
        assert PRODUCT_CPU_SYMBOLS.findall(text) == [
            "CoreQaProductCpuAdmission", "CoreQaProductCpuAdmission", "CoreQaProtectedCpuTask",
            "recordProtectedCpuOwnershipAttempt", "completeProtectedCpuTask", "cancelUnusedProtectedCpuTask",
        ], "Unexpected product CPU call in the existing speaker coordinator"
        assert text.count("fun startProtectedProductDiarization(") == 1
        assert text.count("check(CoreQaPolicy.allowsProductDiarizationInference(") == 3
        entry = text[text.index("fun startProtectedProductDiarization("):text.index("fun start(")]
        assert entry.index("check(CoreQaPolicy.allowsProductDiarizationInference(") < entry.index("scope.launch")
        assert len(re.findall(r'check\(product == null\) \{ "CoreQA product native release is unqualified" \}\s+diarizationRepository\.persistCompletedRun\(', text)) == 3
        assert text.count("diarizationRepository.persistCompletedRun(") == 3
        assert text.count("reservePreparedDiarizationTask(") == text.count("bindPreparedDiarizationModels(") == 1
        assert "completeProtectedCpuTask(retained, releaseConfirmed = false)" in text
    elif path == PRODUCT_SUMMARY_RUNTIME:
        assert PRODUCT_CPU_SYMBOLS.findall(text) == [
            "CoreQaProductCpuAdmission", "reservePreparedSummaryRuntime",
            "recordProtectedCpuOwnershipAttempt", "completeProtectedCpuTask", "cancelUnusedProtectedCpuTask",
        ], "Unexpected product CPU call in existing summary runtime"
        assert text.count("fun generateProtectedProductSummary(") == 1
        summary = text[text.index("fun generateProtectedProductSummary("):text.index("private suspend fun generateResolved(")]
        assert summary.count("check(CoreQaPolicy.allowsProductSummaryInference(") == 2
        assert summary.index("check(CoreQaPolicy.allowsProductSummaryInference(") < summary.index("reservePreparedSummaryRuntime(")
        assert "check(effective == prepared.cpuRequest.effectiveSummaryConfig)" in summary
        assert "error(\"CoreQA product native release is unqualified\")" in summary
        assert "completeProtectedCpuTask(retained, releaseConfirmed = false)" in summary
        assert text.count("executionController.generate(") == 1
        assert text.count("generateResolved(") == 3
    elif path not in (PRODUCT_CPU_FILE, PRODUCT_VALIDATION_CLIENT_FILE):
        assert PRODUCT_CPU_SYMBOLS.search(text) is None, f"Product CPU policy outside reviewed implementation: {path}"
    if path != FILE_PIPELINE_COORDINATOR:
        assert not re.search(r"\bstartPreparedProductFile\b", text), f"Product file entry not authorized: {path}"
    if path not in (PRODUCT_EVIDENCE_FILE, PRODUCT_CPU_FILE, FILE_PIPELINE_COORDINATOR):
        assert not re.search(r"\bbindProtectedFileModels\b", text), f"Bound product model path outside reviewed implementation: {path}"
    if path not in (MAIN + "CoreQaPolicy.kt", PRODUCT_EVIDENCE_FILE, PRODUCT_CPU_FILE, FILE_PIPELINE_COORDINATOR):
        assert not re.search(r"\ballowsProductFileInference\b", text), f"Product inference policy outside reviewed implementation: {path}"
    if path != PRODUCT_SUMMARY_RUNTIME:
        assert not re.search(r"\bgenerateProtectedProductSummary\b", text), f"Product summary entry not authorized: {path}"
    if path not in (PRODUCT_EVIDENCE_FILE, PRODUCT_CPU_FILE, PRODUCT_SUMMARY_RUNTIME):
        assert not re.search(r"\bbindProtectedSummaryModel\b", text), f"Bound summary model outside reviewed implementation: {path}"
    if path not in (MAIN + "CoreQaPolicy.kt", PRODUCT_EVIDENCE_FILE, PRODUCT_CPU_FILE, PRODUCT_SUMMARY_RUNTIME):
        assert not re.search(r"\ballowsProductSummaryInference\b", text), f"Product summary policy outside reviewed implementation: {path}"
    if path != PRODUCT_DIARIZATION_COORDINATOR:
        assert not re.search(r"\bstartProtectedProductDiarization\b", text), f"Product speaker entry not authorized: {path}"
    if path not in (PRODUCT_CPU_FILE, PRODUCT_DIARIZATION_COORDINATOR):
        assert not re.search(r"\b(?:reservePreparedDiarizationTask|bindPreparedDiarizationModels)\b", text), f"Protected speaker admission outside reviewed implementation: {path}"
    if path not in (PRODUCT_EVIDENCE_FILE, PRODUCT_CPU_FILE):
        assert not re.search(r"\bbindProtectedDiarizationModels\b", text), f"Bound speaker model outside reviewed implementation: {path}"
    if path not in (MAIN + "CoreQaPolicy.kt", PRODUCT_EVIDENCE_FILE, PRODUCT_CPU_FILE, PRODUCT_DIARIZATION_COORDINATOR):
        assert not re.search(r"\ballowsProductDiarizationInference\b", text), f"Product speaker policy outside reviewed implementation: {path}"
    if path not in (LOCAL_CONFIRM_STORAGE, PRODUCT_CONFIRM_FILE):
        assert LOCAL_CONFIRM_WRITE.search(text) is None, f"Local confirmation write outside storage: {path}"
    if path not in (LOCAL_CONFIRM_STORAGE, LOCAL_JOURNAL_FILE):
        assert LOCAL_CONFIRM_READ.search(text) is None, f"Local confirmation read outside storage/journal: {path}"
    if path in (PRODUCT_EVIDENCE_FILE, LOCAL_OWNER):
        assert not re.search(r"\badvanceLocalProductConfirmationJournal\b", text), "Read-only confirmation access must not write confirmation journal"
    elif path not in (LOCAL_JOURNAL_FILE, PRODUCT_CONFIRM_FILE):
        assert LOCAL_CONFIRM_JOURNAL.search(text) is None, f"Local confirmation journal outside store: {path}"
    if path == PRODUCT_INSTALL_ADAPTER:
        assert text.count(PRODUCT_GEMMA_QUARANTINE_BODY) == 1, "Exact guarded Gemma quarantine calls changed"
        assert text.count("quarantine.stage(") == text.count("quarantine.discard(") == 1, "Extra Gemma quarantine writer"
        assert text.count("resolver.query(") == text.count("resolver.openFileDescriptor(") == 1, "Extra document provider read"
        assert text.count(PRODUCT_LOCAL_SOURCE_GATE) == 1, "Exact local provider read gate changed"
        assert text.index(PRODUCT_LOCAL_SOURCE_GATE) < text.index("val resolver = application.contentResolver"), "Read gate must precede provider access"
        assert text.count(PRODUCT_INSTALL_ADAPTER_BODY) == 1, "Exact guarded installation call changed"
        assert text.count(PRODUCT_SPEECH_ADAPTER_BODY) == 1, "Exact guarded speech installation calls changed"
        assert LOCAL_OWNER_SYMBOLS.search(text.replace(PRODUCT_INSTALL_ADAPTER_BODY, "").replace(PRODUCT_SPEECH_ADAPTER_BODY, "")) is None, "Additional product install reference"
    elif path != LOCAL_OWNER:
        assert LOCAL_OWNER_SYMBOLS.search(text) is None, f"Local install owner outside reviewed scope: {path}"
    for symbol, implementation in LOCAL_OWNER_HELPERS.items():
        if path not in (LOCAL_OWNER, implementation) and not (path in (PRODUCT_CPU_FILE, PRODUCT_CONFIRM_FILE, PRODUCT_FILE_PREP, VALIDATION_SERVICE_FILE) and symbol == "readProductInstallSnapshots"):
            assert not re.search(r"\b" + symbol + r"\b", text), f"Local install helper outside reviewed scope: {path}"
    if path in (PRODUCT_EVIDENCE_FILE, PRODUCT_CONFIRM_FILE):
        assert not re.search(r"\b(?:beginLocalProductInstall|advanceLocalProductInstall)\b", text), "Evidence or confirmation owner must not write installation journal"
    elif path not in (LOCAL_JOURNAL_FILE, LOCAL_OWNER):
        assert LOCAL_JOURNAL_CALLS.search(text) is None, f"Local journal path outside reviewed implementation: {path}"
    if path not in LOCAL_STAGE_FILES and path != LOCAL_OWNER:
        match = LOCAL_STAGE_CALLS.search(text)
        assert match is None, f"Local staging path outside reviewed implementation: {path}"
    if path not in HOST_FILES:
        match = HOST_SYMBOLS.search(text)
        assert match is None, f"Host-only CoreQA symbol outside reviewed scope: {path}: {match.group(0) if match else ''}"
    if path.startswith(PRODUCT):
        match = PRODUCT_FORBIDDEN.search(text)
        assert match is None, f"CoreQA product direct owner/permission entry: {path}: {match.group(0) if match else ''}"

def validate(sources):
    assert HOST_FILES <= sources.keys(), "Missing CoreQA scoped host source"
    assert LOCAL_STAGE_FILES <= sources.keys(), "Missing scoped local storage implementation"
    assert LOCAL_JOURNAL_FILE in sources, "Missing strict local journal implementation"
    assert LOCAL_OWNER in sources, "Missing scoped local product owner"
    assert PRODUCT_INSTALL_ADAPTER in sources, "Missing guarded installation adapter"
    assert PRODUCT_CPU_FILE in sources, "Missing product CPU policy"
    cpu = sources[PRODUCT_CPU_FILE]
    task = cpu[cpu.index("internal class CoreQaProtectedCpuTask "):]
    arbiter = cpu[cpu.index("internal class CoreQaProductHeavyArbiter "):cpu.index("internal class CoreQaProtectedCpuTask ")]
    for symbol in ("bindProtectedFileModels", "bindProtectedSummaryModel", "bindProtectedDiarizationModels"):
        assert task.count(f"fun {symbol}(") == 1 and f"fun {symbol}(" not in arbiter, f"Protected model binding must belong to task: {symbol}"
    assert PRODUCT_VALIDATION_ATTEMPT_FILE in sources, "Missing scoped validator observation"
    assert PRODUCT_VALIDATION_PROTOCOL_FILE in sources, "Missing scoped validator handshake"
    assert PRODUCT_VALIDATION_CLIENT_FILE in sources, "Missing protected validator parent candidate"
    client = sources[PRODUCT_VALIDATION_CLIENT_FILE]
    assert "check(CoreQaPolicy.allowsProductCpuValidation(application.packageName))" in client
    assert client.index("check(CoreQaPolicy.allowsProductCpuValidation(application.packageName))") < client.index("application.bindService(")
    assert "val confirmsNativeRelease: Boolean get() = false" in client
    assert "val authorizesConfirmation: Boolean get() = false" in client
    assert client.count("completeProtectedCpuTask(scope, releaseConfirmed = false)") == 1
    assert client.count("completeProtectedCpuTask(") == 1
    assert "CoreQaValidatorDeathObservation.observe(attempt, remote)" in client
    assert "ApplicationExitInfo.REASON_EXIT_SELF" in client
    assert client.count("control.call(10_000L)") == 6
    assert "withTimeout(timeoutMs) { result.await() }" in client
    assert "if (!abandoned.get()) {" in client and "abandoned.set(true)" in client
    assert "executor.shutdown()" in client and "shutdownNow" not in client
    assert client.index("completeProtectedCpuTask(scope, releaseConfirmed = false)") < client.index("control.close()")
    assert client.index("control.close()") < client.rindex("application.unbindService(connection)")
    assert not re.search(r"\b(?:confirmProductModelAfterValidation|activateConfirmedProductModel|killProcess|exitProcess)\s*\(", client), "Parent observation cannot write confirmation or kill processes"
    protocol = sources[PRODUCT_VALIDATION_PROTOCOL_FILE]
    assert "check(CoreQaPolicy.allowsProductCpuValidation(application.packageName))" in protocol
    assert "processClaimed.compareAndSet(false, true)" in protocol
    assert "phase == CoreQaValidationWorkerPhase.HANDSHAKEN" in protocol
    assert protocol.count("kotlin.system.exitProcess(0)") == 1
    assert "phase = CoreQaValidationWorkerPhase.EXIT_REQUESTED" in protocol
    assert "Application.getProcessName() == application.packageName + MODEL_VALIDATOR_PROCESS_SUFFIX" in protocol
    assert not re.search(r"\b(?:bindService|startService|killProcess|confirmProductModelAfterValidation|completeProtectedCpuTask)\s*\(", protocol), "Handshake must not initiate a binding or authorize release"
    scoped_service = sources[VALIDATION_SERVICE_FILE]
    assert "if (!CoreQaPolicy.allowsProductCpuValidation(packageName)) return null" in scoped_service
    assert "return CoreQaValidatorSessionBinder.create(application, intent, scope, ::validateCoreQaCandidate)" in scoped_service
    assert "check(CoreQaPolicy.allowsProductCpuValidation(packageName)) { CoreQaPolicy.EXECUTION_DENIED }" in scoped_service
    assert scoped_service.count("::validateCoreQaCandidate") == 1
    assert scoped_service.count("fun validateCoreQaCandidate(") == 1
    attempt = sources[PRODUCT_VALIDATION_ATTEMPT_FILE]
    assert "val confirmsNativeRelease: Boolean get() = false" in attempt
    assert "val authorizesConfirmation: Boolean get() = false" in attempt
    assert not re.search(r"\b(?:bindService|startService|killProcess|confirmProductModelAfterValidation|completeProtectedCpuTask)\s*\(", attempt), "Validation observation must not run or authorize"
    assert FILE_PIPELINE_RUNNER in sources and FILE_PIPELINE_COORDINATOR in sources, "Missing shared file transcription runner"
    assert PRODUCT_DIARIZATION_COORDINATOR in sources, "Missing existing protected speaker coordinator"
    assert PRODUCT_SUMMARY_PREP in sources, "Missing scoped summary runtime preparation"
    assert PRODUCT_FILE_PREP in sources, "Missing product file transcription preparation"
    assert CPU_VALIDATION_OBSERVATION_FILES <= sources.keys(), "Missing CPU validation observation implementation"
    assert PRODUCT_CONFIRM_FILE in sources, "Missing scoped product confirmation transaction"
    confirm = sources[PRODUCT_CONFIRM_FILE]
    assert "check(fixtureWriteScope)" in confirm, "Confirmation fixture write guard missing"
    assert "inventory, fixtureWriteScope = false)" in confirm, "Real pinned confirmation factory must be read-only"
    assert PRODUCT_EVIDENCE_FILE in sources and PRODUCT_TASK_FILE in sources, "Missing product model evidence/task plan"
    for path, text in sources.items():
        validate_source_file(path, text)
    policy = sources[MAIN + "CoreQaPolicy.kt"]
    assert "fun allowsProductModelInstallation(applicationId: String): Boolean = isCoreQa(applicationId) && false" in policy, "Actual installation lock must remain false"
    assert policy.count("fun allowsProductModelInstallation(") == 1
    assert "fun allowsProductSpeechImport(applicationId: String): Boolean = isCoreQa(applicationId) && false" in policy
    assert policy.count("fun allowsProductSpeechImport(") == 1
    assert "fun allowsProductCpuValidation(applicationId: String): Boolean = isCoreQa(applicationId) && false" in policy
    assert policy.count("fun allowsProductCpuValidation(") == 1
    for operation in ("allowsProductGemmaImport", "allowsProductGemmaDiscard", "allowsProductFileInference", "allowsProductSummaryInference", "allowsProductDiarizationInference"):
        assert f"fun {operation}(applicationId: String): Boolean = isCoreQa(applicationId) && false" in policy
        assert policy.count(f"fun {operation}(") == 1
    foreground = sources[MAIN + "CoreQaForegroundModelImport.kt"]
    assert "private val allowInstall: () -> Boolean = { false }" in foreground
    assert "private val allowSpeechImport: () -> Boolean = { false }" in foreground
    assert "check(allowInstall() && !current.hasLocalInstallState())" in foreground
    for name in POLICY_DENIALS:
        assert re.search(r"fun\s+" + name + r"\(applicationId:\s*String\):\s*Boolean\s*=\s*!isCoreQa\(applicationId\)", policy), name
    runtime = sources[MAIN + "AppLocalLlmRuntime.kt"]
    assert runtime.index("CoreQaPolicy.allowsLocalLlmExecution(applicationId)") < runtime.index("modelManager.activeModel(")
    registry = runtime[runtime.index("private object AppLocalLlmRuntimeRegistry"):]
    assert registry.index("CoreQaPolicy.allowsLocalLlmExecution(") < registry.index("byContainer.getOrPut(")
    validation = sources[MAIN + "IsolatedModelValidation.kt"]
    assert "check(CoreQaPolicy.allowsNativeModelValidation(application.packageName))" in validation
    assert "if (!CoreQaPolicy.allowsNativeModelValidation(packageName)) return null" in validation
    manager = sources[MAIN + "AppModelManager.kt"]
    assert "check(CoreQaPolicy.allowsFullModelManager(application.packageName))" in manager
    for name in ("LocalAudioExportCoordinator.kt", "ContentTextExportCoordinator.kt"):
        exporter = sources[MAIN + name]
        assert exporter.count("!CoreQaPolicy.allowsCustomExport(appContext.packageName)") >= 2, name
        assert "CoreQaPolicy.exportDirectory(appContext.packageName)" in exporter, name
    text_export = sources[MAIN + "ContentTextExportCoordinator.kt"]
    downloads = text_export[text_export.index("suspend fun exportToDownloads("):text_export.index("suspend fun exportToTree(")]
    assert downloads.index("if (CoreQaPolicy.allowsCustomExport(appContext.packageName))") < downloads.index("destinationStore.current().treeUri")
    for path, text in sources.items():
        if path.startswith(PRODUCT):
            assert not re.search(r"\b(?:prepareShare|copyToClipboard|exportToTree|exportToUri)\s*\(", text), f"External content destination in CoreQA: {path}"
    importer = sources[MAIN + "LocalAudioImportCoordinator.kt"]
    for name in ("allowsImportProvider", "allowsImportSize", "allowsImportContainer"):
        assert "CoreQaPolicy." + name + "(" in importer, name
    qa = sources[MAIN + "OfflineQaCoordinator.kt"]
    assert "executionAllowed = { CoreQaPolicy.allowsOfflineQa(context.applicationContext.packageName) }" in qa

def collect(root):
    result = {}
    for top in ("app/src", "core", "engine"):
        for p in (root / top).rglob("*"):
            if not p.is_file() or p.suffix not in (".kt", ".java"):
                continue
            rel = p.relative_to(root)
            if "src" not in rel.parts or any(part in ("test", "androidTest", "testFixtures", "build") for part in rel.parts):
                continue
            result[rel.as_posix()] = p.read_text(encoding="utf-8")
    return result

if __name__ == "__main__":
    validate(collect(ROOT))
    print("COREQA_SOURCE_BOUNDARY_R19 hostOnlyReferences=true productOwnerDenied=true runtimeEntryDenied=true offlineQaDenied=true lexicalOnly=true")
