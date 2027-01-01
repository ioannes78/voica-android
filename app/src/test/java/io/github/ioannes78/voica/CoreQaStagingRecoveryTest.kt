package io.github.ioannes78.voica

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
class CoreQaStagingRecoveryTest {
    private val root = Files.createTempDirectory("coreqa-r14-host").toFile().canonicalFile
    private val models = File(root, "models")
    private val journalRoot = File(root, "model-install-journal")
    private val recordFile = File(journalRoot, CoreQaScopedInstallJournal.OPERATION_ID + ".properties")
    private val temporary = File(journalRoot, recordFile.name + ".tmp")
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
            displayName = "R14 host recovery", downloadUrl = "https://example.invalid/fixture.bin",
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

    @Test fun fullSyntheticCopyReconcilesDurablyWithoutDeletingOrActivating() {
        val f = fixture()
        copy(f)
        val snapshot = metadata(f).readBytes()
        val reopened = journal(f.expected)
        val check = reopened.inspectStagingRecovery()
        assertEquals(CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT, check.detail)
        assertTrue(check.permitsMetadataReconciliation)
        assertThrows(IllegalStateException::class.java) { reopened.markInterrupted(f.record) }
        assertThrows(IllegalStateException::class.java) { reopened.cancelInterruptedStaging(f.record) }
        val interrupted = reopened.markStagingInterrupted(f.record)
        assertEquals(ModelInstallPhase.INTERRUPTED, interrupted.phase)
        assertTrue(interrupted.requiresUserResume)
        assertTrue(interrupted.updatedAtMs > f.record.updatedAtMs)
        assertThrows(IllegalStateException::class.java) { reopened.markStagingInterrupted(f.record) }
        val cancelled = journal(f.expected).cancelInterruptedStaging(interrupted)
        assertEquals(ModelInstallPhase.CANCELLED, cancelled.phase)
        assertTrue(cancelled.cancelRequested)
        assertFalse(cancelled.requiresUserResume)
        val terminal = journal(f.expected).inspectStagingRecovery()
        assertEquals(CoreQaRecoveryJournal.Recorded(cancelled), terminal.consistency.evidence.journal)
        assertEquals(CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT, terminal.detail)
        assertFalse(terminal.permitsMetadataReconciliation)
        assertThrows(IllegalStateException::class.java) { journal(f.expected).cancelInterruptedStaging(interrupted) }
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(snapshot, metadata(f).readBytes())
        assertTrue(File(models, "installed").list()!!.isEmpty())
        assertTrue(File(models, "state").list()!!.isEmpty())
        assertFalse(temporary.exists())
        println("COREQA_STAGING_RECOVERY_HOST syntheticOnly=true strictJournal=true stagedCas=true sourceRetained=true noDelete=true nativeExecution=false")
    }

