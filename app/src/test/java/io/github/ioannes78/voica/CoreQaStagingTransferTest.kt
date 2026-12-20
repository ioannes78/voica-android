package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelDescriptorSnapshotCodec
import io.github.ioannes78.voica.model.ModelFileDescriptor
import io.github.ioannes78.voica.model.ModelStorage
import io.github.ioannes78.voica.model.ModelVerificationResult
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Host fixtures only; no real candidate bytes or runtime/model promotion. */
class CoreQaStagingTransferTest {
    private val root = Files.createTempDirectory("coreqa-r13-host").toFile().canonicalFile
    private val models = File(root, "models")
    private val quarantine = File(File(root, "coreqa-model-quarantine"), "candidate.quarantine")
    private val journals = File(root, "model-install-journal")
    private val recordFile = File(journals, CoreQaScopedInstallJournal.OPERATION_ID + ".properties")
    private val emptyActivation = ModelActivationState(null, null, null, null)

    @After fun cleanup() { root.deleteRecursively() }

    private fun manifest(): File {
        val path = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") assertNotNull(path)
        assumeNotNull(path)
        return File(requireNotNull(path))
    }

    private fun pinned() = CoreQaPinnedModelCatalog.readInstallReviewSnapshot(manifest().inputStream())
    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private data class Fixture(val bytes: ByteArray, val expected: ModelDescriptorSnapshot,
        val writer: CoreQaQuarantineWriter, val record: ModelInstallJournalRecord)

    private fun fixture(bytes: ByteArray = byteArrayOf(41, 42, 43, 44)): Fixture {
        val digest = sha(bytes)
        val expected = ModelDescriptorSnapshot(pinned().descriptor.copy(
            modelId = "coreqa-host-r13-fixture", version = "fixture-v1", revision = 1L,
            displayName = "R13 host fixture", downloadUrl = "https://example.invalid/fixture.bin",
            mirrors = emptyList(), sourceUrl = "https://example.invalid/source",
            downloadSizeBytes = bytes.size.toLong(), installedSizeBytes = bytes.size.toLong(),
            packageSha256 = digest,
            files = listOf(ModelFileDescriptor("fixture.bin", bytes.size.toLong(), digest)),
        ), "e".repeat(64))
        val writer = CoreQaQuarantineWriter(root, bytes.size.toLong(), digest) { Long.MAX_VALUE }
        writer.stage({ ByteArrayInputStream(bytes) }, {})
        // Existing journal schema; synthetic fixture initialized before the scoped lease.
        val store = ModelInstallJournalStore(journals, nowMs = { 10L })
        val record = store.write(store.newRecord(CoreQaScopedInstallJournal.OPERATION_ID, expected,
            ModelInstallOrigin.MANUAL))
        return Fixture(bytes, expected, writer, record)
    }

    private fun target(f: Fixture) = File(File(models, ".staging"),
        "${f.expected.descriptor.modelId}-${f.expected.descriptor.revision}-${f.expected.descriptor.version}")
    private fun data(f: Fixture) = File(target(f), "fixture.bin")
    private fun metadata(f: Fixture) = File(target(f), ".voica-model-descriptor.properties")

    private fun evidence(f: Fixture, presence: CoreQaQuarantinePresence): CoreQaInstallRecoveryEvidence {
        val record = ModelInstallJournalStore(journals).read(f.record.operationId)
        val observed = CoreQaStorageReader(f.expected).inspect(root.toPath())
        return CoreQaInstallRecoveryEvidence(CoreQaPolicy.PACKAGE, presence,
            record?.let { CoreQaRecoveryJournal.Recorded(it) } ?: CoreQaRecoveryJournal.Absent,
            observed.installed, observed.activation)
    }

