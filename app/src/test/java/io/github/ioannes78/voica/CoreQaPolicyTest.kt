package io.github.ioannes78.voica

import java.io.File
import java.io.ByteArrayInputStream
import io.github.ioannes78.voica.model.CpuCandidateValidationObservation
import io.github.ioannes78.voica.model.CpuCandidateValidationCoverage
import io.github.ioannes78.voica.model.CpuCandidateBackendSelection
import io.github.ioannes78.voica.model.CpuCandidateCloseObservation
import io.github.ioannes78.voica.sherpa.SherpaModelCandidateValidator
import io.github.ioannes78.voica.sherpa.SherpaRuntime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.nio.file.Files
import io.github.ioannes78.voica.model.ActiveModel
import io.github.ioannes78.voica.model.ModelCatalogCodec
import io.github.ioannes78.voica.model.ModelEnvironment
import io.github.ioannes78.voica.audio.PcmSourceResolver
import io.github.ioannes78.voica.audio.PcmSource
import io.github.ioannes78.voica.audio.PcmReadResult
import io.github.ioannes78.voica.database.CanonicalTranscriptionLineage
import io.github.ioannes78.voica.database.EffectiveAiSummaryRef
import io.github.ioannes78.voica.database.EffectiveTranscriptionRef
import io.github.ioannes78.voica.database.EffectiveTranscriptParagraph
import io.github.ioannes78.voica.database.RecordingCurrentContentSnapshot
import io.github.ioannes78.voica.database.RecordingContentVersionKind
import io.github.ioannes78.voica.transcript.TranscriptionMode
import io.github.ioannes78.voica.localllm.LiteRtLmRuntimeContract
import io.github.ioannes78.voica.localllm.LocalLlmBackendPolicy
import io.github.ioannes78.voica.localllm.LocalLlmResourceSnapshot
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeState
import io.github.ioannes78.voica.localllm.LocalLlmThermalLevel
import org.junit.Assert.*
import org.junit.Test

class CoreQaPolicyTest {
    @Test(timeout = 20_000L)
    fun validatorControlLaneTimeoutAbandonsLateCallAndDeniesReuse() = runBlocking {
        val lane = CoreQaValidatorCallLane()
        val began = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val attempts = AtomicInteger(0)
        try {
            val pending = async(Dispatchers.Default) {
                runCatching {
                    lane.call(1_000L) {
                        began.countDown()
                        try {
                            check(release.await(10, TimeUnit.SECONDS))
                            42
                        } finally {
                            ended.countDown()
                        }
                    }
                }
            }
            assertTrue(began.await(5, TimeUnit.SECONDS))
            assertTrue(withTimeout(5_000L) { pending.await() }.isFailure)
            assertEquals(1L, ended.count)
            assertTrue(runCatching { lane.call(100L) { attempts.incrementAndGet() } }.isFailure)
            assertEquals(0, attempts.get())
            release.countDown()
            assertTrue(ended.await(5, TimeUnit.SECONDS))
            assertTrue(runCatching { lane.call(100L) { attempts.incrementAndGet() } }.isFailure)
            assertEquals(0, attempts.get())
        } finally {
            release.countDown()
            lane.close()
        }
    }

    @Test fun currentTextExportUsesExactVisibleContentAndNeverFallsBackFromBrokenRevision() {
        val snapshot = RecordingCurrentContentSnapshot(
            recordingId = "recording", transcription = EffectiveTranscriptionRef("transcript", "revision"),
            transcriptionMode = null, canonicalProfileId = null,
            paragraphs = listOf(EffectiveTranscriptParagraph("p", "当前人工修订", "[]", null, null, null,
                "INHERIT", "APPROXIMATE", true)),
            summary = EffectiveAiSummaryRef("summary", "broken-revision"), summaryModel = null,
            summaryDisplayText = "不得导出原始总结", summaryRevisionPayload = "{}",
            summarySourceTranscriptionId = "previous", summaryEvidence = emptyList(),
        )
        val text = checkNotNull(currentCoreQaTextDocument(snapshot, RecordingContentVersionKind.TRANSCRIPTION, "录音"))
        assertEquals("当前人工修订", text.plainText)
        assertNull(currentCoreQaTextDocument(snapshot, RecordingContentVersionKind.SUMMARY, "录音"))
        val legacy = snapshot.copy(summary = EffectiveAiSummaryRef("summary", null),
            summaryRevisionPayload = null, summaryDisplayText = "原始总结")
        val document = checkNotNull(currentCoreQaTextDocument(legacy, RecordingContentVersionKind.SUMMARY, "录音"))
        assertTrue(document.plainText.contains("本总结来自其他转写版本"))
        assertTrue(document.plainText.endsWith("原始总结"))
    }

    @Test fun realProductGemmaQuarantineReadAndDiscardStayDenied() {
        for (id in listOf(CoreQaPolicy.PACKAGE, "io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab")) {
            assertFalse(CoreQaPolicy.allowsProductGemmaImport(id))
            assertFalse(CoreQaPolicy.allowsProductGemmaDiscard(id))
            assertFalse(CoreQaPolicy.allowsProductCpuValidation(id))
            assertFalse(CoreQaPolicy.allowsProductFileInference(id))
            assertFalse(CoreQaPolicy.allowsProductDiarizationInference(id))
            assertFalse(CoreQaPolicy.allowsProductSummaryInference(id))
            assertFalse(CoreQaPolicy.allowsProductModelInstallation(id))
        }
    }

