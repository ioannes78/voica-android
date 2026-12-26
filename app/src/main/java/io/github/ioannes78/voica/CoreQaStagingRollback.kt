package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** Logical staged payload/metadata lengths only, not a promise of freed disk blocks. */
internal data class CoreQaStagingRollbackPlan(
    val detail: CoreQaStagingDetail, val payloadBytes: Long, val snapshotBytes: Long,
)

internal data class CoreQaStagingRollbackReceipt(val removedPayloadBytes: Long, val removedSnapshotBytes: Long)

/**
 * CQ6-R15 scoped rollback. Only a cancelled, exact intent with a freshly
 * verified ORIGINAL quarantine and known staging may be reviewed. A partial
 * data file must be an exact prefix of that source. Existing installed/state
 * roots and the durable journal are never removed. No recursive deletion.
 * The mutation entry is restricted to the same distinct tiny host fixtures as
 * R13; the real pinned product has no delete permission or caller.
 * Caller must hold the common cooperative lease throughout.
 */
internal class CoreQaStagingRollback(private val expected: ModelDescriptorSnapshot) {
    private val descriptor = expected.descriptor
    private val file = descriptor.files.single()
    init { CoreQaStagingTransfer(expected) } // same bounded single-file/path contract

    fun inspectLocked(
        base: Path, prior: ModelInstallJournalRecord, report: CoreQaStagingRecoveryReview,
        checkCancelled: () -> Unit = {},
    ): CoreQaStagingRollbackPlan {
        checkCancelled()
        val consistency = report.consistency
        check(prior.snapshot == expected && prior.phase == ModelInstallPhase.CANCELLED &&
            prior.cancelRequested && !prior.requiresUserResume &&
            consistency.evidence.journal == CoreQaRecoveryJournal.Recorded(prior) &&
            consistency.quarantineIntegrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY &&
            consistency.evidence.quarantine == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT &&
            CoreQaPolicy.isCoreQa(consistency.evidence.applicationId)) {
            "CoreQA rollback requires exact cancelled intent and verified retained source"
        }
        val detail = report.detail
        if (detail == CoreQaStagingDetail.EMPTY_LAYOUT) {
            check(consistency.storage.layout == CoreQaStorageLayout.EMPTY_LAYOUT &&
                consistency.preservation == CoreQaPreservationFinding.NO_INSTALLED_DATA_OBSERVED)
            return CoreQaStagingRollbackPlan(detail, 0L, 0L)
        }
        check(consistency.storage.layout == CoreQaStorageLayout.STAGING_UNTRUSTED &&
            consistency.preservation == CoreQaPreservationFinding.PRESERVE_UNTRUSTED_STAGING &&
            detail in setOf(CoreQaStagingDetail.EMPTY_STAGING, CoreQaStagingDetail.PARTIAL_DATA,
                CoreQaStagingDetail.FULL_DATA_NO_SNAPSHOT, CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT)) {
            "CoreQA rollback scope ambiguous"
        }
        val reader = CoreQaStorageReader(expected)
        check(reader.inspectStagingDetail(base, checkCancelled) == detail)
        val target = stage(base)
        val data = target.resolve(file.relativePath)
        val snapshot = target.resolve(SNAPSHOT)
        val payloadBytes = if (Files.notExists(data, NOFOLLOW_LINKS)) 0L else {
            check(Files.isRegularFile(data, NOFOLLOW_LINKS))
            Files.size(data).also { length ->
                check(length in 0L..file.sizeBytes)
                verifyPrefix(base, data, length, checkCancelled)
            }
        }
        val snapshotBytes = if (Files.notExists(snapshot, NOFOLLOW_LINKS)) 0L else {
            check(Files.isRegularFile(snapshot, NOFOLLOW_LINKS))
            Files.size(snapshot).also { check(it in 1L..128L * 1024) }
        }
        checkCancelled()
        return CoreQaStagingRollbackPlan(detail, payloadBytes, snapshotBytes)
    }