    private fun copy(f: Fixture, transfer: CoreQaStagingTransfer = CoreQaStagingTransfer(f.expected) { Long.MAX_VALUE },
        prior: ModelInstallJournalRecord = f.record, checkCancelled: () -> Unit = {},
        onCopied: (Long) -> Unit = {}): CoreQaStagingCopyReceipt =
        f.writer.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            transfer.copyLocked(base, prior, evidence(f, presence), integrity, checkCancelled, onCopied)
        }

    @Test fun syntheticCopyUsesExistingLayoutAndPreservesJournalAndQuarantine() {
        val f = fixture()
        val raw = recordFile.readBytes()
        val receipt = copy(f)
        assertEquals(CoreQaStagingCopyReceipt(f.bytes.size.toLong(), sha(f.bytes)), receipt)
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
        assertEquals(f.record, ModelInstallJournalStore(journals).read(f.record.operationId))
        val props = Properties().apply { metadata(f).inputStream().use { load(it) } }
        assertEquals(f.expected, ModelDescriptorSnapshotCodec.decode(props))
        val storage = ModelStorage(models)
        assertEquals(ModelVerificationResult.Valid, storage.verifyDirectory(f.expected.descriptor, target(f)))
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, CoreQaStorageReader(f.expected).inspect(root.toPath()).layout)
        assertEquals(emptyActivation, storage.activationState(f.expected.descriptor.modelId))
        assertTrue(File(models, "installed").list()!!.isEmpty())
        assertTrue(File(models, "state").list()!!.isEmpty())
        assertFalse(File(target(f), ".confirmed-good").exists())
        assertThrows(IllegalStateException::class.java) { copy(f) }
        assertArrayEquals(f.bytes, data(f).readBytes())
        println("COREQA_STAGING_TRANSFER_HOST syntheticCopy=true existingLayout=true journalUnchanged=true sourceRetained=true realTransfer=false nativeExecution=false")
    }

    @Test fun spaceBudgetIncludesReserveAndDeniesBeforeWriting() {
        val f = fixture()
        val transfer = CoreQaStagingTransfer(f.expected) { Long.MAX_VALUE }
        val budget = f.writer.withIntegrityReviewLease({}) { base, presence, integrity ->
            transfer.inspectBudgetLocked(base, f.record, evidence(f, presence), integrity)
        }
        assertEquals(f.bytes.size.toLong(), budget.copyBytes)
        assertEquals(128L * 1024 * 1024 + 128 * 1024, budget.reserveBytes)
        assertEquals(budget.copyBytes + budget.reserveBytes, budget.requiredFreeBytes)
        assertFalse(models.exists())
        assertThrows(IllegalStateException::class.java) {
            copy(f, CoreQaStagingTransfer(f.expected) { budget.requiredFreeBytes - 1 })
        }
        assertFalse(models.exists())
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun lateSpaceLossPreservesUntrustedEmptyStagingAndJournal() {
        val f = fixture()
        val raw = recordFile.readBytes()
        var calls = 0
        assertThrows(IllegalStateException::class.java) {
            copy(f, CoreQaStagingTransfer(f.expected) { if (calls++ == 0) Long.MAX_VALUE else 0L })
        }
        assertTrue(target(f).isDirectory)
        assertFalse(data(f).exists())
        assertFalse(metadata(f).exists())
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, CoreQaStorageReader(f.expected).inspect(root.toPath()).layout)
        assertArrayEquals(raw, recordFile.readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun cancellationKeepsPartialCopyAndBlocksAutomaticRetry() {
        val f = fixture(ByteArray(1024 * 1024 + 5) { (it % 251).toByte() })
        val raw = recordFile.readBytes()
        var partial = 0L
        assertThrows(CancellationException::class.java) {
            copy(f, onCopied = { partial = it; throw CancellationException("synthetic cancel during copy") })
        }
        assertTrue(partial in 1L until f.bytes.size.toLong())
        assertEquals(partial, data(f).length())
        assertFalse(metadata(f).exists())
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, CoreQaStorageReader(f.expected).inspect(root.toPath()).layout)
        assertThrows(IllegalStateException::class.java) { copy(f) }
        assertEquals(partial, data(f).length())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
    }

    @Test fun persistedSameSizeTamperNeverCommitsSnapshotOrDeletesSource() {
        val f = fixture()
        val raw = recordFile.readBytes()
        val altered = f.bytes.copyOf().apply { this[0] = 99 }
        assertThrows(IllegalStateException::class.java) {
            copy(f, onCopied = { data(f).writeBytes(altered) })
        }
        assertArrayEquals(altered, data(f).readBytes())
        assertFalse(metadata(f).exists())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
    }

    @Test fun staleCancelledForeignAndExistingStorageDenyBeforeCopy() {
        val f = fixture()
        assertThrows(IllegalStateException::class.java) { copy(f, prior = f.record.copy(updatedAtMs = 11L)) }
        val store = ModelInstallJournalStore(journals, nowMs = { 20L })
        val cancelled = store.write(f.record.copy(phase = ModelInstallPhase.CANCELLED, cancelRequested = true))
        assertThrows(IllegalStateException::class.java) { copy(f, prior = cancelled) }
        val restored = store.write(f.record)
        f.writer.withIntegrityReviewLease({}) { base, presence, integrity ->
            assertThrows(IllegalStateException::class.java) {
                CoreQaStagingTransfer(f.expected) { Long.MAX_VALUE }.copyLocked(base, restored,
                    evidence(f, presence).copy(applicationId = "io.github.ioannes78.voica.qa"), integrity)
            }
        }
        assertFalse(models.exists())
        ModelStorage(models)
        val sentinel = File(models, "historical").apply { writeText("preserve") }
        assertThrows(IllegalStateException::class.java) { copy(f, prior = restored) }
        assertEquals("preserve", sentinel.readText())
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun pinnedScopeRejectsTinyCandidateAndRealTransferEntranceIsClosed() {
        val expected = pinned()
        assertTrue(quarantine.parentFile!!.mkdir())
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        val scoped = CoreQaScopedInstallJournal.fromPinnedManifest(CoreQaPolicy.PACKAGE,
            root, manifest().inputStream())
        val prior = scoped.beginIntent()
        assertThrows(IllegalStateException::class.java) { scoped.inspectStagingBudget(prior) }
        assertThrows(IllegalStateException::class.java) {
            CoreQaStagingTransfer(expected) { Long.MAX_VALUE }.copyLocked(root.toPath(), prior,
                scoped.inspect(), CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY)
        }
        assertFalse(models.exists())
        assertEquals(CoreQaRecoveryJournal.Recorded(prior), scoped.inspect().journal)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), quarantine.readBytes())
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
    }
}
