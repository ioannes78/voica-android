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
class CoreQaStagingPromotionTest {
    private val root = Files.createTempDirectory("coreqa-r17-host").toFile().canonicalFile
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
            displayName = "R17 host promotion", downloadUrl = "https://example.invalid/fixture.bin",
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

    @Test fun syntheticAtomicPromotionRetainsSourceAndDoesNotActivate() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        val raw = recordFile.readBytes()
        val plan = scoped.inspectPromotion(f.record)
        assertEquals(f.bytes.size.toLong(), plan.bytes)
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, false) }
        assertArrayEquals(f.bytes, data(f).readBytes())
        val receipt = scoped.promoteSyntheticStaging(f.record, plan, true)
        assertEquals(plan.bytes, receipt.bytes)
        assertFalse(target(f).exists())
        assertArrayEquals(f.bytes, File(installed(f), "fixture.bin").readBytes())
        assertArrayEquals(f.bytes, quarantine.readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
        assertFalse(File(installed(f), ".confirmed-good").exists())
        assertTrue(File(models, "state").list()!!.isEmpty())
        val preflight = journal(f.expected).inspectPromotionPreflight(f.record)
        assertFalse(preflight.activationAllowed)
        assertEquals(receipt.sha256, preflight.sha256)
        assertEquals(CoreQaStorageLayout.PROMOTED_UNCONFIRMED, scoped.inspectStorageReview().storage.layout)
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, true) }
        println("COREQA_STAGING_PROMOTION_HOST syntheticOnly=true atomicMove=true sourceRetained=true journalRetained=true unconfirmed=true activationAllowed=false realPromotion=false")
    }

    @Test fun stalePartialTamperedAndCancelledStageDenied() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        val plan = scoped.inspectPromotion(f.record)
        assertThrows(IllegalStateException::class.java) {
            scoped.promoteSyntheticStaging(f.record.copy(updatedAtMs = f.record.updatedAtMs + 1), plan, true)
        }
        data(f).writeBytes(f.bytes.copyOf(2))
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, true) }
        data(f).writeBytes(byteArrayOf(1, 2, 3, 4))
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, true) }
        data(f).writeBytes(f.bytes)
        val terminal = cancel(f)
        assertThrows(IllegalStateException::class.java) { scoped.inspectPromotion(terminal) }
        assertFalse(installed(f).exists())
        assertArrayEquals(f.bytes, data(f).readBytes())
    }

    @Test fun missingSourceAndExistingDestinationDenyWithoutOverwrite() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        val plan = scoped.inspectPromotion(f.record)
        assertTrue(quarantine.delete())
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, true) }
        quarantine.writeBytes(f.bytes)
        assertTrue(installed(f).mkdirs())
        val unknown = File(installed(f), "unknown").apply { writeText("preserve") }
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, true) }
        assertEquals("preserve", unknown.readText())
        assertArrayEquals(f.bytes, data(f).readBytes())
    }

    @Test fun cancellationBeforeMovePreservesStageAndAllowsFreshReview() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        val plan = scoped.inspectPromotion(f.record)
        val raw = recordFile.readBytes()
        assertThrows(CancellationException::class.java) {
            scoped.promoteSyntheticStaging(f.record, plan, true) {
                if (installed(f).parentFile!!.exists()) throw CancellationException("before move")
            }
        }
        assertFalse(installed(f).exists())
        assertArrayEquals(f.bytes, data(f).readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
        val fresh = scoped.inspectPromotion(f.record)
        scoped.promoteSyntheticStaging(f.record, fresh, true)
        assertFalse(scoped.inspectPromotionPreflight(f.record).activationAllowed)
    }

    @Test fun cancellationAfterMovePreservesUnconfirmedDataAndNeverReplays() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        val plan = scoped.inspectPromotion(f.record)
        val raw = recordFile.readBytes()
        assertThrows(CancellationException::class.java) {
            scoped.promoteSyntheticStaging(f.record, plan, true) {
                if (installed(f).exists()) throw CancellationException("after move")
            }
        }
        assertFalse(target(f).exists())
        assertArrayEquals(f.bytes, File(installed(f), "fixture.bin").readBytes())
        assertArrayEquals(raw, recordFile.readBytes())
        assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(f.record, plan, true) }
        assertFalse(journal(f.expected).inspectPromotionPreflight(f.record).activationAllowed)
    }

    @Test fun postPromotionIntegrityOrUnexpectedMarkerDeniesPreflight() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        scoped.promoteSyntheticStaging(f.record, scoped.inspectPromotion(f.record), true)
        val payload = File(installed(f), "fixture.bin")
        payload.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertThrows(IllegalStateException::class.java) { scoped.inspectPromotionPreflight(f.record) }
        payload.writeBytes(f.bytes)
        val marker = File(installed(f), ".confirmed-good")
        marker.writeText("confirmed=${f.expected.descriptor.modelId}:${f.expected.descriptor.revision}:${f.expected.descriptor.version}\n")
        assertThrows(IllegalStateException::class.java) { scoped.inspectPromotionPreflight(f.record) }
        assertTrue(marker.isFile)
        assertArrayEquals(f.bytes, quarantine.readBytes())
    }

    @Test fun retriedIntentCanPromoteButOriginalCannot() {
        val f = fixture()
        copy(f)
        val scoped = journal(f.expected)
        val terminal = cancel(f)
        scoped.releaseSyntheticStaging(terminal, scoped.inspectStagingRollback(terminal), true)
        val raw = recordFile.readBytes()
        val retry = scoped.beginSyntheticRetry(terminal, true)
        scoped.copySyntheticRetry(retry)
        assertThrows(IllegalStateException::class.java) { scoped.inspectPromotion(terminal) }
        scoped.promoteSyntheticStaging(retry, scoped.inspectPromotion(retry), true)
        assertFalse(scoped.inspectPromotionPreflight(retry).activationAllowed)
        assertArrayEquals(raw, recordFile.readBytes())
    }

    @Test fun exactPinNeverAdmittedToSyntheticPromotion() {
        assertTrue(quarantine.parentFile!!.mkdir())
        quarantine.writeBytes(byteArrayOf(1, 2, 3, 4))
        val scoped = CoreQaScopedInstallJournal.fromPinnedManifest(CoreQaPolicy.PACKAGE, root, manifest().inputStream())
        val prior = scoped.beginIntent()
        val raw = recordFile.readBytes()
        val expected = pinned().descriptor.files.single()
        val fake = CoreQaPromotionPlan(prior.operationId, expected.sizeBytes, expected.sha256)
        assertThrows(IllegalStateException::class.java) { scoped.inspectPromotion(prior) }
        val denied = assertThrows(IllegalStateException::class.java) { scoped.promoteSyntheticStaging(prior, fake, true) }
        assertTrue(denied.message.orEmpty().contains("real promotion not admitted"))
        assertArrayEquals(raw, recordFile.readBytes())
        assertFalse(models.exists())
    }
}
