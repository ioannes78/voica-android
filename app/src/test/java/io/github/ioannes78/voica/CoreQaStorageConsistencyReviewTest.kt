package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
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

/** Exact metadata and tiny distinct synthetic files only; no real weights or native runtime. */
class CoreQaStorageConsistencyReviewTest {
    private val root = Files.createTempDirectory("coreqa-storage-review-host").toFile().canonicalFile
    private val models = File(root, "models")
    private val bytes = byteArrayOf(10, 20, 30, 40)
    private val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @After fun cleanup() { root.deleteRecursively() }

    private fun manifest(): File {
        val path = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI requires the exact published manifest", path)
        }
        assumeNotNull(path)
        return File(requireNotNull(path))
    }

    private fun pinned() = CoreQaPinnedModelCatalog.readInstallReviewSnapshot(manifest().inputStream())
    private fun scoped() = CoreQaScopedInstallJournal.fromPinnedManifest(
        CoreQaPolicy.PACKAGE, root, manifest().inputStream(),
    )
    private fun synthetic(): ModelDescriptorSnapshot = pinned().let {
        ModelDescriptorSnapshot(
            it.descriptor.copy(
                modelId = "coreqa-host-r11-fixture", version = "fixture-v1", revision = 1L,
                displayName = "R11 host fixture", downloadUrl = "https://example.invalid/fixture.bin",
                mirrors = emptyList(), sourceUrl = "https://example.invalid/source",
                downloadSizeBytes = bytes.size.toLong(), installedSizeBytes = bytes.size.toLong(),
                packageSha256 = digest,
                files = listOf(ModelFileDescriptor("fixture.bin", bytes.size.toLong(), digest)),
            ), "d".repeat(64),
        )
    }

    private fun promote(storage: ModelStorage, snapshot: ModelDescriptorSnapshot): File {
        val staging = storage.createStagingDirectory(snapshot.descriptor)
        File(staging, "fixture.bin").writeBytes(bytes)
        return storage.promoteVerifiedStaging(snapshot.descriptor, staging, snapshot.manifestDigest).directory
    }

    private fun review(snapshot: ModelDescriptorSnapshot, presence: CoreQaQuarantinePresence,
        integrity: CoreQaQuarantineIntegrity, observation: CoreQaStorageObservation,
        journal: CoreQaRecoveryJournal = CoreQaRecoveryJournal.Absent): CoreQaStorageConsistencyReview =
        reviewCoreQaPreservation(snapshot, CoreQaInstallRecoveryEvidence(CoreQaPolicy.PACKAGE,
            presence, journal, observation.installed, observation.activation), integrity, observation)

    @Test fun pinnedScopedReviewDoesNotCreateModelOrJournalRootsOrRelaxMutation() {
        val journal = scoped()
        val absent = journal.inspectStorageReview()
        assertEquals(CoreQaStorageLayout.ABSENT, absent.storage.layout)
        assertEquals(CoreQaQuarantineIntegrity.ABSENT, absent.quarantineIntegrity)
        assertEquals(CoreQaPreservationFinding.NO_INSTALLED_DATA_OBSERVED, absent.preservation)
        assertFalse(models.exists())
        assertFalse(File(root, "model-install-journal").exists())
        ModelStorage(models) // actual empty legacy layout, synthetic host directory only
        val empty = journal.inspectStorageReview()
        assertEquals(CoreQaStorageLayout.EMPTY_LAYOUT, empty.storage.layout)
        assertEquals(CoreQaInstalledObservation.ABSENT, empty.evidence.installed)
        // R10 writes still reject even a clean existing legacy model root.
        val quarantine = File(root, "coreqa-model-quarantine").apply { mkdir() }
        File(quarantine, "candidate.quarantine").writeBytes(bytes)
        assertThrows(IllegalStateException::class.java) { journal.beginIntent() }
        val invalidQuarantine = journal.inspectStorageReview()
        assertEquals(CoreQaQuarantineIntegrity.INVALID_OR_UNREADABLE, invalidQuarantine.quarantineIntegrity)
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, invalidQuarantine.preservation)
        assertFalse(File(root, "model-install-journal").exists())
    }

    @Test fun actualSyntheticModelStorageSeparatesStagingPromotionAndActivation() {
        val expected = synthetic()
        val storage = ModelStorage(models)
        val reader = CoreQaStorageReader(expected)
        val stage = storage.createStagingDirectory(expected.descriptor)
        File(stage, "fixture.bin").writeBytes(byteArrayOf(10))
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, reader.inspect(root.toPath()).layout)
        File(stage, "fixture.bin").writeBytes(bytes)
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, reader.inspect(root.toPath()).layout)
        val target = storage.promoteVerifiedStaging(expected.descriptor, stage, expected.manifestDigest).directory
        val promoted = reader.inspect(root.toPath())
        assertEquals(CoreQaStorageLayout.PROMOTED_UNCONFIRMED, promoted.layout)
        assertEquals(CoreQaInstalledObservation.VERIFIED_UNCONFIRMED, promoted.installed)
        assertNull(storage.activeDirectory(expected.descriptor.modelId))
        storage.confirmGood(expected.descriptor) // synthetic host marker/state only
        val confirmed = reader.inspect(root.toPath())
        assertEquals(CoreQaStorageLayout.CONFIRMED, confirmed.layout)
        assertEquals(expected.descriptor.version, confirmed.activation?.activeVersion)
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, review(expected,
            CoreQaQuarantinePresence.ABSENT, CoreQaQuarantineIntegrity.ABSENT, confirmed).preservation)
        storage.clearActivation(expected.descriptor.modelId)
        assertEquals(CoreQaStorageLayout.CONFIRMED, reader.inspect(root.toPath()).layout)
        assertArrayEquals(bytes, File(target, "fixture.bin").readBytes())
    }

    @Test fun strictInstalledReadbackRejectsSameSizeTamperMetadataAndUnexpectedLeaves() {
        val expected = synthetic()
        val storage = ModelStorage(models)
        val target = promote(storage, expected)
        val reader = CoreQaStorageReader(expected)
        val candidate = File(target, "fixture.bin")
        val meta = File(target, ".voica-model-descriptor.properties")
        val originalMeta = meta.readBytes()
        candidate.writeBytes(bytes.copyOf().also { it[0] = 99 })
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        assertEquals(99.toByte(), candidate.readBytes()[0])
        candidate.writeBytes(bytes)
        meta.writeBytes(originalMeta + "\nmodelId=duplicate\n".toByteArray())
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        meta.writeBytes(originalMeta + "\nunknown=entry\n".toByteArray())
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        meta.writeBytes(originalMeta)
        val stray = File(target, ".confirmed-good.tmp").apply { writeText("unresolved") }
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        assertEquals("unresolved", stray.readText())
        assertTrue(stray.delete())
        val marker = File(target, ".confirmed-good").apply { writeText("forged marker") }
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        assertEquals("forged marker", marker.readText())
        assertTrue(marker.delete())
        assertEquals(CoreQaStorageLayout.PROMOTED_UNCONFIRMED, reader.inspect(root.toPath()).layout)
        assertArrayEquals(originalMeta, meta.readBytes())
    }

    @Test fun unsafePathsForeignVersionAndOrphanActivationAreNeverAbsence() {
        val expected = synthetic()
        val reader = CoreQaStorageReader(expected)
        val outside = File(root, "unrelated").apply { mkdir() }
        val sentinel = File(outside, "sentinel").apply { writeText("preserve") }
        Files.createSymbolicLink(models.toPath(), outside.toPath())
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        Files.delete(models.toPath())
        ModelStorage(models)
        val installed = File(models, "installed")
        val foreign = File(installed, "other-model").apply { mkdir() }
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        assertTrue(foreign.delete())
        val state = File(File(models, "state"), expected.descriptor.modelId + ".properties")
        state.writeText("activeVersion=${expected.descriptor.version}\nactiveRevision=1\n")
        assertEquals(CoreQaStorageObservation.UNKNOWN, reader.inspect(root.toPath()))
        assertTrue(state.isFile)
        assertEquals("preserve", sentinel.readText())
    }

    @Test fun sameLeaseVerifiesBothCopiesButNeverDeletesOrAuthorizesEither() {
        val expected = synthetic()
        val target = promote(ModelStorage(models), expected)
        val writer = CoreQaQuarantineWriter(root, bytes.size.toLong(), digest) { Long.MAX_VALUE }
        writer.stage({ ByteArrayInputStream(bytes) }, {})
        val reader = CoreQaStorageReader(expected)
        val both = writer.withIntegrityReviewLease({}) { base, presence, integrity ->
            assertThrows(IllegalStateException::class.java) { writer.discard() }
            review(expected, presence, integrity, reader.inspect(base))
        }
        assertEquals(CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY, both.quarantineIntegrity)
        assertEquals(CoreQaPreservationFinding.PRESERVE_BOTH_VERIFIED_COPIES, both.preservation)
        val quarantine = File(File(root, "coreqa-model-quarantine"), "candidate.quarantine")
        assertArrayEquals(bytes, quarantine.readBytes())
        assertArrayEquals(bytes, File(target, "fixture.bin").readBytes())
        writer.discard() // explicit synthetic fixture operation, not a review action
        val sole = writer.withIntegrityReviewLease({}) { base, presence, integrity ->
            review(expected, presence, integrity, reader.inspect(base))
        }
        assertEquals(CoreQaPreservationFinding.PRESERVE_SOLE_VERIFIED_INSTALLED_COPY, sole.preservation)
        assertArrayEquals(bytes, File(target, "fixture.bin").readBytes())
        println("COREQA_STORAGE_REVIEW_HOST existingStorage=true syntheticCopies=true commonLease=true preserveOnly=true realInstall=false nativeExecution=false")
    }

    @Test fun actualPinnedIdentityNeverTreatsTinyFixtureAsInstalledOrVerified() {
        val expected = pinned()
        val stage = ModelStorage(models).createStagingDirectory(expected.descriptor)
        File(stage, expected.descriptor.files.single().relativePath).writeBytes(bytes)
        val review = scoped().inspectStorageReview()
        assertEquals(CoreQaStorageLayout.STAGING_UNTRUSTED, review.storage.layout)
        assertEquals(CoreQaPreservationFinding.PRESERVE_UNTRUSTED_STAGING, review.preservation)
        assertEquals(CoreQaInstalledObservation.INVALID_OR_UNREADABLE, review.evidence.installed)
        assertFalse(File(root, "model-install-journal").exists())
        assertArrayEquals(bytes, File(stage, expected.descriptor.files.single().relativePath).readBytes())
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
    }

    @Test fun cancelledReadbackDoesNotPublishEvidenceOrRemoveData() {
        val expected = synthetic()
        val target = promote(ModelStorage(models), expected)
        val writer = CoreQaQuarantineWriter(root, bytes.size.toLong(), digest) { Long.MAX_VALUE }
        writer.stage({ ByteArrayInputStream(bytes) }, {})
        var calls = 0
        var delivered = false
        assertThrows(CancellationException::class.java) {
            writer.withIntegrityReviewLease({
                if (++calls >= 3) throw CancellationException("synthetic review cancelled")
            }) { _, _, _ -> delivered = true }
        }
        assertFalse(delivered)
        assertThrows(CancellationException::class.java) {
            CoreQaStorageReader(expected).inspect(root.toPath()) { throw CancellationException() }
        }
        assertArrayEquals(bytes, File(target, "fixture.bin").readBytes())
        assertEquals(digest, writer.reverify({}).sha256)
        assertEquals(CoreQaStorageLayout.PROMOTED_UNCONFIRMED, CoreQaStorageReader(expected).inspect(root.toPath()).layout)
    }

    @Test fun conflictingJournalOrMismatchedEvidenceAlwaysRequiresPreservation() {
        val expected = synthetic()
        promote(ModelStorage(models), expected)
        val observation = CoreQaStorageReader(expected).inspect(root.toPath())
        val foreign = ModelInstallJournalRecord("other-operation", expected, ModelInstallOrigin.MANUAL,
            ModelInstallPhase.REQUESTED, createdAtMs = 1L, updatedAtMs = 1L)
        val runtimePhase = foreign.copy(operationId = CoreQaScopedInstallJournal.OPERATION_ID,
            phase = ModelInstallPhase.READY)
        for (journal in listOf(CoreQaRecoveryJournal.UnreadableOrConflicting,
            CoreQaRecoveryJournal.Recorded(foreign), CoreQaRecoveryJournal.Recorded(runtimePhase))) {
            assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, review(expected,
                CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY,
                observation, journal).preservation)
        }
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, review(expected,
            CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, CoreQaQuarantineIntegrity.INVALID_OR_UNREADABLE,
            observation).preservation)
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, review(expected,
            CoreQaQuarantinePresence.ABSENT, CoreQaQuarantineIntegrity.ABSENT,
            observation.copy(installed = CoreQaInstalledObservation.ABSENT)).preservation)
        assertEquals(CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL, review(expected,
            CoreQaQuarantinePresence.ABSENT, CoreQaQuarantineIntegrity.ABSENT,
            observation.copy(activation = ModelActivationState(null, null, "historical", 1L))).preservation)
    }
}
