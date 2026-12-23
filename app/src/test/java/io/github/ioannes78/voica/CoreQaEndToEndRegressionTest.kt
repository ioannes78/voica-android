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
class CoreQaEndToEndRegressionTest {
    private val root = Files.createTempDirectory("coreqa-r19-host").toFile().canonicalFile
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
            displayName = "R19 host regression", downloadUrl = "https://example.invalid/fixture.bin",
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

    @Test fun partialCancelReleaseRetryPromotionAndCpuReviewPreserveBothCopiesAndHistory() {
        val f = fixture(ByteArray(1024 * 1024 + 5) { (it % 251).toByte() })
        assertThrows(CancellationException::class.java) {
            copy(f) { throw CancellationException("interrupt partial copy") }
        }
        val terminal = cancel(f)
        val original = recordFile.readBytes()
        val first = journal(f.expected)
        val rollback = first.inspectStagingRollback(terminal)
        assertEquals(CoreQaStagingDetail.PARTIAL_DATA, rollback.detail)
        assertTrue(rollback.payloadBytes in 1L until f.bytes.size.toLong())
        first.releaseSyntheticStaging(terminal, rollback, true)
        assertFalse(target(f).exists())

        // Reconstruct the scoped adapter between every transaction.
        val retry = journal(f.expected).beginSyntheticRetry(terminal, true)
        assertEquals(1, retry.attempt)
        assertEquals(2L, retry.executorGeneration)
        journal(f.expected).copySyntheticRetry(retry)
        val plan = journal(f.expected).inspectPromotion(retry)
        journal(f.expected).promoteSyntheticStaging(retry, plan, true)
        val retryFile = File(journalRoot, CoreQaScopedInstallJournal.RETRY_OPERATION_ID + ".properties")
        val retryBytes = retryFile.readBytes()
        val events = mutableListOf<String>()
        val result = journal(f.expected).exerciseSyntheticCpuLifecycle(retry, config, true, { good }, {
            events.add("open")
            object : CoreQaSyntheticCpuSession {
                override fun review() {
                    events.add("review")
                    assertThrows(IllegalStateException::class.java) { f.writer.discard() }
                }
                override fun close() { events.add("close") }
            }
        })
        assertEquals(listOf("open", "review", "close"), events)
        assertFalse(result.executionAllowed)
        assertFalse(journal(f.expected).inspectPromotionPreflight(retry).activationAllowed)
        assertArrayEquals(original, recordFile.readBytes())
        assertArrayEquals(retryBytes, retryFile.readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(f.bytes, File(installed(f), "fixture.bin").readBytes())
        assertFalse(File(installed(f), ".confirmed-good").exists())
        assertTrue(File(models, "state").list()!!.isEmpty())
        assertThrows(IllegalStateException::class.java) { journal(f.expected).beginSyntheticRetry(terminal, true) }
        println("COREQA_CHAIN_REGRESSION_HOST syntheticOnly=true partialRollback=true retryLineage=true promotionUnconfirmed=true cpuReviewOnly=true bothCopiesRetained=true activation=false")
    }

    @Test fun promotedStateTamperAndJournalConflictNeverReachFakeOwner() {
        val f = promoted()
        val scoped = journal(f.expected)
        val forbidden: () -> CoreQaSyntheticCpuSession = { throw AssertionError("unexpected fake owner") }
        val payload = File(installed(f), "fixture.bin")
        payload.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, forbidden)
        }
        payload.writeBytes(f.bytes)
        val raw = recordFile.readBytes()
        val foreign = File(journalRoot, "foreign.properties").apply { writeText("conflict") }
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, forbidden)
        }
        assertArrayEquals(raw, recordFile.readBytes())
        assertEquals("conflict", foreign.readText())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(f.bytes, payload.readBytes())
    }

    @Test fun missingQuarantineAndPinnedPolicyCannotBecomeRuntimeAdmission() {
        val f = promoted()
        val scoped = journal(f.expected)
        assertTrue(quarantine.delete()) // fixture-only external damage
        assertThrows(IllegalStateException::class.java) {
            scoped.exerciseSyntheticCpuLifecycle(f.record, config, true, { good }, {
                throw AssertionError("unexpected fake owner")
            })
        }
        assertArrayEquals(f.bytes, File(installed(f), "fixture.bin").readBytes())
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsOfflineQa(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsFullModelManager(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsAutomaticModelUpdates(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsCustomExport(CoreQaPolicy.PACKAGE))
        assertEquals("WENZHI-CoreQA", CoreQaPolicy.exportDirectory(CoreQaPolicy.PACKAGE))
    }
}
