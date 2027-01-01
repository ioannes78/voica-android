package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelCatalogCodec
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelFileDescriptor
import io.github.ioannes78.voica.model.ModelStorage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Metadata and tiny synthetic host fixtures only; no downloaded weights or native runtime. */
class CoreQaInstallRecoveryAuditTest {
    private val root = Files.createTempDirectory("coreqa-install-review-host").toFile()
    private val emptyActivation = ModelActivationState(null, null, null, null)
    private val empty = CoreQaInstallRecoveryEvidence(
        CoreQaPolicy.PACKAGE, CoreQaQuarantinePresence.ABSENT, CoreQaRecoveryJournal.Absent,
        CoreQaInstalledObservation.ABSENT, emptyActivation,
    )

    @After fun cleanup() { root.deleteRecursively() }

    private fun manifest(): File {
        val path = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI requires the exact published manifest", path)
        }
        assumeNotNull(path)
        return File(requireNotNull(path))
    }

    private fun audit() = CoreQaInstallRecoveryAudit.fromPinnedManifest(manifest().inputStream())
    private fun snapshot() = CoreQaPinnedModelCatalog.readInstallReviewSnapshot(manifest().inputStream())
    private fun record(snapshot: ModelDescriptorSnapshot = snapshot()) = ModelInstallJournalRecord(
        operationId = "op-review", snapshot = snapshot, origin = ModelInstallOrigin.MANUAL,
        phase = ModelInstallPhase.REQUESTED, createdAtMs = 1L, updatedAtMs = 1L,
    )
    private fun withRecord(record: ModelInstallJournalRecord) =
        empty.copy(journal = CoreQaRecoveryJournal.Recorded(record))

    @Test fun exactPinnedManifestOnlyAndNoExecutionGrant() {
        val audit = audit()
        val snapshot = snapshot()
        val catalog = ModelCatalogCodec.decode(CoreQaPolicy.requirePinnedManifestText(manifest().readText(Charsets.UTF_8)))
        assertEquals(catalog.manifestDigest, snapshot.manifestDigest)
        assertNotEquals(CoreQaPolicy.MANIFEST_SHA256, snapshot.manifestDigest)
        assertEquals(CoreQaPolicy.GEMMA_BYTES, requireNotNull(snapshot.descriptor.downloadSizeBytes))
        val corrupted = manifest().readBytes().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaInstallRecoveryAudit.fromPinnedManifest(ByteArrayInputStream(corrupted))
        }
        for (id in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "${CoreQaPolicy.PACKAGE}.other")) {
            assertEquals(CoreQaInstallRecoveryFinding.DENY_SCOPE_OR_DESCRIPTOR,
                audit.review(empty.copy(applicationId = id)))
        }
        assertFalse(CoreQaPolicy.allowsFullModelManager(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsOfflineQa(CoreQaPolicy.PACKAGE))
    }

    @Test fun explicitAbsenceDoesNotConflateUnknownOrQuarantineReady() {
        val audit = audit()
        assertEquals(CoreQaInstallRecoveryFinding.NO_INSTALL_OBSERVED, audit.review(empty))
        assertEquals(CoreQaInstallRecoveryFinding.QUARANTINE_REVERIFY_REQUIRED,
            audit.review(empty.copy(quarantine = CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT)))
        for (unknown in listOf(
            empty.copy(journal = CoreQaRecoveryJournal.UnreadableOrConflicting),
            empty.copy(activation = null),
            empty.copy(quarantine = CoreQaQuarantinePresence.UNSAFE_ENTRY),
            empty.copy(installed = CoreQaInstalledObservation.INVALID_OR_UNREADABLE),
        )) {
            assertEquals(CoreQaInstallRecoveryFinding.DENY_UNREADABLE_OR_CONFLICTING, audit.review(unknown))
        }
        assertTrue(root.list()!!.isEmpty()) // review itself constructs no persistence
    }

    @Test fun existingJournalRoundTripAndCorruptionCannotBecomeAbsence() {
        val audit = audit()
        val journalRoot = File(root, "synthetic-journal")
        val store = ModelInstallJournalStore(journalRoot) { 10L }
        val initial = store.write(record())
        // Use a new store instance to read the existing metadata snapshot.
        val reopened = ModelInstallJournalStore(journalRoot)
        val restored = requireNotNull(reopened.read(initial.operationId))
        assertEquals(initial, restored)
        assertEquals(CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW, audit.review(withRecord(restored)))
        val durableFile = File(journalRoot, initial.operationId + ".properties")
        val prior = durableFile.readBytes()
        assertEquals(CoreQaInstallRecoveryFinding.PROMOTED_UNCONFIRMED_REVIEW,
            audit.review(withRecord(restored).copy(installed = CoreQaInstalledObservation.VERIFIED_UNCONFIRMED)))
        assertArrayEquals(prior, durableFile.readBytes())
        durableFile.writeText("invalid=synthetic journal\n")
        assertThrows(IllegalArgumentException::class.java) { reopened.read(initial.operationId) }
        // Existing broad enumeration omits corrupt records; it is NOT a safe absence check.
        assertTrue(reopened.readAll().isEmpty())
        assertEquals(CoreQaInstallRecoveryFinding.DENY_UNREADABLE_OR_CONFLICTING,
            audit.review(empty.copy(journal = CoreQaRecoveryJournal.UnreadableOrConflicting)))
        assertEquals("invalid=synthetic journal\n", durableFile.readText())
    }

    @Test fun forgedDescriptorAndLegacyBackgroundProtocolFailClosed() {
        val audit = audit()
        val original = record()
        val exact = original.snapshot
        val mutated = listOf(
            exact.copy(manifestDigest = "0".repeat(64)),
            exact.copy(manifestDigest = CoreQaPolicy.MANIFEST_SHA256),
            exact.copy(descriptor = exact.descriptor.copy(displayName = "forged name")),
            exact.copy(descriptor = exact.descriptor.copy(downloadUrl = "https://example.invalid/forged")),
            exact.copy(descriptor = exact.descriptor.copy(revision = 2L)),
            exact.copy(descriptor = exact.descriptor.copy(packageSha256 = "1".repeat(64))),
        )
        for (bad in mutated) {
            assertEquals(CoreQaInstallRecoveryFinding.DENY_SCOPE_OR_DESCRIPTOR,
                audit.review(withRecord(original.copy(snapshot = bad))))
        }
        for (bad in listOf(
            original.copy(origin = ModelInstallOrigin.AUTO_SMALL),
            original.copy(executorKind = ModelInstallExecutorKind.UIDT),
            original.copy(executorKind = ModelInstallExecutorKind.WORK_MANAGER_DOWNLOAD),
            original.copy(executorKind = ModelInstallExecutorKind.WORK_MANAGER_FINALIZE),
            original.copy(downloadedBytes = 1L),
            original.copy(totalBytes = null),
            original.copy(phase = ModelInstallPhase.DOWNLOAD),
            original.copy(phase = ModelInstallPhase.EXTRACT),
        )) {
            assertEquals(CoreQaInstallRecoveryFinding.DENY_NONLOCAL_OR_BACKGROUND_PROTOCOL,
                audit.review(withRecord(bad)))
        }
    }

    @Test fun allExistingJournalPhasesRemainReviewOnlyAfterRestart() {
        val audit = audit()
        val base = record()
        val expected = mapOf(
            ModelInstallPhase.REQUESTED to CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW,
            ModelInstallPhase.VERIFY to CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW,
            ModelInstallPhase.FILE_VERIFY to CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW,
            ModelInstallPhase.INTERRUPTED to CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW,
            ModelInstallPhase.DOWNLOAD to CoreQaInstallRecoveryFinding.DENY_NONLOCAL_OR_BACKGROUND_PROTOCOL,
            ModelInstallPhase.EXTRACT to CoreQaInstallRecoveryFinding.DENY_NONLOCAL_OR_BACKGROUND_PROTOCOL,
            ModelInstallPhase.RUNTIME_VALIDATE to CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            ModelInstallPhase.ATOMIC_ACTIVATE to CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            ModelInstallPhase.READY to CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            ModelInstallPhase.FAILED_RUNTIME to CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            ModelInstallPhase.CANCELLED to CoreQaInstallRecoveryFinding.CANCELLED_OR_FAILED_REVIEW,
            ModelInstallPhase.FAILED_INTEGRITY to CoreQaInstallRecoveryFinding.CANCELLED_OR_FAILED_REVIEW,
            ModelInstallPhase.FAILED_CONFIGURATION to CoreQaInstallRecoveryFinding.CANCELLED_OR_FAILED_REVIEW,
            ModelInstallPhase.FAILED_RECOVERABLE to CoreQaInstallRecoveryFinding.CANCELLED_OR_FAILED_REVIEW,
        )
        assertEquals(ModelInstallPhase.entries.toSet(), expected.keys)
        for ((phase, finding) in expected) {
            assertEquals(phase.name, finding, audit.review(withRecord(base.copy(phase = phase))))
        }
        assertEquals(CoreQaInstallRecoveryFinding.CANCELLED_OR_FAILED_REVIEW,
            audit.review(withRecord(base.copy(cancelRequested = true))))
        assertEquals(CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW,
            audit.review(withRecord(base.copy(requiresUserResume = true))))
        assertEquals(CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            audit.review(withRecord(base.copy(phase = ModelInstallPhase.READY, cancelRequested = true))))
    }

    @Test fun promotedCandidateAndAllActivationWindowsCannotAuthorizeRuntime() {
        val audit = audit()
        val promoted = empty.copy(installed = CoreQaInstalledObservation.VERIFIED_UNCONFIRMED)
        assertEquals(CoreQaInstallRecoveryFinding.PROMOTED_UNCONFIRMED_REVIEW, audit.review(promoted))
        assertEquals(CoreQaInstallRecoveryFinding.PROMOTED_UNCONFIRMED_REVIEW,
            audit.review(promoted.copy(journal = CoreQaRecoveryJournal.Recorded(record().copy(phase = ModelInstallPhase.FILE_VERIFY)))))
        val version = CoreQaPolicy.GEMMA_REVISION
        for (state in listOf(
            ModelActivationState(version, 1L, null, null),
            ModelActivationState(version, null, null, null),
            ModelActivationState(null, 1L, null, null),
            ModelActivationState(null, null, "historical", 1L),
            ModelActivationState(null, null, null, 1L),
        )) {
            assertEquals(CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
                audit.review(promoted.copy(activation = state)))
        }
        assertEquals(CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            audit.review(empty.copy(installed = CoreQaInstalledObservation.VERIFIED_CONFIRMED)))
        assertEquals(CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            audit.review(promoted.copy(journal = CoreQaRecoveryJournal.Recorded(record().copy(phase = ModelInstallPhase.READY)))))
    }

    @Test fun actualStorageSyntheticFixtureSeparatesPromotionMarkerPointerAndIntegrity() {
        val audit = audit()
        val bytes = byteArrayOf(12, 23, 34, 45)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        // Deliberately non-pinned model identity and tiny bytes; use the EXISTING
        // storage implementation exclusively inside a temporary host fixture.
        val synthetic = snapshot().descriptor.copy(
            modelId = "coreqa-host-synthetic", version = "fixture-v1", revision = 1L,
            displayName = "Synthetic host fixture",
            downloadUrl = "https://example.invalid/fixture.bin", mirrors = emptyList(),
            sourceUrl = "https://example.invalid/source",
            downloadSizeBytes = bytes.size.toLong(), installedSizeBytes = bytes.size.toLong(),
            packageSha256 = digest,
            files = listOf(ModelFileDescriptor(relativePath = "fixture.bin",
                sizeBytes = bytes.size.toLong(), sha256 = digest, packagePath = "fixture.bin")),
        )
        val storage = ModelStorage(File(root, "synthetic-storage"))
        val staging = storage.createStagingDirectory(synthetic)
        File(staging, "fixture.bin").writeBytes(bytes)
        val promoted = storage.promoteVerifiedStaging(synthetic, staging, "d".repeat(64))
        assertFalse(promoted.confirmedGood)
        assertNull(storage.activeDirectory(synthetic.modelId))
        assertFalse(requireNotNull(storage.installedVersion(synthetic)).confirmedGood)
        storage.confirmGood(synthetic) // synthetic marker/state only, never a runtime call
        assertNotNull(storage.activeDirectory(synthetic.modelId))
        storage.clearActivation(synthetic.modelId)
        assertNull(storage.activeDirectory(synthetic.modelId))
        assertTrue(requireNotNull(storage.installedVersion(synthetic)).confirmedGood)
        // Demonstrate the actual two-file state mismatch (marker retained, pointer cleared).
        assertEquals(CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
            audit.review(empty.copy(installed = CoreQaInstalledObservation.VERIFIED_CONFIRMED)))
        storage.confirmGood(synthetic)
        File(promoted.directory, "fixture.bin").writeBytes(bytes.copyOf().also { it[0] = 99 })
        // activeDirectory alone does not rehash the bytes; installedVersion does.
        assertNotNull(storage.activeDirectory(synthetic.modelId))
        assertNull(storage.installedVersion(synthetic))
        assertEquals(CoreQaInstallRecoveryFinding.DENY_UNREADABLE_OR_CONFLICTING,
            audit.review(empty.copy(installed = CoreQaInstalledObservation.INVALID_OR_UNREADABLE)))
        println("COREQA_INSTALL_RECOVERY_HOST actualPinnedMetadata=true syntheticStorageOnly=true journalCorruptionDenied=true realActivation=false nativeExecution=false")
    }
}