    fun releaseSyntheticLocked(
        base: Path, prior: ModelInstallJournalRecord, report: CoreQaStagingRecoveryReview,
        reviewed: CoreQaStagingRollbackPlan, confirmed: Boolean, checkCancelled: () -> Unit = {},
    ): CoreQaStagingRollbackReceipt {
        check(descriptor.modelId.startsWith("coreqa-host-r13-") &&
            file.sizeBytes in 1L..(4L * 1024 * 1024) && file.sha256 != CoreQaPolicy.GEMMA_SHA256) {
            "CoreQA real staging rollback not admitted"
        }
        check(confirmed) { "CoreQA rollback confirmation required" }
        val current = inspectLocked(base, prior, report, checkCancelled)
        check(current == reviewed) { "CoreQA rollback plan stale; review again" }
        if (current.detail == CoreQaStagingDetail.EMPTY_LAYOUT) return CoreQaStagingRollbackReceipt(0L, 0L)

        val target = stage(base)
        val snapshot = target.resolve(SNAPSHOT)
        val data = target.resolve(file.relativePath)
        // Descriptor first: a stopped rollback then leaves a recognized full
        // file without snapshot, never snapshot-only or a fictitious success.
        checkCancelled()
        if (current.snapshotBytes > 0L) {
            check(Files.isRegularFile(snapshot, NOFOLLOW_LINKS) && Files.size(snapshot) == current.snapshotBytes)
            Files.delete(snapshot)
            forceDirectory(target)
        }
        checkCancelled()
        if (current.detail != CoreQaStagingDetail.EMPTY_STAGING) {
            check(Files.isRegularFile(data, NOFOLLOW_LINKS) && Files.size(data) == current.payloadBytes)
            Files.delete(data)
            forceDirectory(target)
        }
        checkCancelled()
        Files.newDirectoryStream(target).use { check(!it.iterator().hasNext()) }
        Files.delete(target) // only this empty, exact stage; leave model root and journal
        forceDirectory(target.parent)
        check(CoreQaStorageReader(expected).inspect(base, checkCancelled).layout == CoreQaStorageLayout.EMPTY_LAYOUT)
        return CoreQaStagingRollbackReceipt(current.payloadBytes, current.snapshotBytes)
    }

    private fun stage(base: Path): Path {
        val dir = base.resolve("models").resolve(".staging")
            .resolve("${descriptor.modelId}-${descriptor.revision}-${descriptor.version}")
        check(Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath() == dir)
        return dir
    }

    /** Bounded prefix comparison, including partial writes; unknown bytes are never discarded. */
    private fun verifyPrefix(base: Path, data: Path, length: Long, checkCancelled: () -> Unit) {
        val quarantine = base.resolve("coreqa-model-quarantine")
        check(Files.isDirectory(quarantine, NOFOLLOW_LINKS) && quarantine.toRealPath() == quarantine)
        val source = quarantine.resolve("candidate.quarantine")
        check(Files.isRegularFile(source, NOFOLLOW_LINKS) && Files.size(source) == file.sizeBytes)
        Files.newInputStream(source, READ, NOFOLLOW_LINKS).use { original ->
            Files.newInputStream(data, READ, NOFOLLOW_LINKS).use { staged ->
                val a = ByteArray(64 * 1024)
                val b = ByteArray(a.size)
                var remaining = length
                while (remaining > 0L) {
                    checkCancelled()
                    val count = minOf(remaining, a.size.toLong()).toInt()
                    readExact(original, a, count)
                    readExact(staged, b, count)
                    for (i in 0 until count) check(a[i] == b[i]) { "CoreQA staged bytes not source prefix" }
                    remaining -= count.toLong()
                }
                checkCancelled()
                check(staged.read() == -1)
            }
        }
    }

    private fun readExact(input: InputStream, bytes: ByteArray, count: Int) {
        var offset = 0
        while (offset < count) {
            val read = input.read(bytes, offset, count - offset)
            check(read > 0)
            offset += read
        }
    }

    private fun forceDirectory(dir: Path) {
        FileChannel.open(dir, READ, NOFOLLOW_LINKS).use { it.force(true) }
    }

    private companion object {
        const val SNAPSHOT = ".voica-model-descriptor.properties"
    }
}
