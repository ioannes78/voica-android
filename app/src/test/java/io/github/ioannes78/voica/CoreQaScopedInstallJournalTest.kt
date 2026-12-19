package io.github.ioannes78.voica

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Only pinned metadata and tiny synthetic host data; never a real install or native call. */
class CoreQaScopedInstallJournalTest {
    private val root = Files.createTempDirectory("coreqa-scoped-journal-host").toFile()
    private val bytes = byteArrayOf(7, 8, 9, 10)
    private val quarantine = File(root, "coreqa-model-quarantine")
    private val candidate = File(quarantine, "candidate.quarantine")
    private val directory = File(root, "model-install-journal")
    private val target = File(directory, CoreQaScopedInstallJournal.OPERATION_ID + ".properties")
    private val temp = File(directory, target.name + ".tmp")
    private val models = File(root, "models")

    @After fun cleanup() { root.deleteRecursively() }

    private fun manifest(): File {
        val path = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI requires pinned metadata", path)
        }
        assumeNotNull(path)
        return File(requireNotNull(path))
    }

    private fun journal() = CoreQaScopedInstallJournal.fromPinnedManifest(
        CoreQaPolicy.PACKAGE, root, manifest().inputStream(), nowMs = { 50L },
    )

    private fun occupied() {
        check(quarantine.mkdir())
        candidate.writeBytes(bytes)
    }

    @Test fun foreignPackageAndAbsentQuarantineCannotCreateJournal() {
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaScopedInstallJournal.fromPinnedManifest("io.github.ioannes78.voica.qa",
                root, ByteArrayInputStream(byteArrayOf(1)))
        }
        assertTrue(root.list()!!.isEmpty())
        val journal = journal()
        assertTrue(root.list()!!.isEmpty())
        val observation = journal.inspect()
        assertEquals(CoreQaRecoveryJournal.Absent, observation.journal)
        assertEquals(CoreQaQuarantinePresence.ABSENT, observation.quarantine)
        assertFalse(directory.exists())
        assertFalse(models.exists())
        assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
        assertFalse(directory.exists())
    }

    @Test fun durableIntentUsesExistingSchemaWithoutReadinessOrModelMutation() {
        occupied()
        val journal = journal()
        val record = journal.beginIntent()
        assertEquals(ModelInstallPhase.REQUESTED, record.phase)
        assertEquals(ModelInstallOrigin.MANUAL, record.origin)
        assertEquals(ModelInstallExecutorKind.NONE, record.executorKind)
        assertEquals(0L, record.downloadedBytes)
        assertEquals(CoreQaPolicy.GEMMA_BYTES, requireNotNull(record.totalBytes))
        assertEquals(record, ModelInstallJournalStore(directory).read(record.operationId))
        assertEquals(CoreQaRecoveryJournal.Recorded(record), journal().inspect().journal)
        assertTrue(target.isFile)
        assertFalse(temp.exists())
        assertFalse(models.exists())
        assertArrayEquals(bytes, candidate.readBytes())
        assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
        val review = CoreQaInstallRecoveryAudit.fromPinnedManifest(manifest().inputStream())
        assertEquals(CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW, review.review(journal.inspect()))
        assertFalse(CoreQaPolicy.allowsFullModelManager(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
    }

    @Test fun strictReadRejectsCorruptDuplicateUnknownOversizeAndMultipleEntries() {
        occupied()
        val journal = journal()
        journal.beginIntent()
        val original = target.readBytes()
        val invalid = listOf(
            "bad=journal\n".toByteArray(),
            original + "\nphase=REQUESTED\n".toByteArray(),
            original + "\nunknownField=value\n".toByteArray(),
            ByteArray(128 * 1024 + 1) { 1 },
        )
        for (content in invalid) {
            target.writeBytes(content)
            assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, journal.inspect().journal)
            assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
            assertArrayEquals(content, target.readBytes())
        }
        target.writeBytes(original)
        val wrongName = File(directory, "different.properties")
        Files.move(target.toPath(), wrongName.toPath())
        assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, journal.inspect().journal)
        Files.move(wrongName.toPath(), target.toPath())
        temp.writeText("abandoned temp")
        assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, journal.inspect().journal)
        assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
        assertEquals("abandoned temp", temp.readText())
        assertTrue(temp.delete())
        wrongName.writeBytes(original)
        assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, journal.inspect().journal)
        assertTrue(wrongName.delete())
        val unrelated = File(root, "unrelated").apply { writeBytes(original) }
        assertTrue(target.delete())
        Files.createSymbolicLink(target.toPath(), unrelated.toPath())
        assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, journal.inspect().journal)
        assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
        assertArrayEquals(original, unrelated.readBytes())
        assertArrayEquals(bytes, candidate.readBytes())
    }

    @Test fun compareAndSetOnlyInterruptsOrCancelsNeverResumesOrActivates() {
        occupied()
        val first = journal().beginIntent()
        val interrupted = journal().markInterrupted(first)
        assertEquals(ModelInstallPhase.INTERRUPTED, interrupted.phase)
        assertTrue(interrupted.requiresUserResume)
        assertFalse(interrupted.cancelRequested)
        assertTrue(interrupted.updatedAtMs > first.updatedAtMs)
        assertThrows(IllegalStateException::class.java) { journal().markCancelled(first) }
        assertThrows(IllegalStateException::class.java) { journal().markInterrupted(interrupted) }
        val cancelled = journal().markCancelled(interrupted)
        assertEquals(ModelInstallPhase.CANCELLED, cancelled.phase)
        assertFalse(cancelled.requiresUserResume)
        assertTrue(cancelled.cancelRequested)
        assertTrue(cancelled.updatedAtMs > interrupted.updatedAtMs)
        assertEquals(CoreQaRecoveryJournal.Recorded(cancelled), journal().inspect().journal)
        assertThrows(IllegalStateException::class.java) { journal().markInterrupted(cancelled) }
        assertThrows(IllegalStateException::class.java) { journal().beginIntent() }
        assertFalse(temp.exists())
        assertFalse(models.exists())
        assertArrayEquals(bytes, candidate.readBytes())
    }

    @Test fun cancellationBeforeAtomicMovePreservesPriorRecordAndQuarantine() {
        occupied()
        val journal = journal()
        val cancelBeforeMove = {
            if (temp.exists()) throw CancellationException("synthetic pre-move cancellation")
        }
        assertThrows(CancellationException::class.java) { journal.beginIntent(cancelBeforeMove) }
        assertFalse(target.exists())
        assertFalse(temp.exists())
        assertEquals(CoreQaRecoveryJournal.Absent, journal.inspect().journal)
        val prior = journal.beginIntent()
        val persisted = target.readBytes()
        assertThrows(CancellationException::class.java) {
            journal.markInterrupted(prior, cancelBeforeMove)
        }
        assertArrayEquals(persisted, target.readBytes())
        assertFalse(temp.exists())
        assertEquals(CoreQaRecoveryJournal.Recorded(prior), journal.inspect().journal)
        assertArrayEquals(bytes, candidate.readBytes())
        assertEquals(ModelInstallPhase.INTERRUPTED, journal.markInterrupted(prior).phase)
    }

    @Test fun existingModelRootAndMissingQuarantineDenyMutationPreserveData() {
        occupied()
        val journal = journal()
        assertTrue(models.mkdir())
        val sentinel = File(models, "existing-data").apply { writeText("preserve") }
        assertEquals(CoreQaInstalledObservation.INVALID_OR_UNREADABLE, journal.inspect().installed)
        assertNull(journal.inspect().activation)
        assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
        assertFalse(directory.exists())
        assertEquals("preserve", sentinel.readText())
        assertTrue(sentinel.delete())
        assertTrue(models.delete())
        val prior = journal.beginIntent()
        val persisted = target.readBytes()
        assertTrue(candidate.delete()) // synthetic lost input only; no production cleanup
        assertThrows(IllegalStateException::class.java) { journal.markCancelled(prior) }
        assertArrayEquals(persisted, target.readBytes())
        candidate.writeBytes(bytes)
        assertTrue(models.mkdir())
        assertThrows(IllegalStateException::class.java) { journal.markInterrupted(prior) }
        assertArrayEquals(persisted, target.readBytes())
        assertArrayEquals(bytes, candidate.readBytes())
    }

    @Test fun sharedQuarantineLeasePreventsReentrantJournalMutation() {
        val journal = journal()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val writer = CoreQaQuarantineWriter(root, bytes.size.toLong(), digest) { Long.MAX_VALUE }
        var checked = false
        writer.stage({ ByteArrayInputStream(bytes) }, {}, { copied, total ->
            if (copied == total) {
                assertEquals(CoreQaRecoveryJournal.UnreadableOrConflicting, journal.inspect().journal)
                assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
                assertFalse(directory.exists())
                checked = true
            }
        })
        assertTrue(checked)
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, journal.inspect().quarantine)
        assertEquals(CoreQaRecoveryJournal.Absent, journal.inspect().journal)
        assertArrayEquals(bytes, candidate.readBytes())
        assertFalse(models.exists())
        println("COREQA_SCOPED_JOURNAL_HOST actualPinnedMetadata=true existingSchema=true forcedAtomicIntent=true sharedLease=true realInstall=false nativeExecution=false")
    }
}
