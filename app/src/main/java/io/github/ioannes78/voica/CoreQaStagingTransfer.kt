package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelDescriptorSnapshotCodec
import io.github.ioannes78.voica.model.ModelPackageFormat
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest

/** Ephemeral data-only copy receipt; never a durable installation or readiness token. */
internal data class CoreQaStagingCopyReceipt(val bytes: Long, val sha256: String)

/** Additional free-space requirement; does not reserve space or grant execution. */
internal data class CoreQaStagingBudget(val copyBytes: Long, val reserveBytes: Long, val requiredFreeBytes: Long)

/**
 * CQ6-R13 data-only staging copy using the existing ModelStorage layout.
 * Must be called while the R8/R10 cooperative private lease is held. No current
 * Android/startup/foreground/worker caller. The scoped wrapper uses only the
 * exact pin, and host tests exercise distinct tiny synthetic identity/data.
 *
 * A fresh REQUESTED intent remains REQUESTED even after success. A completed
 * copy is still untrusted staging in R11; no promotion, confirmation, pointer,
 * resume, cleanup or rollback is implemented here. Once a root is created,
 * any failure leaves all bytes for explicit review, including partial copies.
 */
internal class CoreQaStagingTransfer(
    private val expected: ModelDescriptorSnapshot,
    private val usableSpaceBytes: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
    private val descriptor = expected.descriptor
    private val file = descriptor.files.single()
    private val safeSegment = Regex("[A-Za-z0-9._-]+")
    private val length = file.sizeBytes
    private val digest = requireNotNull(file.sha256)

    init {
        require(descriptor.packageFormat == ModelPackageFormat.SINGLE_FILE)
        require(listOf(descriptor.modelId, descriptor.version, file.relativePath).all {
            it.matches(safeSegment) && it !in setOf(".", "..", DESCRIPTOR, ".confirmed-good")
        })
        require(descriptor.revision > 0L && length > 0L &&
            descriptor.downloadSizeBytes == length && descriptor.installedSizeBytes == length &&
            digest.matches(Regex("[0-9a-f]{64}")) && descriptor.packageSha256 == digest)
    }

    /** Pinned review is read-only; the current gate has no real copy entrance. */
    fun inspectBudgetLocked(
        base: Path,
        prior: ModelInstallJournalRecord,
        evidence: CoreQaInstallRecoveryEvidence,
        integrity: CoreQaQuarantineIntegrity,
        checkCancelled: () -> Unit = {},
    ): CoreQaStagingBudget = prepare(base, prior, evidence, integrity, checkCancelled).budget

    private data class Prepared(val source: Path, val metadata: ByteArray, val budget: CoreQaStagingBudget, val reuseEmptyLayout: Boolean)

    private fun prepare(
        base: Path, prior: ModelInstallJournalRecord,
        evidence: CoreQaInstallRecoveryEvidence, integrity: CoreQaQuarantineIntegrity,
        checkCancelled: () -> Unit,
    ): Prepared {
        checkCancelled()
        check(CoreQaPolicy.isCoreQa(evidence.applicationId) && evidence.journal == CoreQaRecoveryJournal.Recorded(prior) &&
            prior.phase == ModelInstallPhase.REQUESTED &&
            evidence.quarantine == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT &&
            integrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY &&
            evidence.installed == CoreQaInstalledObservation.ABSENT &&
            evidence.activation == ModelActivationState(null, null, null, null)) {
            "CoreQA staging intent or quarantine not ready for data-only review"
        }
        val storage = CoreQaStorageReader(expected).inspect(base, checkCancelled)
        val reuse = prior.operationId == CoreQaScopedInstallJournal.RETRY_OPERATION_ID
        check((if (reuse) storage.layout == CoreQaStorageLayout.EMPTY_LAYOUT && coreQaExactlyEmptyModelLayout(base)
            else storage.layout == CoreQaStorageLayout.ABSENT) &&
            reviewCoreQaPreservation(expected, evidence, integrity, storage).preservation ==
                CoreQaPreservationFinding.NO_INSTALLED_DATA_OBSERVED) {
            "CoreQA staging scope not clean"
        }
        check(Files.isDirectory(base, NOFOLLOW_LINKS) && base.toRealPath() == base)
        val quarantine = base.resolve("coreqa-model-quarantine")
        val source = quarantine.resolve("candidate.quarantine")
        check(Files.isDirectory(quarantine, NOFOLLOW_LINKS) && quarantine.toRealPath() == quarantine)
        check(Files.isRegularFile(source, NOFOLLOW_LINKS) && Files.size(source) == length)

        val metadata = ByteArrayOutputStream().apply {
            ModelDescriptorSnapshotCodec.encode(expected).store(this, "CoreQA data-only staging snapshot")
        }.toByteArray()
        check(metadata.size in 1..METADATA_BOUND)
        val reserve = Math.addExact(maxOf(MIN_RESERVE, length / 10L), METADATA_BOUND.toLong())
        ensureSpace(base, length, reserve) // before creating ANY model directory
        checkCancelled()
        return Prepared(source, metadata, CoreQaStagingBudget(length, reserve, Math.addExact(length, reserve)), reuse)
    }

    /**
     * Host fixture copy only. No actual pin can reach the mutation path under
     * the current closed gate, even via direct internal use.
     */
    fun copyLocked(
        base: Path,
        prior: ModelInstallJournalRecord,
        evidence: CoreQaInstallRecoveryEvidence,
        integrity: CoreQaQuarantineIntegrity,
        checkCancelled: () -> Unit = {},
        onCopied: (Long) -> Unit = {},
    ): CoreQaStagingCopyReceipt {
        check(descriptor.modelId.startsWith("coreqa-host-r13-") && length <= 4L * 1024 * 1024 &&
            digest != CoreQaPolicy.GEMMA_SHA256) { "CoreQA real staging is not admitted" }
        val (source, metadata, budget, reuse) = prepare(base, prior, evidence, integrity, checkCancelled)
        val reserve = budget.reserveBytes
        checkCancelled()

        // Existing ModelStorage tree, but strictly CREATE_NEW directories. Do
        // not invoke createStagingDirectory(), which can recursively delete.
        val staging = if (reuse) {
            check(coreQaExactlyEmptyModelLayout(base))
            base.resolve("models").resolve(".staging")
        } else {
            val root = createDirectory(base, "models")
            val fresh = createDirectory(root, ".staging")
            createDirectory(root, "installed")
            createDirectory(root, "state")
            fresh
        }
        val target = createDirectory(staging, "${descriptor.modelId}-${descriptor.revision}-${descriptor.version}")
        val data = target.resolve(file.relativePath)
        ensureSpace(target, length, reserve)
        val copiedDigest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        var nextCheck = SPACE_INTERVAL
        Files.newInputStream(source, READ, NOFOLLOW_LINKS).use { input ->
            FileChannel.open(data, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { out ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (copied < length) {
                    checkCancelled()
                    val wanted = minOf(buffer.size.toLong(), length - copied).toInt()
                    val count = input.read(buffer, 0, wanted)
                    check(count in 1..wanted) { "CoreQA source changed or truncated" }
                    val pending = ByteBuffer.wrap(buffer, 0, count)
                    while (pending.hasRemaining()) {
                        checkCancelled()
                        check(out.write(pending) > 0)
                    }
                    copiedDigest.update(buffer, 0, count)
                    copied += count.toLong()
                    if (copied >= nextCheck) {
                        ensureSpace(target, length - copied, reserve)
                        nextCheck = Math.addExact(copied, SPACE_INTERVAL)
                    }
                    onCopied(copied)
                }
                checkCancelled()
                check(input.read() == -1 && hex(copiedDigest.digest()) == digest) {
                    "CoreQA quarantine changed during copy"
                }
                ensureSpace(target, 0L, reserve)
                out.force(true)
            }
        }
        // Independent persisted readback before descriptor metadata is written.
        verify(data, checkCancelled)
        checkCancelled()
        FileChannel.open(target.resolve(DESCRIPTOR), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
            val pending = ByteBuffer.wrap(metadata)
            while (pending.hasRemaining()) {
                checkCancelled()
                check(channel.write(pending) > 0)
            }
            channel.force(true)
        }
        forceDirectory(target)
        checkCancelled()
        check(CoreQaStorageReader(expected).inspect(base, checkCancelled).layout == CoreQaStorageLayout.STAGING_UNTRUSTED)
        return CoreQaStagingCopyReceipt(copied, digest)
    }

    private fun createDirectory(parent: Path, name: String): Path {
        check(Files.isDirectory(parent, NOFOLLOW_LINKS) && parent.toRealPath() == parent)
        val child = Files.createDirectory(parent.resolve(name))
        forceDirectory(parent)
        return child
    }

    private fun forceDirectory(directory: Path) {
        FileChannel.open(directory, READ, NOFOLLOW_LINKS).use { it.force(true) }
    }

    private fun ensureSpace(path: Path, remaining: Long, reserve: Long) {
        check(usableSpaceBytes(path) >= Math.addExact(remaining, reserve)) {
            "CoreQA insufficient staging space"
        }
    }

    private fun verify(path: Path, checkCancelled: () -> Unit) {
        check(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == length)
        val hashed = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            var read = 0L
            while (read < length) {
                checkCancelled()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), length - read).toInt())
                check(count > 0)
                hashed.update(buffer, 0, count)
                read += count.toLong()
            }
            checkCancelled()
            check(input.read() == -1 && hex(hashed.digest()) == digest) {
                "CoreQA staging persisted digest mismatch"
            }
        }
    }

    private companion object {
        const val DESCRIPTOR = ".voica-model-descriptor.properties"
        const val METADATA_BOUND = 128 * 1024
        const val BUFFER_BYTES = 1024 * 1024
        const val SPACE_INTERVAL = 16L * 1024 * 1024
        const val MIN_RESERVE = 128L * 1024 * 1024
        fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** No pre-existing model/version subdirectories, pointers or extra entries may be reused. */
internal fun coreQaExactlyEmptyModelLayout(base: Path): Boolean = try {
    val root = base.resolve("models")
    check(Files.isDirectory(root, NOFOLLOW_LINKS) && root.toRealPath() == root)
    val names = setOf(".staging", "installed", "state")
    Files.newDirectoryStream(root).use { entries ->
        val seen = mutableSetOf<String>()
        for (entry in entries) {
            check(entry.fileName.toString() in names && seen.add(entry.fileName.toString()))
        }
        check(seen == names)
    }
    names.all { name ->
        val dir = root.resolve(name)
        Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath() == dir &&
            Files.newDirectoryStream(dir).use { !it.iterator().hasNext() }
    }
} catch (_: Exception) { false }