    @Test fun exactIdentityAndDefaultExportIsolation() {
        val id = CoreQaPolicy.PACKAGE
        assertTrue(CoreQaPolicy.isCoreQa(id))
        assertEquals("WENZHI-CoreQA", CoreQaPolicy.exportDirectory(id))
        for (other in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "$id.qa", "example.coreqa")) {
            assertFalse(CoreQaPolicy.isCoreQa(other))
            assertEquals("WENZHI", CoreQaPolicy.exportDirectory(other))
        }
    }

    @Test fun coreQaNeverEntersLegacyExperimentGates() {
        val id = CoreQaPolicy.PACKAGE
        assertFalse(stage17P0LocalLlmEntryVisible(id))
        assertFalse(stage17P1LocalLlmEntryVisible(id))
        assertFalse(Stage17P2LMockContract.allowPackage(id))
        assertFalse(Stage17P2M4BContract.allowPackage(id))
        assertFalse(Stage17P2M4BContract.isLabPackage(id))
        assertFalse(Stage17P2M4BContract.IPC_ADMISSION_ENABLED)
        assertFalse(Stage17P2M4BContract.FAULT_INJECTION_ENABLED)
        assertFalse(Stage17P2LMockContract.NATIVE_EXECUTION_ENABLED)
    }

    @Test fun coreQaDeniesAutomaticUpdatesAndArbitraryExportOnlyForExactPackage() {
        assertFalse(CoreQaPolicy.allowsAutomaticModelUpdates(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsCustomExport(CoreQaPolicy.PACKAGE))
        for (id in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "example.coreqa", "${CoreQaPolicy.PACKAGE}.other")) {
            assertTrue(CoreQaPolicy.allowsAutomaticModelUpdates(id))
            assertTrue(CoreQaPolicy.allowsCustomExport(id))
        }
    }

    @Test fun prerequisiteBuildDeniesAllCoreQaNativeAndQaEntryPolicies() {
        val id = CoreQaPolicy.PACKAGE
        assertFalse(CoreQaPolicy.allowsFullModelManager(id))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(id))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(id))
        assertFalse(CoreQaPolicy.allowsOfflineQa(id))
        for (other in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "example.coreqa", "$id.other")) {
            assertTrue(CoreQaPolicy.allowsFullModelManager(other))
            assertTrue(CoreQaPolicy.allowsNativeModelValidation(other))
            assertTrue(CoreQaPolicy.allowsLocalLlmExecution(other))
            assertTrue(CoreQaPolicy.allowsOfflineQa(other))
        }
    }

    @Test fun localLibraryCandidateRejectsNonlocalAndNonWavAndOversizeBeforeNativePaths() {
        val id = CoreQaPolicy.PACKAGE
        assertTrue(CoreQaPolicy.allowsImportProvider(id, "content", "com.android.externalstorage.documents"))
        assertTrue(CoreQaPolicy.allowsImportProvider(id, "content", "com.android.providers.downloads.documents"))
        assertFalse(CoreQaPolicy.allowsImportProvider(id, "content", "com.google.android.apps.docs.storage"))
        assertFalse(CoreQaPolicy.allowsImportProvider(id, "file", null))
        assertFalse(CoreQaPolicy.allowsImportProvider(id, "content", "io.github.ioannes78.voica.qa.fileprovider"))
        assertTrue(CoreQaPolicy.allowsImportContainer(id, true))
        assertFalse(CoreQaPolicy.allowsImportContainer(id, false))
        assertTrue(CoreQaPolicy.allowsImportSize(id, CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES))
        assertFalse(CoreQaPolicy.allowsImportSize(id, CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES + 1))
        assertTrue(CoreQaPolicy.allowsImportProvider("io.github.ioannes78.voica.qa", "content", "other"))
        assertTrue(CoreQaPolicy.allowsImportContainer("io.github.ioannes78.voica", false))
        assertTrue(CoreQaPolicy.allowsImportSize("io.github.ioannes78.voica", Long.MAX_VALUE))
    }

    @Test fun coreQaCanonicalAdmissionNeverAllowsDeviceOrCompressedSource() {
        val imported = io.github.ioannes78.voica.database.AudioAssetRole.IMPORTED_ORIGINAL
        val device = io.github.ioannes78.voica.database.AudioAssetRole.DEVICE_OPUS
        assertTrue(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "RAW_OPUS", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "MP3", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(device, "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(io.github.ioannes78.voica.database.AudioAssetRole.DEVICE_WAV, "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource("UNKNOWN", "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, null, 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "wav", 44L))
        assertTrue(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", 0L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES + 1L))
    }

    @Test fun exactPublishedManifestPositivePath() {
        val file = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI must supply the exact published manifest", file)
        }
        if (file == null) return
        val source = File(file).readText(Charsets.UTF_8)
        val catalog = ModelCatalogCodec.decode(CoreQaPolicy.requirePinnedManifestText(source))
        assertSame(catalog, CoreQaPolicy.requirePinnedGemma(catalog))
        val gemma = requireNotNull(catalog.model(STAGE17_GEMMA_4_E2B_CANDIDATE_ID))
        val projected = CoreQaPinnedModelCatalog.read(File(file).inputStream())
        assertEquals(gemma.modelId, projected.modelId)
        assertEquals(CoreQaPolicy.GEMMA_REVISION, projected.revision)
        assertEquals("0.18.0", projected.runtimeVersion)
        assertEquals("gemma-4-E2B-it.litertlm", projected.fileName)
        assertEquals(CoreQaPolicy.GEMMA_BYTES, projected.bytes)
        assertEquals(CoreQaPolicy.GEMMA_SHA256, projected.sha256)
        // A one-byte same-size mutation is rejected by the runtime asset reader.
        val corrupted = File(file).readBytes()
        corrupted[0] = (corrupted[0].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaPinnedModelCatalog.read(ByteArrayInputStream(corrupted))
        }
        println("COREQA_OFFLINE_CATALOG_READER realPinnedAsset=true displayOnly=true sameSizeTamperRejected=true")
        for (mutation in listOf(
            gemma.copy(revision = 2),
            gemma.copy(runtimeVersionMax = "0.19.0"),
            gemma.copy(autoUpdateEligible = true),
            gemma.copy(packageSha256 = "a".repeat(64)),
            gemma.copy(files = gemma.files.map { it.copy(sha256 = "b".repeat(64)) }),
        )) {
            try {
                CoreQaPolicy.requirePinnedGemma(catalog.copy(models = catalog.models.map {
                    if (it.modelId == gemma.modelId) mutation else it
                }))
                fail("Mutated Gemma descriptor accepted")
            } catch (_: IllegalArgumentException) {
                // identity must be exact
            }
        }
        println("COREQA_PINNED_MANIFEST actualPublishedAsset=true identityValidated=true mutationsRejected=5")
    }

    @Test fun productInventoryUsesPinnedProductionSpeechMatrixWithoutExecution() {
        val file = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI must supply the exact published manifest", file)
        }
        if (file == null) return
        val asset = File(file)
        val inventory = CoreQaPinnedModelCatalog.readProductInventory(asset.inputStream())
        val expected = setOf(
            "silero-vad-int8", "fsmn-vad-int8", "ct-transformer-zh-en-int8",
            "sensevoice-2024-int8", "funasr-nano-int8", "zipformer-small-bilingual",
            "zipformer-large-zh-ctc-int8", "pyannote-segmentation-3-int8",
            "3dspeaker-campplus-zh-cn-16k",
        )
        assertEquals(expected, inventory.speechModels.map { it.modelId }.toSet())
        assertEquals(expected.size, inventory.speechModels.size)
        assertEquals(CoreQaPolicy.GEMMA_SHA256, inventory.gemma.sha256)
        assertEquals(CoreQaPinnedModelCatalog.read(asset.inputStream()), inventory.gemma)
        assertTrue(inventory.speechModels.all { it.fileCount > 0 && it.installedSizeBytes > 0 })
        val funasr = inventory.speechModels.single { it.modelId == "funasr-nano-int8" }
        assertEquals(2L, funasr.revision)
        assertEquals(9, funasr.fileCount)
        assertEquals(1_065_214_619L, funasr.installedSizeBytes)
        val review = CoreQaPinnedModelCatalog.readSpeechInstallReviewSnapshot(asset.inputStream(), funasr.modelId)
        assertEquals(funasr.revision, review.descriptor.revision)
        assertEquals("de14e7c05aa62f29ca27e56467adb48d3351938eab35b9d76eec87eaee568e7b",
            review.descriptor.packageSha256)
        assertEquals(CoreQaPinnedModelCatalog.readInstallReviewSnapshot(asset.inputStream()).manifestDigest,
            review.manifestDigest)
        for (excluded in listOf("3dspeaker-eres2net-base-zh-cn-16k", "ten-vad-fp32",
            STAGE17_GEMMA_4_E2B_CANDIDATE_ID, "unknown")) {
            assertThrows(IllegalArgumentException::class.java) {
                CoreQaPinnedModelCatalog.readSpeechInstallReviewSnapshot(asset.inputStream(), excluded)
            }
        }
        val tampered = asset.readBytes().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaPinnedModelCatalog.readProductInventory(ByteArrayInputStream(tampered))
        }
        println("COREQA_PRODUCT_MODEL_INVENTORY pinned=true speechCount=9 funasrR2=true metadataOnly=true execution=false")
    }

    @Test fun productCpuBudgetUsesPinnedMatrixAndPreservesStructuredCpuContract() {
        val asset = cpuAdmissionAsset() ?: return
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        val summary = summaryCpuRequest()
        val observation = cpuObservation(summary.modelIds)
        val budget = gate.reviewProductCpuBudget(summary, observation)
        assertTrue(budget.minimumAvailableMemoryBytes > CoreQaPolicy.GEMMA_BYTES)
        assertFalse(budget.executionAllowed)
        for (bad in listOf(
            observation.copy(resources = observation.resources.copy(thermalLevel = LocalLlmThermalLevel.SEVERE)),
            observation.copy(resources = observation.resources.copy(availableMemoryBytes = 100L)),
            observation.copy(usablePrivateBytes = 0L),
            observation.copy(packagedAbi = "x86_64"),
            observation.copy(historicalSafety = CoreQaPriorSafetyState.UNKNOWN),
            observation.copy(llm = LocalLlmRuntimeState.POISONED),
            observation.copy(modelEvidence = emptyMap()),
        )) {
            assertThrows(IllegalStateException::class.java) { gate.reviewProductCpuBudget(summary, bad) }
        }
        for (bad in listOf(summary.effectiveSummaryConfig!!.copy(backendPolicy = LocalLlmBackendPolicy.AUTO),
            requireNotNull(summary.effectiveSummaryConfig).copy(responseJsonSchema = null))) {
            assertThrows(IllegalStateException::class.java) {
                gate.reviewProductCpuBudget(summary.copy(effectiveSummaryConfig = bad), observation)
            }
        }
        val asr = CoreQaProductCpuRequest(CoreQaCpuTask.FILE_ASR, "asr", listOf(
            "sensevoice-2024-int8", "silero-vad-int8", "ct-transformer-zh-en-int8"))
        val diarization = CoreQaProductCpuRequest(CoreQaCpuTask.DIARIZATION, "speaker", listOf(
            "silero-vad-int8", "pyannote-segmentation-3-int8", "3dspeaker-campplus-zh-cn-16k"))
        for (request in listOf(asr, diarization)) {
            assertFalse(gate.reviewProductCpuBudget(request, cpuObservation(request.modelIds)).executionAllowed)
        }
        assertThrows(IllegalStateException::class.java) {
            gate.reviewProductCpuBudget(diarization.copy(modelIds = diarization.modelIds.dropLast(1)),
                cpuObservation(diarization.modelIds))
        }
        val validate = CoreQaProductCpuRequest(CoreQaCpuTask.MODEL_VALIDATION, "validate", summary.modelIds)
        assertThrows(IllegalStateException::class.java) { gate.reviewProductCpuBudget(validate, observation) }
        assertFalse(gate.reviewProductCpuBudget(validate, observation.copy(modelEvidence =
            validate.modelIds.associateWith { CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED })).executionAllowed)
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
    }

    @Test fun productFilePreparationUsesExistingLineageAndVersionContract() = runBlocking {
        val asset = cpuAdmissionAsset() ?: return@runBlocking
        var canonicalSha = "a".repeat(64)
        var closed = 0
        val resolver = object : PcmSourceResolver {
            override suspend fun resolvePcmSource(recordingId: String): PcmSource =
                object : PcmSource {
                    override val sampleRateHz = 16_000
                    override val channelCount = 1
                    override val totalSampleCount = 32_000L
                    override suspend fun read(target: ShortArray, targetOffset: Int, maxSamples: Int): PcmReadResult? =
                        error("preparation must not consume PCM")
                    override fun close() { closed++ }
                }
        }
        val preparation = CoreQaProductFileTranscriptionPreparation.forPinnedProductFilePreparationTest(
            asset.inputStream(), resolver,
            { id, profile -> CanonicalTranscriptionLineage(id, "fixture-canonical", canonicalSha, profile, 1) },
            { true },
        )
        val settings = LocalSpeechSettings(offlineAsrQuality = OfflineAsrQualityChoice.HIGH_QUALITY)
        val prepared = preparation.prepareProductFileTranscription("fixture", "task", TranscriptionMode.HIGH_QUALITY, settings)
        assertEquals(1, closed)
        assertFalse(prepared.executionAllowed)
        assertEquals("fixture-canonical", prepared.request.sourceCanonicalAssetId)
        assertEquals(canonicalSha, prepared.request.sourceCanonicalSha256)
        assertEquals(32_000L, prepared.request.totalSampleCount)
        assertEquals("funasr-nano-int8", prepared.request.secondPassAsrModelId)
        assertEquals(2L, requireNotNull(prepared.request.secondPassAsrModelRevision))
        assertNull(prepared.request.punctuationModelId)
        assertEquals(2, prepared.request.configSnapshotSchemaVersion)
        assertTrue(prepared.request.effectiveConfigSnapshot.contains("funasr-nano-int8"))
        assertTrue(prepared.cpuRequest.modelIds.contains("funasr-nano-int8"))
        assertEquals(prepared.cpuRequest.modelIds.toSet(), prepared.modelMetadata.all.map { it.descriptor.modelId }.toSet())
        assertEquals(prepared.request, FileTranscriptionRequestFactory.build(
            prepared.input.lineage.recordingId, TranscriptionMode.HIGH_QUALITY, prepared.input.lineage,
            prepared.input.totalSampleCount, prepared.modelMetadata,
        ))
        assertNotNull(prepared.autoDiarizationRequest)
        // Same engine metadata, exact protected snapshots only. No real model
        // files are opened and this projection is not execution authorization.
        val bound = prepared.modelMetadata.all.map { snapshot ->
            ActiveModel(descriptor = snapshot.descriptor, manifestDigest = snapshot.manifestDigest, installedDirectory = null)
        }
        assertEquals(prepared.modelMetadata, bindExistingFilePipelineModels(prepared.modelMetadata, bound).metadata())
        assertTrue(runCatching { bindExistingFilePipelineModels(prepared.modelMetadata, bound.dropLast(1)) }.isFailure)
        assertTrue(runCatching { bindExistingFilePipelineModels(prepared.modelMetadata, bound + bound.first()) }.isFailure)
        val stale = bound.toMutableList().apply { this[0] = this[0].copy(manifestDigest = "c".repeat(64)) }
        assertTrue(runCatching { bindExistingFilePipelineModels(prepared.modelMetadata, stale) }.isFailure)
        // The exact pinned plan is reconstructed before acquiring storage.
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        val privateRoot = java.nio.file.Files.createTempDirectory("prepared-file-asr").toFile()
        var storageOpens = 0
        try {
            val tampered = prepared.copy(request = prepared.request.copy(totalSampleCount = 1L))
            assertTrue(runCatching {
                gate.reservePreparedFileAsrTask(tampered, privateRoot,
                    { storageOpens++; error("no storage access for tampered plan") }, {}) {
                    cpuObservation(prepared.cpuRequest.modelIds)
                }
            }.isFailure)
            assertEquals(0, storageOpens)
            assertFalse(privateRoot.resolve("models").exists())
            // Caller-supplied VERIFIED_READY cannot override missing bytes.
            assertTrue(runCatching {
                gate.reservePreparedFileAsrTask(prepared, privateRoot,
                    { storageOpens++; error("no actual model asset in fixture") }, {}) {
                    cpuObservation(prepared.cpuRequest.modelIds)
                }
            }.isFailure)
            assertFalse(privateRoot.resolve("models").exists())
            val next = checkNotNull(gate.reserveProductCpuTask(prepared.cpuRequest) {
                cpuObservation(prepared.cpuRequest.modelIds)
            })
            assertTrue(gate.releaseUnusedProductCpuTask(next))
        } finally {
            privateRoot.deleteRecursively()
        }
        prepared.input.resolvePcmSource("fixture")?.close()
        assertEquals(2, closed)
        canonicalSha = "b".repeat(64)
        assertTrue(runCatching { prepared.input.resolvePcmSource("fixture") }.isFailure)
        assertEquals(2, closed)
    }

    @Test fun scopedValidatorEnvelopeBindsOrderedJournalAndCannotAuthorizeRelease() {
        val asset = cpuAdmissionAsset() ?: return
        val inventory = CoreQaPinnedModelCatalog.readProductInstallSnapshots(asset.inputStream())
        val ids = listOf("pyannote-segmentation-3-int8", "3dspeaker-campplus-zh-cn-16k")
        val records = ids.mapIndexed { index, id ->
            val snapshot = inventory.getValue(id)
            ModelInstallJournalRecord(
                operationId = "cq6-product-local-$id", snapshot = snapshot,
                origin = ModelInstallOrigin.MANUAL,
                phase = if (index == 0) ModelInstallPhase.FILE_VERIFY else ModelInstallPhase.READY,
                downloadedBytes = requireNotNull(snapshot.descriptor.downloadSizeBytes),
                createdAtMs = 10L, updatedAtMs = 20L,
            )
        }
        val attempt = CoreQaProductValidationAttempt("a0554970-ace3-4955-bcc8-94e64bfaad6f", "bundle", records)
        val envelope = attempt.envelope()
        assertEquals(ids, envelope.models.map { it.modelId })
        assertEquals(envelope.transportDigest(), attempt.envelope().transportDigest())
        assertNotEquals(envelope.transportDigest(), envelope.copy(models = envelope.models.reversed()).transportDigest())
        assertNotEquals(envelope.transportDigest(), envelope.copy(taskId = "other").transportDigest())
        assertNotEquals(validationJournalDigest(records[0]), validationJournalDigest(records[0].copy(updatedAtMs = 21L)))
        val report = CoreQaValidationTerminalObservation(attempt, CoreQaProductCpuValidationReview(ids), 123, 30L)
        assertFalse(report.confirmsNativeRelease)
        assertFalse(report.authorizesConfirmation)
        assertFalse(CoreQaPolicy.allowsProductCpuValidation(CoreQaPolicy.PACKAGE))
    }

    @Test fun productCpuValidationBundleAndCoverageNeverAuthorizeRelease() {
        val asset = cpuAdmissionAsset() ?: return
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        val inventory = CoreQaPinnedModelCatalog.readProductInstallSnapshots(asset.inputStream())
        val ids = listOf("pyannote-segmentation-3-int8", "3dspeaker-campplus-zh-cn-16k")
        val descriptors = ids.map { inventory.getValue(it).descriptor }
        val bundle = CoreQaProductCpuRequest(CoreQaCpuTask.MODEL_VALIDATION, "bundle-validation", ids)
        val observed = cpuObservation(ids).copy(modelEvidence = mapOf(ids[0] to CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED,
            ids[1] to CoreQaRuntimeModelEvidence.VERIFIED_READY))
        assertFalse(gate.reviewProductCpuBudget(bundle, observed).executionAllowed)
        assertThrows(IllegalStateException::class.java) {
            gate.reviewProductCpuBudget(bundle.copy(modelIds = listOf(ids[0])), observed)
        }
        assertThrows(IllegalStateException::class.java) {
            gate.reviewProductCpuBudget(bundle.copy(modelIds = ids.reversed()), observed)
        }
        assertThrows(IllegalStateException::class.java) {
            gate.reviewProductCpuBudget(bundle, observed.copy(modelEvidence = ids.associateWith { CoreQaRuntimeModelEvidence.VERIFIED_READY }))
        }
        // Existing real validator's segmentation-only path is static, so tiny
        // bytes may exercise that branch without JNI or real model weights.
        val root = Files.createTempDirectory("coreqa-segmentation-static").toFile()
        try {
            val onnx = descriptors[0].files.single { it.relativePath.endsWith(".onnx", ignoreCase = true) }
            root.resolve(onnx.relativePath).also { it.parentFile?.mkdirs(); it.writeText("fixture") }
            val static = runBlocking { SherpaModelCandidateValidator().observeCpuCandidateValidation(descriptors[0], root) }
            assertEquals(CpuCandidateValidationCoverage.STRUCTURE_ONLY, static.coverage)
            assertEquals(CpuCandidateCloseObservation.NOT_OPENED, static.closeObservation)
            assertFalse(static.confirmsNativeRelease)
            assertThrows(IllegalStateException::class.java) {
                gate.reviewProductCpuValidationObservation(bundle.copy(modelIds = listOf(ids[0])), static)
            }
        } finally {
            root.deleteRecursively()
        }
        // Metadata observation only, not a native result or authenticated receipt.
        val report = CpuCandidateValidationObservation(descriptors, SherpaRuntime.RUNTIME_ID, SherpaRuntime.RUNTIME_VERSION,
            CpuCandidateValidationCoverage.DIARIZATION_BUNDLE_INFERENCE, CpuCandidateBackendSelection.EXPLICIT_CPU,
            CpuCandidateCloseObservation.CLOSE_CALLS_RETURNED)
        val matched = gate.reviewProductCpuValidationObservation(bundle, report)
        assertTrue(matched.requiresIndependentNativeRelease)
        assertFalse(matched.allowsConfirmation)
        assertFalse(report.confirmsNativeRelease)
        assertFalse(report.authorizesConfirmation)
        assertThrows(IllegalStateException::class.java) {
            gate.reviewProductCpuValidationObservation(bundle, report.copy(packagedRuntimeVersion = "unknown"))
        }
        assertThrows(IllegalStateException::class.java) {
            gate.reviewProductCpuValidationObservation(bundle, report.copy(descriptors = listOf(
                descriptors[0].copy(displayName = "changed"), descriptors[1])))
        }
    }

    @Test fun productCpuAdmissionSerializesTasksAndRetainsUncertainRelease() {
        val asset = cpuAdmissionAsset() ?: return
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        val request = summaryCpuRequest()
        val observe = { cpuObservation(request.modelIds) }
        val validation = CoreQaProductCpuRequest(CoreQaCpuTask.MODEL_VALIDATION, "validate", request.modelIds)
        val validationObserve = { cpuObservation(validation.modelIds).copy(modelEvidence =
            validation.modelIds.associateWith { CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED }) }
        val unused = checkNotNull(gate.reserveProductCpuTask(request, observe))
        assertFalse(unused.executionAllowed)
        assertNull(gate.reserveProductCpuTask(validation, validationObserve))
        val asr = CoreQaProductCpuRequest(CoreQaCpuTask.FILE_ASR, "asr", listOf(
            "sensevoice-2024-int8", "silero-vad-int8", "ct-transformer-zh-en-int8"))
        assertNull(gate.reserveProductCpuTask(asr) { cpuObservation(asr.modelIds) })
        assertTrue(gate.releaseUnusedProductCpuTask(unused))
        assertThrows(IllegalStateException::class.java) {
            gate.reserveProductCpuTask(request) { observe().copy(usablePrivateBytes = 0L) }
        }
        val lease = checkNotNull(gate.reserveProductCpuTask(validation, validationObserve))
        assertFalse(gate.releaseUnusedProductCpuTask(unused))
        gate.recordProductCpuOwnershipAttempt(lease, validationObserve)
        assertFalse(gate.releaseUnusedProductCpuTask(lease))
        assertTrue(gate.finishProductCpuTask(lease, releaseConfirmed = true))
        val active = checkNotNull(gate.reserveProductCpuTask(request, observe))
        gate.recordProductCpuOwnershipAttempt(active, observe)
        assertFalse(gate.finishProductCpuTask(active, releaseConfirmed = false))
        assertFalse(gate.finishProductCpuTask(active, releaseConfirmed = true))
        assertNull(gate.reserveProductCpuTask(validation, validationObserve))
        assertNull(gate.reserveProductCpuTask(request, observe))
        assertNull(gate.reserveProductCpuTask(asr) { cpuObservation(asr.modelIds) })
    }

    @Test fun productCpuFactorySharesProcessOwnershipAcrossInstances() {
        val asset = cpuAdmissionAsset() ?: return
        val first = CoreQaProductCpuAdmission.fromPinnedProductCpuManifest(CoreQaPolicy.PACKAGE, asset.inputStream())
        val second = CoreQaProductCpuAdmission.fromPinnedProductCpuManifest(CoreQaPolicy.PACKAGE, asset.inputStream())
        val request = summaryCpuRequest()
        val observe = { cpuObservation(request.modelIds) }
        val lease = checkNotNull(first.reserveProductCpuTask(request, observe))
        try {
            assertNull(second.reserveProductCpuTask(request, observe))
        } finally {
            assertTrue(first.releaseUnusedProductCpuTask(lease))
        }
        val next = checkNotNull(second.reserveProductCpuTask(request, observe))
        assertFalse(first.releaseUnusedProductCpuTask(lease))
        assertTrue(second.releaseUnusedProductCpuTask(next))
    }

    @Test fun productTaskRequestsReuseFileSpeechAndSummaryContracts() {
        val asset = cpuAdmissionAsset() ?: return
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        // The actual speaker-entry path must deny before storage or resource reads.
        val root = File("not-opened-product-speaker-test")
        var calls = 0
        for (id in listOf(CoreQaPolicy.PACKAGE, "io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab")) {
            assertThrows(IllegalStateException::class.java) {
                gate.reservePreparedDiarizationTask(id, "speaker", LocalSpeechSettings(), root,
                    { calls++; error("must not open a model") }, { calls++ }) {
                    calls++; error("must not observe resources")
                }
            }
        }
        assertEquals(0, calls)
        val fast = buildProductFileAsrRequest("fast", TranscriptionMode.FAST, LocalSpeechSettings())
        val balanced = buildProductFileAsrRequest("balanced", TranscriptionMode.HIGH_QUALITY, LocalSpeechSettings())
        val itn = buildProductFileAsrRequest("itn", TranscriptionMode.HIGH_QUALITY,
            LocalSpeechSettings(senseVoice = LocalSenseVoiceSettings(useInverseTextNormalization = true)))
        val quality = buildProductFileAsrRequest("quality", TranscriptionMode.HIGH_QUALITY,
            LocalSpeechSettings(offlineAsrQuality = OfflineAsrQualityChoice.HIGH_QUALITY))
        assertEquals(listOf(Stage8ModelIds.VAD, Stage13ARealtimeModelIds.SMALL_BILINGUAL, Stage8ModelIds.PUNCTUATION), fast.modelIds)
        assertEquals(listOf(Stage8ModelIds.VAD, Stage13AOfflineModelIds.SENSEVOICE, Stage8ModelIds.PUNCTUATION), balanced.modelIds)
        assertEquals(listOf(Stage8ModelIds.VAD, Stage13AOfflineModelIds.SENSEVOICE), itn.modelIds)
        assertEquals(listOf(Stage8ModelIds.VAD, Stage13AOfflineModelIds.FUNASR_NANO), quality.modelIds)
        for (request in listOf(fast, balanced, itn, quality,
            buildProductDiarizationRequest("speaker", LocalSpeechSettings()))) {
            // Resource budget only, no device or model runtime.
            assertFalse(gate.reviewProductCpuBudget(request, cpuObservation(request.modelIds)).executionAllowed)
        }
        val summary = summaryCpuRequest()
        assertEquals(summary, buildProductSummaryRequest(summary.taskId, requireNotNull(summary.effectiveSummaryConfig)))
        assertThrows(IllegalArgumentException::class.java) {
            buildProductDiarizationRequest("historical", LocalSpeechSettings(speakerEmbeddingModel = SpeakerEmbeddingModelChoice.ERES2NET))
        }
    }

    @Test fun productSummaryRuntimeReusesFrozenCpuSchemasAndDeniesMissingModel() {
        val asset = cpuAdmissionAsset() ?: return
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        val direct = gate.prepareProductSummaryRuntime("direct", CoreQaSummaryOutputShape.FINAL, setOf("S00001"))
        val map = gate.prepareProductSummaryRuntime("map", CoreQaSummaryOutputShape.INTERMEDIATE,
            setOf("S00001"), setOf("U00001"))
        assertEquals(Stage172OfflineSummaryModelContract.MODEL_ID, direct.identity.modelId)
        assertEquals(Stage172OfflineSummaryModelContract.ARTIFACT_SHA256, direct.identity.sha256)
        assertEquals("0.18.0", direct.identity.runtimeVersion)
        assertEquals(direct.identity, map.identity)
        assertEquals(effectiveFrozenSummaryCpuConfig(OfflineSummaryLocalLlmPreset.configFor(setOf("S00001"))),
            direct.cpuRequest.effectiveSummaryConfig)
        assertEquals(effectiveFrozenSummaryCpuConfig(OfflineSummaryLocalLlmPreset.configForIntermediate(
            setOf("U00001"), setOf("S00001"))), map.cpuRequest.effectiveSummaryConfig)
        assertFalse(direct.executionAllowed)
        assertFalse(map.executionAllowed)
        val root = java.nio.file.Files.createTempDirectory("summary-preparation").toFile()
        try {
            val tampered = direct.copy(cpuRequest = direct.cpuRequest.copy(effectiveSummaryConfig =
                requireNotNull(direct.cpuRequest.effectiveSummaryConfig).copy(maxNumTokens = 4001)))
            assertThrows(IllegalStateException::class.java) {
                gate.reservePreparedSummaryRuntime(tampered, root, { error("no asset") }, {}) {
                    error("tampered plan must fail before resource observation")
                }
            }
            assertThrows(IllegalStateException::class.java) {
                gate.reservePreparedSummaryRuntime(direct, root, { error("managed Gemma cannot be builtin") }, {}) {
                    cpuObservation(direct.cpuRequest.modelIds)
                }
            }
            assertFalse(root.resolve("models").exists())
            assertFalse(root.resolve("model-install-journal").exists())
            val next = checkNotNull(gate.reserveProductCpuTask(map.cpuRequest) { cpuObservation(map.cpuRequest.modelIds) })
            assertTrue(gate.releaseUnusedProductCpuTask(next))
        } finally { root.deleteRecursively() }
    }

    @Test fun productStorageBackedAdmissionRejectsCallerFabricatedReadiness() {
        val asset = cpuAdmissionAsset() ?: return
        val gate = CoreQaProductCpuAdmission.forPinnedProductCpuTest(asset.inputStream())
        val request = summaryCpuRequest()
        val privateRoot = java.nio.file.Files.createTempDirectory("cpu-storage-evidence").toFile()
        try {
            assertThrows(IllegalStateException::class.java) {
                gate.reserveProductCpuTaskFromStorage(request, privateRoot,
                    { error("managed model must not use builtin") }, {}) { cpuObservation(request.modelIds) }
            }
            assertFalse(privateRoot.resolve("models").exists())
            assertFalse(privateRoot.resolve("model-install-journal").exists())
            // Failure releases only the unused logical reservation.
            val lease = checkNotNull(gate.reserveProductCpuTask(request) { cpuObservation(request.modelIds) })
            assertTrue(gate.releaseUnusedProductCpuTask(lease))
        } finally {
            privateRoot.deleteRecursively() // test fixture only
        }
    }

    private fun cpuAdmissionAsset(): File? {
        val file = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI requires pinned metadata", file)
        }
        return file?.let(::File)
    }

    private fun summaryCpuRequest() = CoreQaProductCpuRequest(CoreQaCpuTask.STRUCTURED_SUMMARY,
        "summary", listOf(STAGE17_GEMMA_4_E2B_CANDIDATE_ID),
        LocalLlmRuntimeConfig(backendPolicy = LocalLlmBackendPolicy.CPU, responseJsonSchema = "{}"))

    private fun cpuObservation(ids: List<String>) = CoreQaProductCpuObservation(
        environment = ModelEnvironment(LiteRtLmRuntimeContract.RUNTIME_ID, "0.18.0", "arm64-v8a", 35, 97,
            additionalRuntimes = mapOf("sherpa-onnx" to "1.13.8")),
        packagedAbi = "arm64-v8a",
        resources = LocalLlmResourceSnapshot(12L * 1024 * 1024 * 1024, 16L * 1024 * 1024 * 1024,
            false, 512L * 1024 * 1024, LocalLlmThermalLevel.NONE),
        usablePrivateBytes = 16L * 1024 * 1024 * 1024,
        audio = CoreQaHeavyOwnerState.IDLE,
        speech = CoreQaHeavyOwnerState.IDLE,
        llm = LocalLlmRuntimeState.IDLE,
        historicalSafety = CoreQaPriorSafetyState.CLEAR,
        modelEvidence = ids.associateWith { CoreQaRuntimeModelEvidence.VERIFIED_READY },
    )

    @Test fun offlineCatalogReaderRejectsTruncatedOversizedAndBadDigestAndClosesStream() {
        for (length in listOf(0, CoreQaPinnedModelCatalog.MANIFEST_BYTES - 1,
            CoreQaPinnedModelCatalog.MANIFEST_BYTES, CoreQaPinnedModelCatalog.MANIFEST_BYTES + 1)) {
            var closed = false
            val stream = object : ByteArrayInputStream(ByteArray(length)) {
                override fun close() { closed = true; super.close() }
            }
            assertThrows(IllegalArgumentException::class.java) {
                CoreQaPinnedModelCatalog.read(stream)
            }
            assertTrue("catalog stream must close", closed)
        }
    }

    @Test fun manifestTamperFailsBeforeDecode() {
        for (text in listOf("", "{}", "not pinned", CoreQaPolicy.MANIFEST_SHA256)) {
            try {
                CoreQaPolicy.requirePinnedManifestText(text)
                fail("Unpinned content accepted")
            } catch (_: IllegalArgumentException) {
                // exact asset digest is mandatory
            }
        }
    }
}
