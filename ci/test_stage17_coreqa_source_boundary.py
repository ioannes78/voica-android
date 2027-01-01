import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("boundary", Path(__file__).with_name("verify-stage17-coreqa-source-boundary.py"))
boundary = importlib.util.module_from_spec(spec)
spec.loader.exec_module(boundary)

class CoreQaSourceBoundaryTest(unittest.TestCase):
    def setUp(self):
        self.sources = boundary.collect(boundary.ROOT)

    def test_current_sources_pass(self):
        boundary.validate(self.sources)

    def test_scoped_validator_observation_cannot_admit_native_execution_or_confirmation(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt"):
            for symbol in ("prepareProductValidationAttempt", "requireExactValidationRecords",
                           "CoreQaProductValidationAttempt", "CoreQaValidatorDeathObservation"):
                mutated = dict(self.sources)
                mutated[path] = f"fun bypass() = {symbol}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        for change in (
            lambda text: text.replace("val confirmsNativeRelease: Boolean get() = false", "val confirmsNativeRelease: Boolean get() = true"),
            lambda text: text.replace("val authorizesConfirmation: Boolean get() = false", "val authorizesConfirmation: Boolean get() = true"),
            lambda text: text + "\nfun bypass() = bindService()",
        ):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_VALIDATION_ATTEMPT_FILE] = change(mutated[boundary.PRODUCT_VALIDATION_ATTEMPT_FILE])
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_ta_parent_observation_cannot_authorize_release(self):
        for change in (
            lambda text: text.replace("completeProtectedCpuTask(scope, releaseConfirmed = false)",
                                      "completeProtectedCpuTask(scope, releaseConfirmed = true)"),
            lambda text: text.replace("val confirmsNativeRelease: Boolean get() = false",
                                      "val confirmsNativeRelease: Boolean get() = true"),
            lambda text: text.replace("val authorizesConfirmation: Boolean get() = false",
                                      "val authorizesConfirmation: Boolean get() = true"),
            lambda text: text.replace("ApplicationExitInfo.REASON_EXIT_SELF", "0"),
        ):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_VALIDATION_CLIENT_FILE] = change(mutated[boundary.PRODUCT_VALIDATION_CLIENT_FILE])
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)
        mutated = dict(self.sources)
        mutated["app/src/coreQaProduct/java/Injected.kt"] = "fun bypass() = CoreQaIsolatedValidationClient()"
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)

    def test_ta_parent_control_timeout_cannot_be_bypassed(self):
        for change in (
            lambda text: text.replace("control.call(10_000L) { exchange(remote, envelope, CoreQaValidationWire.START) }",
                                      "exchange(remote, envelope, CoreQaValidationWire.START)"),
            lambda text: text.replace("if (!abandoned.get()) {", "if (true) {"),
            lambda text: text.replace("executor.shutdown()", "executor.shutdownNow()"),
        ):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_VALIDATION_CLIENT_FILE] = change(mutated[boundary.PRODUCT_VALIDATION_CLIENT_FILE])
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)
        mutated = dict(self.sources)
        mutated[boundary.MAIN + "Injected.kt"] = "fun bypass() = CoreQaValidatorCallLane()"
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)

    def test_ta_worker_handshake_remains_denied_outside_reviewed_scope(self):
        mutated = dict(self.sources)
        mutated[boundary.MAIN + "CoreQaPolicy.kt"] = mutated[boundary.MAIN + "CoreQaPolicy.kt"].replace(
            "fun allowsProductCpuValidation(applicationId: String): Boolean = isCoreQa(applicationId) && false",
            "fun allowsProductCpuValidation(applicationId: String): Boolean = isCoreQa(applicationId) && true")
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)
        for path, change in (
            (boundary.VALIDATION_SERVICE_FILE, lambda text: text.replace(
                "if (!CoreQaPolicy.allowsProductCpuValidation(packageName)) return null", "if (false) return null")),
            (boundary.PRODUCT_VALIDATION_PROTOCOL_FILE, lambda text: text.replace(
                "processClaimed.compareAndSet(false, true)", "true")),
            (boundary.PRODUCT_VALIDATION_PROTOCOL_FILE, lambda text: text + "\nfun bypass() = bindService()"),
        ):
            mutated = dict(self.sources)
            mutated[path] = change(mutated[path])
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)
        for name in ("CoreQaValidationEnvelope", "CoreQaValidatorSessionBinder", "CoreQaValidationWire",
                     "recheckValidationUnderParentLease"):
            mutated = dict(self.sources)
            mutated["app/src/coreQaProduct/java/Injected.kt"] = f"fun bypass() = {name}()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_protected_prepared_file_binding_is_not_an_execution_entry(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt",
                     boundary.PRODUCT_FILE_PREP, boundary.LOCAL_OWNER):
            for name in ("reservePreparedFileAsrTask", "requirePreparedFileModelBinding", "requireExactReadyModelBinding"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        mutated = dict(self.sources)
        mutated[boundary.PRODUCT_CPU_FILE] += "\nfun bypass() = prepareProductFileTranscription()"
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)

    def test_summary_preparation_and_alternate_generation_are_not_entry_points(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt"):
            for name in ("prepareProductSummaryRuntime", "reservePreparedSummaryRuntime",
                         "buildCoreQaPreparedSummaryRuntime", "generateFrozenOfflineSummary"):
                mutated = dict(self.sources)
                mutated[path] = f"fun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        for path in (boundary.MAIN + "AppLocalLlmRuntime.kt", boundary.MAIN + "OfflineSummaryCoordinator.kt"):
            mutated = dict(self.sources)
            mutated[path] = mutated.get(path, "") + "\nfun bypass() = generateFrozenOfflineSummary()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)
        mutated = dict(self.sources)
        mutated[boundary.PRODUCT_SUMMARY_PREP] += "\nfun bypass() = generate()"
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)

    def test_shared_file_pipeline_not_called_from_coreqa(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.PRODUCT_FILE_PREP,
                     boundary.MAIN + "Injected.kt"):
            mutated = dict(self.sources)
            mutated[path] = mutated.get(path, "") + "\nfun bypass() = runExistingFileTranscriptionPipeline()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_host_reference_in_product_or_ordinary_app_rejected(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt",
                     "engine/local-llm/src/main/kotlin/Injected.kt"):
            mutated = dict(self.sources)
            mutated[path] = "fun bypass() = CoreQaScopedInstallJournal"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_product_owner_and_persisted_grant_rejected(self):
        for snippet in ("fun bypass() = AppContainer()", "fun bypass() = takePersistableUriPermission(uri, flags)",
                        "fun bypass() = localLlmRuntime(context)",
                        "fun bypass() = createVoicaModelManager(app, registry)",
                        "fun bypass() = TranscriptionCoordinator()",
                        "fun bypass() = DiarizationCoordinator()",
                        "fun bypass() = createOfflineSummaryCoordinator(app, container, scope)"):
            mutated = dict(self.sources)
            mutated["app/src/coreQaProduct/java/Injected.kt"] = snippet
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_local_product_staging_is_not_admitted_to_app_or_worker(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt",
                     "engine/local-llm/src/main/kotlin/Injected.kt"):
            for name in ("createFreshLocalStagingDirectory", "stageVerifiedLocalPackage",
                         "extractVerifiedLocalPackage", "inspectLocalUnconfirmedModel", "promoteLocalUnconfirmedModel"):
                mutated = dict(self.sources)
                mutated[path] = f"fun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)

    def test_local_product_journal_is_not_admitted_to_app_or_worker(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt",
                     "engine/local-llm/src/main/kotlin/Injected.kt"):
            for name in ("readLocalProductInstallRecords", "beginLocalProductInstall", "advanceLocalProductInstall"):
                mutated = dict(self.sources)
                mutated[path] = f"fun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)

    def test_product_install_owner_and_helpers_are_not_admitted(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt",
                     "engine/local-llm/src/main/kotlin/Injected.kt"):
            for name in ("CoreQaProductInstallTransaction", "installUnconfirmedLocalProduct",
                         "inspectUnconfirmedLocalProduct", "fromPinnedLocalProductManifest",
                         "forLocalProductTestFixture", "withVerifiedLocalPackageLease", "readProductInstallSnapshots",
                         "fromPinnedLocalSpeechManifest", "forLocalSpeechProductTestFixture", "importLocalSpeechPackage",
                         "installUnconfirmedLocalSpeechPackage", "inspectUnconfirmedLocalSpeechPackage"):
                mutated = dict(self.sources)
                mutated[path] = f"fun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)

    def test_guarded_install_adapter_cannot_open_actual_installation_or_add_caller(self):
        mutated = dict(self.sources)
        mutated[boundary.MAIN + "CoreQaPolicy.kt"] = mutated[boundary.MAIN + "CoreQaPolicy.kt"].replace(
            "isCoreQa(applicationId) && false", "isCoreQa(applicationId) && true")
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)
        for change in (
            lambda text: text.replace("check(CoreQaPolicy.allowsProductModelInstallation(application.packageName))",
                                      "check(true)"),
            lambda text: text + "\nfun bypass() = installUnconfirmedLocalProduct()",
            lambda text: text.replace("check(CoreQaPolicy.allowsProductSpeechImport(application.packageName))", "check(true)"),
            lambda text: text + "\nfun bypassSpeech() = fromPinnedLocalSpeechManifest()",
            lambda text: text.replace("check(CoreQaPolicy.allowsProductGemmaImport(application.packageName))", "check(true)"),
            lambda text: text.replace("check(CoreQaPolicy.allowsProductGemmaDiscard(application.packageName))", "check(true)"),
            lambda text: text + "\nfun bypassGemma() = quarantine.discard()",
        ):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_INSTALL_ADAPTER] = change(mutated[boundary.PRODUCT_INSTALL_ADAPTER])
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_local_confirmation_is_not_admitted_to_product_owner(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.LOCAL_OWNER, boundary.MAIN + "Injected.kt"):
            for name in ("writeLocalConfirmationMarker", "writeLocalActivationPointer",
                         "inspectLocalConfirmationState", "matchesLocalConfirmationRoot",
                         "advanceLocalProductConfirmationJournal", "inspectLocalProductConfirmationJournal"):
                mutated = dict(self.sources)
                if path == boundary.LOCAL_OWNER and name == "inspectLocalProductConfirmationJournal":
                    continue  # reviewed read-only use for stable prior installs
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)

    def test_product_confirmation_is_fixture_gated_and_has_no_app_caller(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.LOCAL_OWNER, boundary.MAIN + "Injected.kt"):
            for name in ("CoreQaProductConfirmationTransaction", "CoreQaProductConfirmationReview",
                         "fromPinnedProductConfirmationManifest", "forProductConfirmationFixture",
                         "reviewProductConfirmation", "confirmProductModelAfterValidation",
                         "activateConfirmedProductModel", "recoverProductActivation"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        for original, replacement in (("check(fixtureWriteScope)", "check(true)"),
                                      ("inventory, fixtureWriteScope = false)", "inventory, fixtureWriteScope = true)")):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_CONFIRM_FILE] = mutated[boundary.PRODUCT_CONFIRM_FILE].replace(original, replacement)
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)
        for name in ("beginLocalProductInstall", "advanceLocalProductInstall"):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_CONFIRM_FILE] += f"\nfun bypass() = {name}()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_product_cpu_policy_not_admitted_to_execution(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.LOCAL_OWNER, boundary.MAIN + "Injected.kt"):
            for name in ("CoreQaProductCpuAdmission", "CoreQaProductHeavyArbiter", "fromPinnedProductCpuManifest",
                         "forPinnedProductCpuTest", "reviewProductCpuBudget", "reserveProductCpuTask",
                         "recordProductCpuOwnershipAttempt", "releaseUnusedProductCpuTask", "finishProductCpuTask",
                         "readProductCpuDeviceResources", "CoreQaProductCpuValidationReview", "reviewProductCpuValidationObservation", "CoreQaProtectedCpuTask", "reserveProtectedProductCpuTask",
                         "recordProtectedCpuOwnershipAttempt", "cancelUnusedProtectedCpuTask", "completeProtectedCpuTask"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)

    def test_native_token_observations_are_not_admitted_to_app_or_policy_execution(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "IsolatedModelValidation.kt",
                     boundary.MAIN + "Injected.kt", boundary.LOCAL_OWNER):
            for name in ("CpuCandidateValidationObservation", "observeCpuCandidateValidation",
                         "observeCpuDiarizationBundleValidation"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        for path in (boundary.PRODUCT_CPU_FILE, boundary.PRODUCT_VALIDATION_CLIENT_FILE,
                     boundary.PRODUCT_VALIDATION_PROTOCOL_FILE):
            for name in ("observeCpuCandidateValidation", "observeCpuDiarizationBundleValidation"):
                mutated = dict(self.sources)
                mutated[path] += f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)

    def test_product_file_runtime_bridge_does_not_open_host_or_native_release(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt", boundary.LOCAL_OWNER):
            for name in ("startPreparedProductFile", "bindProtectedFileModels", "allowsProductFileInference",
                         "bindExistingFilePipelineModels"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        path = boundary.FILE_PIPELINE_COORDINATOR
        for before, after in (
            ("completeProtectedCpuTask(retained, releaseConfirmed = false)",
             "completeProtectedCpuTask(retained, releaseConfirmed = true)"),
            ('check(product == null) { "CoreQA product native release is unqualified" }', "check(true)"),
            ("check(CoreQaPolicy.allowsProductFileInference(app.packageName))", "check(true)"),
        ):
            mutated = dict(self.sources)
            assert before in mutated[path]
            mutated[path] = mutated[path].replace(before, after)
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_product_summary_runtime_bridge_does_not_open_host_or_native_release(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt", boundary.LOCAL_OWNER):
            for name in ("generateProtectedProductSummary", "bindProtectedSummaryModel", "allowsProductSummaryInference"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        path = boundary.PRODUCT_SUMMARY_RUNTIME
        for before, after in (
            ("completeProtectedCpuTask(retained, releaseConfirmed = false)",
             "completeProtectedCpuTask(retained, releaseConfirmed = true)"),
            ('error("CoreQA product native release is unqualified")', "generated"),
            ("check(effective == prepared.cpuRequest.effectiveSummaryConfig)", "check(true)"),
        ):
            mutated = dict(self.sources)
            assert before in mutated[path]
            mutated[path] = mutated[path].replace(before, after)
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_product_file_preparation_cannot_be_called_by_application_or_workers(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.MAIN + "Injected.kt", boundary.LOCAL_OWNER):
            for name in ("CoreQaProductFileTranscriptionPreparation", "prepareProductFileTranscription",
                         "fromPinnedProductFileTranscriptionManifest", "forPinnedProductFilePreparationTest"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        for name in ("persistCompleted", "reserveProtectedProductCpuTask", "TranscriptionCoordinator"):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_FILE_PREP] += f"\nfun bypass() = {name}()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_product_evidence_and_task_plans_do_not_open_app_or_write_paths(self):
        for path in ("app/src/coreQaProduct/java/Injected.kt", boundary.LOCAL_OWNER, boundary.MAIN + "Injected.kt"):
            for name in ("CoreQaProductModelEvidenceReader", "withVerifiedProductModelEvidence",
                         "buildProductFileAsrRequest", "buildProductDiarizationRequest",
                         "buildProductSummaryRequest", "reserveProductCpuTaskFromStorage", "CoreQaProtectedModelUse",
                         "acquireVerifiedProductModelUse", "CoreQaProductStorageLease", "acquireProductModelStorageLease",
                         "CoreQaProductStorageReleaseUnconfirmed"):
                mutated = dict(self.sources)
                mutated[path] = mutated.get(path, "") + f"\nfun bypass() = {name}()"
                with self.assertRaises(AssertionError):
                    boundary.validate(mutated)
        for name in ("beginLocalProductInstall", "advanceLocalProductInstall",
                     "advanceLocalProductConfirmationJournal", "writeLocalConfirmationMarker", "writeLocalActivationPointer"):
            mutated = dict(self.sources)
            mutated[boundary.PRODUCT_EVIDENCE_FILE] += f"\nfun bypass() = {name}()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_policy_relaxation_rejected(self):
        mutated = dict(self.sources)
        path = boundary.MAIN + "CoreQaPolicy.kt"
        mutated[path] = mutated[path].replace(
            "fun allowsLocalLlmExecution(applicationId: String): Boolean = !isCoreQa(applicationId)",
            "fun allowsLocalLlmExecution(applicationId: String): Boolean = true")
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)

    def test_export_or_model_manager_guard_removal_rejected(self):
        for name, token in (
            ("LocalAudioExportCoordinator.kt", "!CoreQaPolicy.allowsCustomExport(appContext.packageName)"),
            ("AppModelManager.kt", "check(CoreQaPolicy.allowsFullModelManager(application.packageName))"),
        ):
            mutated = dict(self.sources)
            path = boundary.MAIN + name
            mutated[path] = mutated[path].replace(token, "true")
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_missing_host_source_rejected(self):
        mutated = dict(self.sources)
        del mutated[next(iter(boundary.HOST_FILES))]
        with self.assertRaises(AssertionError):
            boundary.validate(mutated)

    def test_product_text_export_cannot_redirect_or_share(self):
        mutated = dict(self.sources)
        path = boundary.MAIN + "ContentTextExportCoordinator.kt"
        mutated[path] = mutated[path].replace("if (CoreQaPolicy.allowsCustomExport(appContext.packageName))", "if (true)")
        with self.assertRaises((AssertionError, ValueError)):
            boundary.validate(mutated)
        for name in ("prepareShare", "copyToClipboard", "exportToTree", "exportToUri"):
            mutated = dict(self.sources)
            mutated["app/src/coreQaProduct/java/Injected.kt"] = f"fun bypass() = {name}()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_product_speaker_runtime_bridge_does_not_open_host_or_unqualified_release(self):
        for name in ("startProtectedProductDiarization", "reservePreparedDiarizationTask",
                     "bindPreparedDiarizationModels", "bindProtectedDiarizationModels", "allowsProductDiarizationInference"):
            mutated = dict(self.sources)
            mutated["app/src/coreQaProduct/java/Injected.kt"] = f"fun bypass() = {name}()"
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

    def test_protected_model_bindings_must_remain_in_task_scope(self):
        boundary.validate(self.sources)  # Warm deterministic per-file cache.
        for symbol in ("bindProtectedFileModels", "bindProtectedSummaryModel", "bindProtectedDiarizationModels"):
            mutated = dict(self.sources)
            path = boundary.PRODUCT_CPU_FILE
            text = mutated[path].replace(f"fun {symbol}(", f"fun misplaced_{symbol}(", 1)
            text = text.replace("internal class CoreQaProductHeavyArbiter {",
                f"internal class CoreQaProductHeavyArbiter {{\n    fun {symbol}() = Unit", 1)
            mutated[path] = text
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)
        path = boundary.PRODUCT_DIARIZATION_COORDINATOR
        for before, after in (
            ("completeProtectedCpuTask(retained, releaseConfirmed = false)", "completeProtectedCpuTask(retained, releaseConfirmed = true)"),
            ('check(product == null) { "CoreQA product native release is unqualified" }', "check(true)"),
            ("check(CoreQaPolicy.allowsProductDiarizationInference(app.packageName))", "check(true)"),
        ):
            mutated = dict(self.sources)
            mutated[path] = mutated[path].replace(before, after, 1)
            with self.assertRaises(AssertionError):
                boundary.validate(mutated)

if __name__ == "__main__":
    unittest.main()
