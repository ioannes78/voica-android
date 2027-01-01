package io.github.ioannes78.voica

import io.github.ioannes78.voica.localllm.*
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelFileDescriptor
import io.github.ioannes78.voica.model.ModelStorage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Exact metadata and distinct synthetic identities/bytes only. No device or native execution. */
class CoreQaCpuRuntimeReviewTest {
    private val root = Files.createTempDirectory("coreqa-r18-host").toFile().canonicalFile
    private val models = File(root, "models")
    private val journalRoot = File(root, "model-install-journal")
    private val recordFile = File(journalRoot, CoreQaScopedInstallJournal.OPERATION_ID + ".properties")
    private val quarantine = File(File(root, "coreqa-model-quarantine"), "candidate.quarantine")

    @After fun cleanup() { root.deleteRecursively() }

    private fun manifest(): File {
        val path = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") assertNotNull(path)
        assumeNotNull(path)
        return File(requireNotNull(path))
    }

    private fun pinned() = CoreQaPinnedModelCatalog.readInstallReviewSnapshot(manifest().inputStream())
    private data class Fixture(val bytes: ByteArray, val expected: ModelDescriptorSnapshot,
        val writer: CoreQaQuarantineWriter, val record: ModelInstallJournalRecord)

    private fun journal(expected: ModelDescriptorSnapshot) =
        CoreQaScopedInstallJournal.forSyntheticRecoveryFixture(root, expected, nowMs = { 100L })

    private fun fixture(bytes: ByteArray = byteArrayOf(51, 52, 53, 54)): Fixture {
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val expected = ModelDescriptorSnapshot(pinned().descriptor.copy(
            modelId = "coreqa-host-r13-recovery-fixture", version = "fixture-v1", revision = 1L,
            displayName = "R18 host CPU review", downloadUrl = "https://example.invalid/fixture.bin",
            mirrors = emptyList(), sourceUrl = "https://example.invalid/source",
            downloadSizeBytes = bytes.size.toLong(), installedSizeBytes = bytes.size.toLong(),
            packageSha256 = sha, files = listOf(ModelFileDescriptor("fixture.bin", bytes.size.toLong(), sha)),
        ), "f".repeat(64))
        val writer = CoreQaQuarantineWriter(root, bytes.size.toLong(), sha) { Long.MAX_VALUE }
        writer.stage({ ByteArrayInputStream(bytes) }, {})
        return Fixture(bytes, expected, writer, journal(expected).beginIntent())
    }

    private fun target(f: Fixture) = File(File(models, ".staging"),
        "${f.expected.descriptor.modelId}-${f.expected.descriptor.revision}-${f.expected.descriptor.version}")
    private fun data(f: Fixture) = File(target(f), "fixture.bin")
    private fun metadata(f: Fixture) = File(target(f), ".voica-model-descriptor.properties")

    private fun copy(f: Fixture, onCopied: (Long) -> Unit = {}): CoreQaStagingCopyReceipt {
        val observed = journal(f.expected).inspect()
        return f.writer.withIntegrityReviewLease({}) { base, presence, integrity ->
            CoreQaStagingTransfer(f.expected) { Long.MAX_VALUE }.copyLocked(base, f.record,
                observed.copy(quarantine = presence), integrity, onCopied = onCopied)
        }
    }

    private fun cancel(f: Fixture): ModelInstallJournalRecord {
        val scoped = journal(f.expected)
        return scoped.cancelInterruptedStaging(scoped.markStagingInterrupted(f.record))
    }

    private fun installed(f: Fixture) = File(File(File(models, "installed"), f.expected.descriptor.modelId),
        "${f.expected.descriptor.revision}-${f.expected.descriptor.version}")

    private val config = LocalLlmRuntimeConfig(backendPolicy = LocalLlmBackendPolicy.CPU)
    private val good = CoreQaCpuEnvironment("arm64-v8a", "arm64-v8a", "0.18.0",
        LocalLlmRuntimeState.IDLE, CoreQaOwnerObservation.IDLE, CoreQaOwnerObservation.IDLE,
        LocalLlmResourceSnapshot(6L * 1024 * 1024 * 1024, 8L * 1024 * 1024 * 1024,
            false, 256L * 1024 * 1024, LocalLlmThermalLevel.NONE))

    private fun promoted(): Fixture = fixture().also { f ->
        copy(f)
        val scoped = journal(f.expected)
        scoped.promoteSyntheticStaging(f.record, scoped.inspectPromotion(f.record), true)
    }

    @Test fun exactCpuReviewUsesPinnedBudgetAndNeverEnablesExecution() {
        val review = CoreQaCpuRuntimeReview.evaluate(config, good)
        assertTrue(review.requiredAvailableBytes > CoreQaPolicy.GEMMA_BYTES)
        assertFalse(review.executionAllowed)
        val atFloor = good.copy(resources = good.resources.copy(availableMemoryBytes = review.requiredAvailableBytes))
        assertEquals(review, CoreQaCpuRuntimeReview.evaluate(config, atFloor))
        assertThrows(IllegalStateException::class.java) {
            CoreQaCpuRuntimeReview.evaluate(config, atFloor.copy(resources = atFloor.resources.copy(
                availableMemoryBytes = review.requiredAvailableBytes - 1)))
        }
    }

    @Test fun autoGpuAndUnsupportedConfigAreDenied() {
        listOf(config.copy(backendPolicy = LocalLlmBackendPolicy.AUTO),
            config.copy(backendPolicy = LocalLlmBackendPolicy.GPU), config.copy(speculativeDecoding = true),
            config.copy(maxNumTokens = 4001), config.copy(maxOutputTokens = null),
            config.copy(maxOutputTokens = 1025), config.copy(responseJsonSchema = "{}")).forEach {
            assertThrows(IllegalStateException::class.java) { CoreQaCpuRuntimeReview.evaluate(it, good) }
        }
    }

