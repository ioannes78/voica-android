package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ

/** Reviewed data-only operation, not an installation or runtime authorization. */
internal data class CoreQaPromotionPlan(val operationId: String, val bytes: Long, val sha256: String)
internal data class CoreQaPromotionReceipt(val bytes: Long, val sha256: String)

/** Explicitly blocked activation, even when both persisted copies verify. */
internal data class CoreQaPromotionPreflight(
    val operationId: String, val bytes: Long, val sha256: String,
) {
    val activationAllowed: Boolean get() = false
}

/**
 * R17: exact existing layout, only a tiny distinct synthetic identity may move.
 * Callers hold the same private integrity lease throughout observation, move,
 * directory force and independent readback. No delete, confirmation marker,
 * active pointer, runtime handle, native execution or production caller.
 */
internal class CoreQaStagingPromotion(private val expected: ModelDescriptorSnapshot) {
    private val descriptor = expected.descriptor
    private val file = descriptor.files.single()
    init { CoreQaStagingTransfer(expected) }

    private fun checkIntent(prior: ModelInstallJournalRecord, review: CoreQaStorageConsistencyReview) {
        check(isCoreQaScopedRecord(expected, prior) && prior.phase == ModelInstallPhase.REQUESTED &&
            CoreQaPolicy.isCoreQa(review.evidence.applicationId) &&
            review.evidence.journal == CoreQaRecoveryJournal.Recorded(prior) &&
            review.evidence.quarantine == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT &&
            review.quarantineIntegrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY &&
            review.storage.activation == ModelActivationState(null, null, null, null)) {
            "CoreQA promotion intent or retained source invalid"
        }
    }

    fun inspectLocked(base: Path, prior: ModelInstallJournalRecord, report: CoreQaStagingRecoveryReview,
        checkCancelled: () -> Unit = {}): CoreQaPromotionPlan {
        checkCancelled()
        checkIntent(prior, report.consistency)
        check(report.detail == CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT &&
            report.consistency.storage.layout == CoreQaStorageLayout.STAGING_UNTRUSTED &&
            report.consistency.preservation == CoreQaPreservationFinding.PRESERVE_UNTRUSTED_STAGING)
        val reader = CoreQaStorageReader(expected)
        check(reader.inspectStagingDetail(base, checkCancelled) == CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT)
        val parent = installedParent(base)
        if (!Files.notExists(parent, NOFOLLOW_LINKS)) {
            checkCanonicalDirectory(parent)
            Files.newDirectoryStream(parent).use { check(!it.iterator().hasNext()) }
        }
        checkCancelled()
        return CoreQaPromotionPlan(prior.operationId, file.sizeBytes, file.sha256)
    }

    fun promoteSyntheticLocked(base: Path, prior: ModelInstallJournalRecord, report: CoreQaStagingRecoveryReview,
        reviewed: CoreQaPromotionPlan, confirmed: Boolean, checkCancelled: () -> Unit = {}): CoreQaPromotionReceipt {
        check(descriptor.modelId.startsWith("coreqa-host-r13-") &&
            file.sizeBytes in 1L..(4L * 1024 * 1024) && file.sha256 != CoreQaPolicy.GEMMA_SHA256) {
            "CoreQA real promotion not admitted"
        }
        check(confirmed)
        check(inspectLocked(base, prior, report, checkCancelled) == reviewed)
        val source = base.resolve("models").resolve(".staging")
            .resolve("${descriptor.modelId}-${descriptor.revision}-${descriptor.version}")
        val parent = installedParent(base)
        checkCanonicalDirectory(source)
        checkCanonicalDirectory(parent.parent)
        checkCancelled()
        if (Files.notExists(parent, NOFOLLOW_LINKS)) {
            Files.createDirectory(parent)
            forceDirectory(parent.parent)
        }
        checkCanonicalDirectory(parent)
        Files.newDirectoryStream(parent).use { check(!it.iterator().hasNext()) }
        val target = parent.resolve("${descriptor.revision}-${descriptor.version}")
        // No overwrite, no non-atomic fallback. The cooperative lease, not this
        // absence check alone, serializes all participating mutations.
        check(Files.notExists(target, NOFOLLOW_LINKS))
        checkCancelled()
        Files.move(source, target, ATOMIC_MOVE)
        forceDirectory(parent)
        forceDirectory(source.parent)
        checkCancelled()
        // A failure after the move never implies that it was rolled back.
        val observation = CoreQaStorageReader(expected).inspect(base, checkCancelled)
        check(observation.layout == CoreQaStorageLayout.PROMOTED_UNCONFIRMED &&
            observation.installed == CoreQaInstalledObservation.VERIFIED_UNCONFIRMED &&
            observation.activation == ModelActivationState(null, null, null, null) &&
            Files.notExists(source, NOFOLLOW_LINKS))
        return CoreQaPromotionReceipt(file.sizeBytes, file.sha256)
    }

    fun preflightLocked(base: Path, prior: ModelInstallJournalRecord, review: CoreQaStorageConsistencyReview,
        checkCancelled: () -> Unit = {}): CoreQaPromotionPreflight {
        checkCancelled()
        checkIntent(prior, review)
        check(review.storage.layout == CoreQaStorageLayout.PROMOTED_UNCONFIRMED &&
            review.preservation == CoreQaPreservationFinding.PRESERVE_BOTH_VERIFIED_COPIES)
        check(CoreQaStorageReader(expected).inspect(base, checkCancelled) == review.storage)
        checkCancelled()
        return CoreQaPromotionPreflight(prior.operationId, file.sizeBytes, file.sha256)
    }

    private fun installedParent(base: Path) = base.resolve("models").resolve("installed").resolve(descriptor.modelId)
    private fun checkCanonicalDirectory(path: Path) {
        check(Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path)
    }

    private fun forceDirectory(path: Path) {
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { it.force(true) }
    }
}
