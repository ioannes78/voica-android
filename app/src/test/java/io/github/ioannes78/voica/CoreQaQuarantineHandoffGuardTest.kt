package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelStorage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Product pin metadata with tiny synthetic bytes only; no real model operations. */
class CoreQaQuarantineHandoffGuardTest {
    private val root = Files.createTempDirectory("coreqa-handoff-host").toFile().canonicalFile
    private val bytes = byteArrayOf(21, 22, 23, 24)
    private val directory = File(root, "coreqa-model-quarantine")
    private val candidate = File(directory, "candidate.quarantine")
    private val journalRoot = File(root, "model-install-journal")
    private val models = File(root, "models")
    private val recordFile = File(journalRoot, CoreQaScopedInstallJournal.OPERATION_ID + ".properties")

    @After fun cleanup() { root.deleteRecursively() }

    private fun manifest(): File {
        val path = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") assertNotNull(path)
        assumeNotNull(path)
        return File(requireNotNull(path))
    }

    private fun pinned() = CoreQaPinnedModelQuarantine(CoreQaPolicy.PACKAGE, root,
        CoreQaPinnedModelCatalog.read(manifest().inputStream())) { Long.MAX_VALUE }

    private fun journal() = CoreQaScopedInstallJournal.fromPinnedManifest(
        CoreQaPolicy.PACKAGE, root, manifest().inputStream(), nowMs = { 100L },
    )

    private fun putTinyCandidate() {
        assertTrue(directory.mkdir())
        candidate.writeBytes(bytes)
    }

    private fun assertDeniedBeforeSourceOpen(scoped: CoreQaPinnedModelQuarantine = pinned()) {
        var opened = false
        assertThrows(IllegalStateException::class.java) {
            scoped.stage({ opened = true; ByteArrayInputStream(bytes) }, {})
        }
        assertFalse(opened)
        assertThrows(IllegalStateException::class.java) { scoped.discard() }
    }

    @Test fun durableIntentAndTerminalRecordsProtectCandidateAcrossReconstruction() {
        putTinyCandidate()
        val first = journal().beginIntent()
        val recorded = recordFile.readBytes()
        // Reconstruct both adapters; no in-memory receipt/ownership needed.
        assertDeniedBeforeSourceOpen()
        assertArrayEquals(bytes, candidate.readBytes())
        assertArrayEquals(recorded, recordFile.readBytes())
        val interrupted = journal().markInterrupted(first)
        assertDeniedBeforeSourceOpen()
        val cancelled = journal().markCancelled(interrupted)
        assertEquals(ModelInstallPhase.CANCELLED, cancelled.phase)
        assertDeniedBeforeSourceOpen()
        assertArrayEquals(bytes, candidate.readBytes())
        assertEquals(CoreQaRecoveryJournal.Recorded(cancelled), journal().inspect().journal)
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, journal().inspectStorageReview().preservation)
        assertFalse(models.exists())
        println("COREQA_QUARANTINE_HANDOFF_HOST exactPin=true sharedLease=true terminalPreserved=true cleanScopeOnly=true realInstall=false nativeExecution=false")
    }

    @Test fun cleanExplicitSyntheticDiscardBeforeIntentCannotLeaveAnIntent() {
        putTinyCandidate()
        val scoped = pinned()
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, scoped.inspect())
        // Existing explicit discard operation, only a four-byte synthetic fixture.
        scoped.discard()
        assertEquals(CoreQaQuarantinePresence.ABSENT, scoped.inspect())
        assertFalse(candidate.exists())
        assertThrows(IllegalStateException::class.java) { journal().beginIntent() }
        assertFalse(journalRoot.exists())
        assertFalse(models.exists())
    }

    @Test fun emptyMalformedAndSymlinkJournalRootDenyBeforeCreatingQuarantine() {
        val scoped = pinned()
        assertTrue(journalRoot.mkdir())
        assertDeniedBeforeSourceOpen(scoped)
        assertFalse(directory.exists())
        assertTrue(journalRoot.delete())
        journalRoot.writeText("unreadable journal root")
        assertDeniedBeforeSourceOpen(scoped)
        assertEquals("unreadable journal root", journalRoot.readText())
        assertTrue(journalRoot.delete())
        val missing = File(root, "missing-target")
        Files.createSymbolicLink(journalRoot.toPath(), missing.toPath())
        assertDeniedBeforeSourceOpen(scoped)
        assertTrue(Files.isSymbolicLink(journalRoot.toPath()))
        assertFalse(missing.exists())
        assertFalse(directory.exists())
    }

    @Test fun existingModelStorageBlocksPinnedStageAndDiscardWithoutJournal() {
        val scoped = pinned()
        putTinyCandidate()
        ModelStorage(models) // existing empty legacy layout, synthetic host root only
        val review = journal().inspectStorageReview()
        assertEquals(CoreQaStorageLayout.EMPTY_LAYOUT, review.storage.layout)
        assertDeniedBeforeSourceOpen(scoped)
        assertArrayEquals(bytes, candidate.readBytes())
        val sentinel = File(models, "historical").apply { writeText("protect") }
        assertDeniedBeforeSourceOpen(scoped)
        assertEquals("protect", sentinel.readText())
        assertEquals(CoreQaStorageObservation.UNKNOWN, journal().inspectStorageReview().storage)
        assertFalse(journalRoot.exists())
    }

    @Test fun unexpectedQuarantineLeavesBlockEveryReviewAndMutationWithoutCleanup() {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val writer = CoreQaQuarantineWriter(root, bytes.size.toLong(), digest) { Long.MAX_VALUE }
        writer.stage({ ByteArrayInputStream(bytes) }, {})
        val extra = File(directory, ".abandoned.tmp").apply { writeText("preserve") }
        assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer.inspect())
        assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, pinned().inspect())
        assertThrows(IllegalStateException::class.java) { writer.reverify({}) }
        assertThrows(IllegalStateException::class.java) { writer.discard() }
        assertDeniedBeforeSourceOpen()
        assertThrows(IllegalStateException::class.java) { journal().beginIntent() }
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, journal().inspectStorageReview().preservation)
        assertArrayEquals(bytes, candidate.readBytes())
        assertEquals("preserve", extra.readText())
        assertFalse(journalRoot.exists())
        // Even without the fixed candidate an orphan leaf is not absence.
        assertTrue(candidate.delete()) // test-only fixture mutation
        assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer.inspect())
        var opened = false
        assertThrows(IllegalStateException::class.java) {
            writer.stage({ opened = true; ByteArrayInputStream(bytes) }, {})
        }
        assertFalse(opened)
        assertEquals("preserve", extra.readText())
    }

    @Test fun sharedLeaseDeniesInterleavingForegroundDiscardDuringIntentCommit() {
        putTinyCandidate()
        val scoped = pinned()
        var attempted = false
        val intent = journal().beginIntent {
            if (!attempted) {
                attempted = true
                assertThrows(IllegalStateException::class.java) { scoped.discard() }
                assertArrayEquals(bytes, candidate.readBytes())
            }
        }
        assertTrue(attempted)
        assertEquals(ModelInstallPhase.REQUESTED, intent.phase)
        assertDeniedBeforeSourceOpen(scoped)
        assertEquals(CoreQaRecoveryJournal.Recorded(intent), journal().inspect().journal)
        assertArrayEquals(bytes, candidate.readBytes())
        assertFalse(models.exists())
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
    }
}
