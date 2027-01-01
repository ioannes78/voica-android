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
class CoreQaStagingRetryTest {
    private val root = Files.createTempDirectory("coreqa-r16-host").toFile().canonicalFile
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
            displayName = "R16 host retry", downloadUrl = "https://example.invalid/fixture.bin",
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

    private val retryFile = File(journalRoot, CoreQaScopedInstallJournal.RETRY_OPERATION_ID + ".properties")

    private fun released(f: Fixture): ModelInstallJournalRecord {
        copy(f)
        val terminal = cancel(f)
        val scoped = journal(f.expected)
        scoped.releaseSyntheticStaging(terminal, scoped.inspectStagingRollback(terminal), true)
        return terminal
    }

    @Test fun oneRetryPreservesTerminalHistoryAndCopiesAgain() {
        val f = fixture()
        val terminal = released(f)
        val original = recordFile.readBytes()
        val scoped = journal(f.expected)
        val retry = scoped.beginSyntheticRetry(terminal, true)
        assertEquals(1, retry.attempt)
        assertEquals(2L, retry.executorGeneration)
        assertEquals(ModelInstallPhase.REQUESTED, retry.phase)
        assertTrue(retry.createdAtMs > terminal.updatedAtMs)
        assertTrue(retryFile.isFile)
        assertEquals(CoreQaRecoveryJournal.Recorded(retry), journal(f.expected).inspectStagingRecovery().consistency.evidence.journal)
        assertEquals(f.bytes.size.toLong(), scoped.inspectStagingBudget(retry).copyBytes)
        assertEquals(f.bytes.size.toLong(), scoped.copySyntheticRetry(retry).bytes)
        assertArrayEquals(f.bytes, data(f).readBytes())
        val cancelled = scoped.cancelInterruptedStaging(scoped.markStagingInterrupted(retry))
        scoped.releaseSyntheticStaging(cancelled, scoped.inspectStagingRollback(cancelled), true)
        assertArrayEquals(original, recordFile.readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertEquals(CoreQaRecoveryJournal.Recorded(cancelled), journal(f.expected).inspectStagingRecovery().consistency.evidence.journal)
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(cancelled, true) }
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal, true) }
        println("COREQA_STAGING_RETRY_HOST syntheticOnly=true terminalHistoryRetained=true oneRetry=true sameLease=true realInstall=false nativeExecution=false")
    }

    @Test fun confirmationStaleAndUnreleasedStageDenyRetry() {
        val f = fixture()
        copy(f)
        val terminal = cancel(f)
        val raw = recordFile.readBytes()
        val scoped = journal(f.expected)
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal, true) }
        scoped.releaseSyntheticStaging(terminal, scoped.inspectStagingRollback(terminal), true)
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal, false) }
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal.copy(updatedAtMs = terminal.updatedAtMs + 1), true) }
        assertFalse(retryFile.exists())
        assertArrayEquals(raw, recordFile.readBytes())
    }

    @Test fun cancelledRetryCommitKeepsOriginalAndRemovesOwnTemporary() {
        val f = fixture()
        val terminal = released(f)
        val raw = recordFile.readBytes()
        val tmp = File(journalRoot, retryFile.name + ".tmp")
        val scoped = journal(f.expected)
        assertThrows(CancellationException::class.java) {
            scoped.beginSyntheticRetry(terminal, true) {
                if (tmp.exists()) throw CancellationException("stop before retry move")
            }
        }
        assertFalse(tmp.exists())
        assertFalse(retryFile.exists())
        assertArrayEquals(raw, recordFile.readBytes())
        assertEquals(CoreQaRecoveryJournal.Recorded(terminal), scoped.inspectStagingRecovery().consistency.evidence.journal)
    }

    @Test fun tamperedSourceAndUnexpectedEmptySubdirectoryDenyRetry() {
        val f = fixture()
        val terminal = released(f)
        val raw = recordFile.readBytes()
        val scoped = journal(f.expected)
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal, true) }
        quarantine.writeBytes(f.bytes)
        val extra = File(File(models, "installed"), f.expected.descriptor.modelId)
        assertTrue(extra.mkdir())
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal, true) }
        assertTrue(extra.isDirectory)
        assertArrayEquals(raw, recordFile.readBytes())
        assertFalse(retryFile.exists())
    }

    @Test fun orphanRetryOrThirdJournalFailsClosed() {
        val f = fixture()
        val terminal = released(f)
        val scoped = journal(f.expected)
        val raw = recordFile.readBytes()
        val retry = scoped.beginSyntheticRetry(terminal, true)
        val extra = File(journalRoot, "unknown.properties").apply { writeText("preserve") }
        assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, scoped.inspectStagingRecovery().consistency.evidence.journal)
        assertTrue(extra.delete())
        assertTrue(recordFile.delete()) // synthetic corruption only
        assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, scoped.inspectStagingRecovery().consistency.evidence.journal)
        assertThrows(IllegalStateException::class.java) { scoped.copySyntheticRetry(retry) }
        recordFile.writeBytes(raw)
        assertEquals(CoreQaRecoveryJournal.Recorded(retry), scoped.inspectStagingRecovery().consistency.evidence.journal)
        assertTrue(retryFile.isFile)
    }

    @Test fun retryCopyRejectsOldRecordAndNonemptyLayout() {
        val f = fixture()
        val terminal = released(f)
        val scoped = journal(f.expected)
        val retry = scoped.beginSyntheticRetry(terminal, true)
        assertThrows(IllegalStateException::class.java) { scoped.copySyntheticRetry(terminal) }
        val extra = File(File(models, ".staging"), "foreign").apply { writeText("preserve") }
        assertThrows(IllegalStateException::class.java) { scoped.copySyntheticRetry(retry) }
        assertEquals("preserve", extra.readText())
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun pinnedIdentityCannotBeginRetry() {
        assertTrue(quarantine.parentFile!!.mkdir())
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        val scoped = CoreQaScopedInstallJournal.fromPinnedManifest(CoreQaPolicy.PACKAGE, root, manifest().inputStream())
        val terminal = scoped.markCancelled(scoped.beginIntent())
        val raw = recordFile.readBytes()
        assertThrows(IllegalStateException::class.java) { scoped.beginSyntheticRetry(terminal, true) }
        assertArrayEquals(raw, recordFile.readBytes())
        assertFalse(retryFile.exists())
        assertFalse(models.exists())
    }
}