    @Test fun unknownAbiVersionOwnersAndPoisonAreDenied() {
        listOf(good.copy(processAbi = "x86_64"), good.copy(packagedAbi = ""),
            good.copy(runtimeVersion = "0.18.1"), good.copy(runtimeState = LocalLlmRuntimeState.POISONED),
            good.copy(runtimeState = LocalLlmRuntimeState.GENERATING),
            good.copy(audioOwner = CoreQaOwnerObservation.UNKNOWN), good.copy(asrOwner = CoreQaOwnerObservation.BUSY))
            .forEach { assertThrows(IllegalStateException::class.java) { CoreQaCpuRuntimeReview.evaluate(config, it) } }
    }

    @Test fun inconsistentLowMemoryAndThermalObservationsDeny() {
        val s = good.resources
        listOf(s.copy(lowMemory = true), s.copy(availableMemoryBytes = s.totalMemoryBytes + 1),
            s.copy(lowMemoryThresholdBytes = 0), s.copy(thermalLevel = LocalLlmThermalLevel.UNKNOWN),
            s.copy(thermalLevel = LocalLlmThermalLevel.SEVERE), s.copy(thermalLevel = LocalLlmThermalLevel.CRITICAL))
            .forEach { assertThrows(IllegalStateException::class.java) {
                CoreQaCpuRuntimeReview.evaluate(config, good.copy(resources = it))
            } }
    }

    @Test fun fakeLifecycleHoldsStorageLeaseThroughCloseAndRetainsData() {
        val f = promoted()
        val scoped = journal(f.expected)
        val raw = recordFile.readBytes()
        val events = mutableListOf<String>()
        val result = scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, {
            events.add("open")
            object : CoreQaSyntheticCpuSession {
                override fun review() {
                    events.add("review")
                    assertThrows(IllegalStateException::class.java) { f.writer.discard() }
                }
                override fun close() {
                    events.add("close")
                    assertThrows(IllegalStateException::class.java) { f.writer.discard() }
                }
            }
        })
        assertEquals(listOf("open", "review", "close"), events)
        assertFalse(result.executionAllowed)
        assertArrayEquals(raw, recordFile.readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(f.bytes, File(installed(f), "fixture.bin").readBytes())
        assertFalse(scoped.inspectPromotionPreflight(f.record).activationAllowed)
        println("COREQA_CPU_RUNTIME_REVIEW_HOST syntheticOnly=true explicitCpu=true sharedLease=true closeBeforeRelease=true activation=false nativeExecution=false asrExecution=false")
    }

    @Test fun staleOrUnpromotedOrUnconfirmedConsentNeverOpensFake() {
        val f = fixture()
        val scoped = journal(f.expected)
        val forbidden: () -> CoreQaSyntheticCpuSession = { throw AssertionError("fake must not be opened") }
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, forbidden)
        }
        copy(f)
        scoped.promoteSyntheticStaging(f.record, scoped.inspectPromotion(f.record), true)
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, false, { good }, forbidden)
        }
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record.copy(updatedAtMs = f.record.updatedAtMs + 1), config, true, { good }, forbidden)
        }
    }

    @Test fun resourceRecheckAndCancellationCloseFakeBeforeReleasingLease() {
        val f = promoted()
        val scoped = journal(f.expected)
        var count = 0
        var closed = 0
        var reviewed = 0
        val open: () -> CoreQaSyntheticCpuSession = {
            object : CoreQaSyntheticCpuSession {
                override fun review() { reviewed++ }
                override fun close() { closed++ }
            }
        }
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, {
                if (++count == 1) good else good.copy(asrOwner = CoreQaOwnerObservation.BUSY)
            }, open)
        }
        assertEquals(1, closed)
        assertEquals(0, reviewed)
        var opened = false
        assertThrows(CancellationException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, {
                opened = true
                open()
            }) { if (opened) throw CancellationException("stop") }
        }
        assertEquals(2, closed)
        assertEquals(0, reviewed)
        assertFalse(scoped.inspectPromotionPreflight(f.record).activationAllowed)
    }

    @Test fun reviewAndCloseFailuresPropagateWithoutSuccessOrRetry() {
        val f = promoted()
        val scoped = journal(f.expected)
        var openCount = 0
        val failure = assertThrows(IllegalArgumentException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, {
                openCount++
                object : CoreQaSyntheticCpuSession {
                    override fun review() { throw IllegalArgumentException("fake work") }
                    override fun close() { throw IllegalStateException("fake close") }
                }
            })
        }
        assertEquals(1, openCount)
        assertEquals("fake close", failure.suppressed.single().message)
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, {
                object : CoreQaSyntheticCpuSession {
                    override fun review() = Unit
                    override fun close() { throw IllegalStateException("close only") }
                }
            })
        }
        assertFalse(scoped.inspectPromotionPreflight(f.record).activationAllowed)
    }

    @Test fun exactPinAndExistingProductExecutionPoliciesStayClosed() {
        assertTrue(quarantine.parentFile!!.mkdir())
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        val scoped = CoreQaScopedInstallJournal.fromPinnedManifest(CoreQaPolicy.PACKAGE, root, manifest().inputStream())
        val prior = scoped.beginIntent()
        var evaluated = false
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(prior, config, true, { evaluated = true; good }, { throw AssertionError("not allowed") })
        }
        assertFalse(evaluated)
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsOfflineQa(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsFullModelManager(CoreQaPolicy.PACKAGE))
        assertFalse(models.exists())
    }
}
