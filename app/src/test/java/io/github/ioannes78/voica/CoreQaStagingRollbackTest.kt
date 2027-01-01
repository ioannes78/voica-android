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
class CoreQaStagingRollbackTest {
    private val root = Files.createTempDirectory("coreqa-r15-host").toFile().canonicalFile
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
            displayName = "R15 host rollback", downloadUrl = "https://example.invalid/fixture.bin",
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

    @Test fun fullSyntheticReleaseRequiresConfirmationAndRetainsSourceAndTerminalJournal() {
        val f = fixture()
        copy(f)
        val terminal = cancel(f)
        val raw = recordFile.readBytes()
        val scoped = journal(f.expected)
        val plan = scoped.inspectStagingRollback(terminal)
        assertEquals(CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT, plan.detail)
        assertEquals(f.bytes.size.toLong(), plan.payloadBytes)
        assertTrue(plan.snapshotBytes > 0L)
        assertThrows(IllegalStateException::class.java) {
            scoped.releaseSyntheticStaging(terminal, plan, confirmed = false)
        }
        assertArrayEquals(f.bytes, data(f).readBytes())
        val released = scoped.releaseSyntheticStaging(terminal, plan, confirmed = true)
        assertEquals(CoreQaStagingRollbackReceipt(plan.payloadBytes, plan.snapshotBytes), released)
        assertFalse(target(f).exists())
        assertTrue(File(models, ".staging").isDirectory)
        assertTrue(File(models, "installed").isDirectory)
        assertTrue(File(models, "state").isDirectory)
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
        assertEquals(CoreQaRecoveryJournal.Recorded(terminal), journal(f.expected).inspectStagingRecovery().consistency.evidence.journal)
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        val empty = scoped.inspectStagingRollback(terminal)
        assertEquals(CoreQaStagingDetail.EMPTY_LAYOUT, empty.detail)
        assertEquals(CoreQaStagingRollbackReceipt(0L, 0L), scoped.releaseSyntheticStaging(terminal, empty, true))
        assertThrows(IllegalStateException::class.java) { scoped.beginIntent() }
        println("COREQA_STAGING_ROLLBACK_HOST syntheticOnly=true confirmed=true sourceRetained=true terminalJournalRetained=true nonrecursive=true realRollback=false")
    }