    @Test fun partialCopyCanBeInterruptedAndCancelledWithoutResumeOrCleanup() {
        val f = fixture(ByteArray(1024 * 1024 + 5) { (it % 251).toByte() })
        assertThrows(CancellationException::class.java) {
            copy(f) { throw CancellationException("synthetic partial copy") }
        }
        val partial = data(f).readBytes()
        assertTrue(partial.isNotEmpty() && partial.size < f.bytes.size)
        val scoped = journal(f.expected)
        assertEquals(CoreQaStagingDetail.PARTIAL_DATA, scoped.inspectStagingRecovery().detail)
        val interrupted = scoped.markStagingInterrupted(f.record)
        val cancelled = scoped.cancelInterruptedStaging(interrupted)
        assertEquals(ModelInstallPhase.CANCELLED, cancelled.phase)
        assertThrows(IllegalStateException::class.java) { copy(f) }
        assertArrayEquals(partial, data(f).readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertFalse(metadata(f).exists())
    }

    @Test fun noStagingUsesOldGuardButEmptyLayoutAndEmptyStageAllowExplicitReconciliation() {
        val f = fixture()
        val scoped = journal(f.expected)
        assertEquals(CoreQaStagingDetail.NO_STAGING, scoped.inspectStagingRecovery().detail)
        assertThrows(IllegalStateException::class.java) { scoped.markStagingInterrupted(f.record) }
        val storage = ModelStorage(models)
        assertEquals(CoreQaStagingDetail.EMPTY_LAYOUT, scoped.inspectStagingRecovery().detail)
        val interrupted = scoped.markStagingInterrupted(f.record)
        storage.createStagingDirectory(f.expected.descriptor) // host fixture only
        assertEquals(CoreQaStagingDetail.EMPTY_STAGING, scoped.inspectStagingRecovery().detail)
        assertEquals(ModelInstallPhase.CANCELLED, scoped.cancelInterruptedStaging(interrupted).phase)
        assertTrue(target(f).isDirectory)
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun fullBytesWithoutSnapshotAreNotPromotedOrTreatedAsCompletedInstall() {
        val f = fixture()
        assertThrows(CancellationException::class.java) {
            copy(f) { if (it == f.bytes.size.toLong()) throw CancellationException("cancel before readback and snapshot") }
        }
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertFalse(metadata(f).exists())
        val scoped = journal(f.expected)
        val report = scoped.inspectStagingRecovery()
        assertEquals(CoreQaStagingDetail.FULL_DATA_NO_SNAPSHOT, report.detail)
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, report.consistency.storage.layout)
        val record = scoped.markStagingInterrupted(f.record)
        assertEquals(ModelInstallPhase.INTERRUPTED, record.phase)
        assertFalse(metadata(f).exists())
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun sameSizeTamperAndMissingQuarantineDenyMetadataChanges() {
        val f = fixture()
        copy(f)
        val raw = recordFile.readBytes()
        data(f).writeBytes(f.bytes.copyOf().apply { this[0] = 99 })
        val scoped = journal(f.expected)
        assertEquals(CoreQaStagingDetail.DENY_UNKNOWN_OR_INSTALLED, scoped.inspectStagingRecovery().detail)
        assertThrows(IllegalStateException::class.java) { scoped.markStagingInterrupted(f.record) }
        assertArrayEquals(raw, recordFile.readBytes())
        assertEquals(99.toByte(), data(f).readBytes()[0])
        data(f).writeBytes(f.bytes)
        assertTrue(quarantine.delete()) // deliberately missing synthetic source fixture
        val report = scoped.inspectStagingRecovery()
        assertEquals(CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT, report.detail)
        assertFalse(report.permitsMetadataReconciliation)
        assertThrows(IllegalStateException::class.java) { scoped.markStagingInterrupted(f.record) }
        assertArrayEquals(raw, recordFile.readBytes())
        assertArrayEquals(f.bytes, data(f).readBytes())
    }

    @Test fun foreignLeavesAndOrphanActivationDenyAndPreserve() {
        val f = fixture()
        copy(f)
        val raw = recordFile.readBytes()
        val extra = File(target(f), "foreign").apply { writeText("preserve") }
        val scoped = journal(f.expected)
        assertFalse(scoped.inspectStagingRecovery().permitsMetadataReconciliation)
        assertThrows(IllegalStateException::class.java) { scoped.markStagingInterrupted(f.record) }
        assertEquals("preserve", extra.readText())
        assertTrue(extra.delete()) // test-only fixture mutation
        val state = File(File(models, "state"), f.expected.descriptor.modelId + ".properties")
        state.writeText("activeVersion=${f.expected.descriptor.version}\nactiveRevision=1\n")
        assertEquals(CoreQaStagingDetail.DENY_UNKNOWN_OR_INSTALLED, scoped.inspectStagingRecovery().detail)
        assertThrows(IllegalStateException::class.java) { scoped.markStagingInterrupted(f.record) }
        assertArrayEquals(raw, recordFile.readBytes())
        assertTrue(state.isFile)
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(f.bytes, data(f).readBytes())
    }

    @Test fun cancelBeforeAtomicJournalMovePreservesPriorRecordAndBothCopies() {
        val f = fixture()
        copy(f)
        val raw = recordFile.readBytes()
        val scoped = journal(f.expected)
        assertThrows(CancellationException::class.java) {
            scoped.markStagingInterrupted(f.record) {
                if (temporary.exists()) throw CancellationException("cancel before atomic move")
            }
        }
        assertFalse(temporary.exists())
        assertArrayEquals(raw, recordFile.readBytes())
        assertEquals(CoreQaRecoveryJournal.Recorded(f.record), scoped.inspectStagingRecovery().consistency.evidence.journal)
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(f.bytes, data(f).readBytes())
    }

    @Test fun exactPinnedMetadataNeverAdmitsTinyFilesOrSyntheticFactory() {
        val expected = pinned()
        assertThrows(IllegalArgumentException::class.java) { journal(expected) }
        assertTrue(quarantine.parentFile!!.mkdir())
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        val scoped = CoreQaScopedInstallJournal.fromPinnedManifest(CoreQaPolicy.PACKAGE,
            root, manifest().inputStream())
        val prior = scoped.beginIntent()
        val stage = ModelStorage(models).createStagingDirectory(expected.descriptor)
        val tiny = File(stage, expected.descriptor.files.single().relativePath).apply { writeBytes(byteArrayOf(5, 6)) }
        val raw = recordFile.readBytes()
        val report = scoped.inspectStagingRecovery()
        assertEquals(CoreQaStagingDetail.PARTIAL_DATA, report.detail)
        assertFalse(report.permitsMetadataReconciliation)
        assertThrows(IllegalStateException::class.java) { scoped.markStagingInterrupted(prior) }
        assertArrayEquals(raw, recordFile.readBytes())
        assertArrayEquals(byteArrayOf(5, 6), tiny.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), quarantine.readBytes())
    }
}