    @Test fun partialPrefixMustMatchSourceBeforeRelease() {
        val f = fixture(ByteArray(1024 * 1024 + 5) { (it % 251).toByte() })
        assertThrows(CancellationException::class.java) {
            copy(f) { throw CancellationException("synthetic partial copy") }
        }
        val terminal = cancel(f)
        val scoped = journal(f.expected)
        val partial = data(f).readBytes()
        assertTrue(partial.isNotEmpty() && partial.size < f.bytes.size)
        val plan = scoped.inspectStagingRollback(terminal)
        assertEquals(CoreQaStagingDetail.PARTIAL_DATA, plan.detail)
        val altered = partial.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        data(f).writeBytes(altered)
        assertThrows(IllegalStateException::class.java) { scoped.inspectStagingRollback(terminal) }
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        assertArrayEquals(altered, data(f).readBytes())
        data(f).writeBytes(partial)
        assertEquals(partial.size.toLong(), scoped.releaseSyntheticStaging(terminal, plan, true).removedPayloadBytes)
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun cancelAfterSnapshotRemovalRequiresFreshPlanAndPreservesFullData() {
        val f = fixture()
        copy(f)
        val terminal = cancel(f)
        val raw = recordFile.readBytes()
        val scoped = journal(f.expected)
        val plan = scoped.inspectStagingRollback(terminal)
        assertThrows(CancellationException::class.java) {
            scoped.releaseSyntheticStaging(terminal, plan, true) {
                if (!metadata(f).exists()) throw CancellationException("stop after snapshot removal")
            }
        }
        assertFalse(metadata(f).exists())
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
        val fresh = journal(f.expected).inspectStagingRollback(terminal)
        assertEquals(CoreQaStagingDetail.FULL_DATA_NO_SNAPSHOT, fresh.detail)
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        scoped.releaseSyntheticStaging(terminal, fresh, true)
        assertFalse(target(f).exists())
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun cancelAfterPayloadRemovalLeavesRecognizedEmptyStage() {
        val f = fixture()
        copy(f)
        val terminal = cancel(f)
        val scoped = journal(f.expected)
        val plan = scoped.inspectStagingRollback(terminal)
        assertThrows(CancellationException::class.java) {
            scoped.releaseSyntheticStaging(terminal, plan, true) {
                if (!data(f).exists()) throw CancellationException("stop after payload removal")
            }
        }
        assertTrue(target(f).isDirectory)
        assertFalse(data(f).exists())
        assertFalse(metadata(f).exists())
        val fresh = scoped.inspectStagingRollback(terminal)
        assertEquals(CoreQaStagingDetail.EMPTY_STAGING, fresh.detail)
        assertEquals(CoreQaStagingRollbackReceipt(0L, 0L), scoped.releaseSyntheticStaging(terminal, fresh, true))
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun missingOrTamperedOriginalDeniesEvenPreviouslyReviewedPlan() {
        val f = fixture()
        copy(f)
        val terminal = cancel(f)
        val raw = recordFile.readBytes()
        val scoped = journal(f.expected)
        val plan = scoped.inspectStagingRollback(terminal)
        val altered = f.bytes.copyOf().apply { this[0] = 99 }
        quarantine.writeBytes(altered)
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        assertTrue(quarantine.delete()) // synthetic fixture mutation only
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertTrue(metadata(f).isFile)
        assertArrayEquals(raw, recordFile.readBytes())
    }

    @Test fun nonterminalStaleConflictAndForeignStorageDenyWithoutDeletion() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        assertThrows(IllegalStateException::class.java) { scoped.inspectStagingRollback(f.record) }
        val terminal = cancel(f)
        val raw = recordFile.readBytes()
        val plan = scoped.inspectStagingRollback(terminal)
        assertThrows(IllegalStateException::class.java) {
            scoped.releaseSyntheticStaging(terminal.copy(updatedAtMs = terminal.updatedAtMs + 1), plan, true)
        }
        val extra = File(target(f), "unknown").apply { writeText("preserve") }
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        assertEquals("preserve", extra.readText())
        assertTrue(extra.delete()) // synthetic fixture mutation only
        val state = File(File(models, "state"), f.expected.descriptor.modelId + ".properties")
        state.writeText("activeVersion=${f.expected.descriptor.version}\nactiveRevision=1\n")
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, plan, true) }
        assertTrue(state.isFile)
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
    }

    @Test fun stalePartialLengthDeniesEvenWhenNewBytesMatchSource() {
        val f = fixture()
        val stage = ModelStorage(models).createStagingDirectory(f.expected.descriptor)
        val payload = File(stage, "fixture.bin").apply { writeBytes(f.bytes.copyOf(2)) }
        val terminal = cancel(f)
        val scoped = journal(f.expected)
        val old = scoped.inspectStagingRollback(terminal)
        payload.writeBytes(f.bytes.copyOf(3))
        assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, old, true) }
        assertArrayEquals(f.bytes.copyOf(3), payload.readBytes())
        val fresh = scoped.inspectStagingRollback(terminal)
        assertEquals(3L, scoped.releaseSyntheticStaging(terminal, fresh, true).removedPayloadBytes)
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun exactPinnedIdentityCannotEnterSyntheticRelease() {
        val expected = pinned()
        assertTrue(quarantine.parentFile!!.mkdir())
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        val scoped = CoreQaScopedInstallJournal.fromPinnedManifest(CoreQaPolicy.PACKAGE, root, manifest().inputStream())
        val prior = scoped.beginIntent()
        val terminal = scoped.markCancelled(prior)
        val raw = recordFile.readBytes()
        val stage = ModelStorage(models).createStagingDirectory(expected.descriptor)
        val tiny = File(stage, expected.descriptor.files.single().relativePath).apply { writeBytes(byteArrayOf(5, 6)) }
        val fake = CoreQaStagingRollbackPlan(CoreQaStagingDetail.PARTIAL_DATA, 2L, 0L)
        assertThrows(IllegalStateException::class.java) { scoped.inspectStagingRollback(terminal) }
        val denied = assertThrows(IllegalStateException::class.java) { scoped.releaseSyntheticStaging(terminal, fake, true) }
        assertTrue(denied.message.orEmpty().contains("real staging rollback not admitted"))
        assertArrayEquals(raw, recordFile.readBytes())
        assertArrayEquals(byteArrayOf(5, 6), tiny.readBytes())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), quarantine.readBytes())
    }
}
