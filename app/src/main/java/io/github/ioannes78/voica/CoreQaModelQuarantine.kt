package io.github.ioannes78.voica

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.OpenOption
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** A disk entry is never treated as a verified or installed model on inspection/restart. */
internal enum class CoreQaQuarantinePresence {
    ABSENT,
    UNTRUSTED_BYTES_PRESENT,
    UNSAFE_ENTRY,
}

/** Evidence of one completed data-only transaction, not a handle or execution capability. */
internal data class CoreQaQuarantineReceipt(val bytes: Long, val sha256: String)

/** Readback evidence under the current lease; never a durable receipt or activation. */
internal enum class CoreQaQuarantineIntegrity { ABSENT, VERIFIED_DATA_ONLY, INVALID_OR_UNREADABLE }

/** Cooperative storage lock spanning coroutine/thread switches. No native permission. */
internal class CoreQaProductStorageLease internal constructor(
    internal val base: Path,
    internal val presence: CoreQaQuarantinePresence,
    private val release: () -> Unit,
) : AutoCloseable {
    private var completed = false
    private var uncertain = false

    @Synchronized
    override fun close() {
        if (completed) return
        check(!uncertain) { "CoreQA storage release was not confirmed" }
        try {
            release()
            completed = true
        } catch (failure: Throwable) {
            uncertain = true
            throw CoreQaProductStorageReleaseUnconfirmed(failure)
        }
    }
}

internal class CoreQaProductStorageReleaseUnconfirmed(cause: Throwable) :
    IllegalStateException("CoreQA storage release unconfirmed", cause)

/**
 * CoreQA data-only quarantine foundation. R7 has a compile-only foreground adapter.
 * The caller must eventually supply the exact package's private noBackupFilesDir
 * through the isolated product adapter; device execution still requires separate admission.
 * There is no ModelStorage, promotion, activation, or native validation.
 */
internal class CoreQaPinnedModelQuarantine(
    applicationId: String,
    privateNoBackupRoot: File,
    metadata: CoreQaPinnedGemmaMetadata,
    usableSpaceBytes: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
    init {
        require(CoreQaPolicy.isCoreQa(applicationId)) { "CoreQA package required" }
        require(
            metadata.modelId == STAGE17_GEMMA_4_E2B_CANDIDATE_ID &&
                metadata.revision == CoreQaPolicy.GEMMA_REVISION &&
                metadata.runtimeVersion == "0.18.0" &&
                metadata.fileName == "gemma-4-E2B-it.litertlm" &&
                metadata.bytes == CoreQaPolicy.GEMMA_BYTES &&
                metadata.sha256 == CoreQaPolicy.GEMMA_SHA256,
        ) { "CoreQA pinned model identity required" }
    }

    private val writer = CoreQaQuarantineWriter(
        privateNoBackupRoot,
        CoreQaPolicy.GEMMA_BYTES,
        CoreQaPolicy.GEMMA_SHA256,
        usableSpaceBytes,
    )

    fun inspect(): CoreQaQuarantinePresence = writer.inspect()

    /**
     * The caller must be off the Android main thread and provide cancellation.
     * Input opening is delayed until package, path, occupancy and space checks pass.
     */
    fun stage(
        openSource: () -> InputStream,
        checkCancelled: () -> Unit,
        onCopied: (Long, Long) -> Unit = { _, _ -> },
    ): CoreQaQuarantineReceipt = writer.stage(openSource, checkCancelled, onCopied)

    /** Explicit, data-only readback. Never call on startup; no stored verification/readiness state. */
    fun reverify(checkCancelled: () -> Unit, onChecked: (Long, Long) -> Unit = { _, _ -> }): CoreQaQuarantineReceipt =
        writer.reverify(checkCancelled, onChecked)

    /** Explicit discard only; no automatic startup recovery or deletion. */
    fun discard() = writer.discard()
}

/**
 * Data-only implementation with an injectable bounded identity for tiny host
 * fixtures. Product-facing use must go through CoreQaPinnedModelQuarantine.
 * All methods run off Android Main. The process monitor and stable private-file
 * advisory lock serialize cooperating writers; neither is a device-wide resource
 * lock or defense against a noncooperating same-UID writer. The Android adapter
 * requests cancellation/descriptor closure; device behavior needs separate evidence.
 */
internal class CoreQaQuarantineWriter(
    private val privateRoot: File,
    private val expectedBytes: Long,
    private val expectedSha256: String,
    private val usableSpaceBytes: (Path) -> Long = { Files.getFileStore(it).usableSpace },
) {
    init {
        require(expectedBytes > 0L)
        require(expectedSha256.matches(Regex("[0-9a-f]{64}")))
    }

    fun inspect(): CoreQaQuarantinePresence = synchronized(processLock) {
        if (transactionActive) return@synchronized CoreQaQuarantinePresence.UNSAFE_ENTRY
        try {
            val base = privateBase()
            val lock = base.resolve(LOCK_NAME)
            // Read-only legacy inspection: never create a lock, directory or file on inspection.
            // Presence is only advisory; all future writes/readback acquire the lock and recheck.
            if (!Files.exists(lock, NOFOLLOW_LINKS)) inspectLocked(base)
            else withFileLease(base, create = false) { inspectLocked(base) }
        } catch (_: Exception) {
            CoreQaQuarantinePresence.UNSAFE_ENTRY
        }
    }

    private fun inspectLocked(base: Path): CoreQaQuarantinePresence {
        val directory = quarantineDirectory(base, create = false) ?: return CoreQaQuarantinePresence.ABSENT
        // A directory with an unknown leaf (including an abandoned temp) is
        // not a clean quarantine, even if the expected candidate is absent.
        // Enumerate at most two entries; never delete or normalize them.
        val onlyScopedLeaf = Files.newDirectoryStream(directory).use { entries ->
            val iterator = entries.iterator()
            !iterator.hasNext() ||
                (iterator.next().fileName.toString() == ENTRY_NAME && !iterator.hasNext())
        }
        if (!onlyScopedLeaf) return CoreQaQuarantinePresence.UNSAFE_ENTRY
        val entry = directory.resolve(ENTRY_NAME)
        return when {
            Files.notExists(entry, NOFOLLOW_LINKS) -> CoreQaQuarantinePresence.ABSENT
            Files.isRegularFile(entry, NOFOLLOW_LINKS) -> CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT
            else -> CoreQaQuarantinePresence.UNSAFE_ENTRY
        }
    }

    fun stage(
        openSource: () -> InputStream,
        checkCancelled: () -> Unit,
        onCopied: (Long, Long) -> Unit = { _, _ -> },
    ): CoreQaQuarantineReceipt = transaction {
        checkCancelled()
        val base = privateBase()
        withFileLease(base, create = true) {
            checkCancelled()
            checkUnclaimedPinnedMutation(base)
            check(inspectLocked(base) == CoreQaQuarantinePresence.ABSENT) {
                "CoreQA quarantine not clean and empty"
            }
            stageLocked(base, openSource, checkCancelled, onCopied)
        }
    }

    /**
     * Only evidence of the bytes read under this operation, not installed state,
     * a durable receipt, lease/handle, or permission to load a native model.
     * On mismatch/cancel the existing bytes are retained for explicit discard.
     */
    fun reverify(
        checkCancelled: () -> Unit,
        onChecked: (Long, Long) -> Unit = { _, _ -> },
    ): CoreQaQuarantineReceipt = transaction {
        checkCancelled()
        val base = privateBase()
        withFileLease(base, create = true) {
            checkCancelled()
            check(inspectLocked(base) == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT) {
                "CoreQA quarantine missing or unsafe"
            }
            val directory = checkNotNull(quarantineDirectory(base, create = false)) { "CoreQA quarantine absent" }
            verifyEntry(directory.resolve(ENTRY_NAME), checkCancelled, onChecked)
        }
    }

    /**
     * R10 metadata-only host inspection/intent work uses the same cooperative
     * lease as quarantine mutation. No candidate handle or runtime authorization.
     * Explicit call may create the zero-byte lock, never the quarantine directory.
     */
    internal fun <T> withMetadataLease(block: (Path, CoreQaQuarantinePresence) -> T): T = transaction {
        val base = privateBase()
        withFileLease(base, create = true) { block(base, inspectLocked(base)) }
    }

    /** Explicit R11 host review; hold one lease throughout readback and metadata observations. */
    internal fun <T> withIntegrityReviewLease(
        checkCancelled: () -> Unit,
        block: (Path, CoreQaQuarantinePresence, CoreQaQuarantineIntegrity) -> T,
    ): T = transaction {
        checkCancelled()
        val base = privateBase()
        withFileLease(base, create = true) {
            val presence = inspectLocked(base)
            val integrity = when (presence) {
                CoreQaQuarantinePresence.ABSENT -> CoreQaQuarantineIntegrity.ABSENT
                CoreQaQuarantinePresence.UNSAFE_ENTRY -> CoreQaQuarantineIntegrity.INVALID_OR_UNREADABLE
                CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT -> try {
                    val directory = checkNotNull(quarantineDirectory(base, create = false))
                    verifyEntry(directory.resolve(ENTRY_NAME), checkCancelled)
                    CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    CoreQaQuarantineIntegrity.INVALID_OR_UNREADABLE
                }
            }
            checkCancelled()
            block(base, presence, integrity)
        }
    }

    /** Product data transaction uses the existing lease and exact retained leaf. */
    internal fun <T> withVerifiedLocalPackageLease(
        checkCancelled: () -> Unit,
        block: (Path, File) -> T,
    ): T = withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
        check(presence == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT &&
            integrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY)
        val directory = checkNotNull(quarantineDirectory(base, create = false))
        block(base, directory.resolve(ENTRY_NAME).toFile())
    }

    private fun <T> transaction(block: () -> T): T = synchronized(processLock) {
        check(!transactionActive) { "CoreQA quarantine transaction already active" }
        transactionActive = true
        try { block() } finally { transactionActive = false }
    }

    /**
     * Stable zero-byte lock leaf in the existing private root. Never unlink or
     * replace this file: a second process could otherwise lock a different inode.
     * No blocking OS lock wait, no truncating open, no fallback on unsupported FS.
     * An absent lock is allowed only for read-only legacy inspection.
     */
    private fun <T> withFileLease(base: Path, create: Boolean, block: () -> T): T =
        acquireQuarantineFileLease(base, create).use { block() }

    /**
     * The same process exclusion and same stable OS lock as all existing
     * quarantine operations. Unlike a synchronized block, this lease may
     * survive a thread switch. Explicit acquisition only, no native owner.
     */
    internal fun acquireProductModelStorageLease(checkCancelled: () -> Unit): CoreQaProductStorageLease =
        synchronized(processLock) {
            checkCancelled()
            check(!transactionActive) { "CoreQA quarantine transaction already active" }
            transactionActive = true
            var held: QuarantineFileLease? = null
            try {
                val base = privateBase()
                held = acquireQuarantineFileLease(base, create = true)
                val presence = inspectLocked(base)
                check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
                checkCancelled()
                val stable = checkNotNull(held)
                CoreQaProductStorageLease(base, presence) {
                    synchronized(processLock) {
                        // No reset if the OS release is uncertain.
                        stable.close()
                        transactionActive = false
                    }
                }
            } catch (failure: Throwable) {
                try {
                    held?.close()
                } catch (closeFailure: Throwable) {
                    throw CoreQaProductStorageReleaseUnconfirmed(closeFailure).also { it.addSuppressed(failure) }
                }
                if (failure is CoreQaProductStorageReleaseUnconfirmed) throw failure
                transactionActive = false
                throw failure
            }
        }

    private class QuarantineFileLease(
        private val channel: FileChannel,
        private val lock: FileLock,
    ) : AutoCloseable {
        override fun close() {
            channel.use { lock.close() }
        }
    }

    private fun acquireQuarantineFileLease(base: Path, create: Boolean): QuarantineFileLease {
        val lockPath = base.resolve(LOCK_NAME)
        if (Files.exists(lockPath, NOFOLLOW_LINKS)) {
            check(Files.isRegularFile(lockPath, NOFOLLOW_LINKS) &&
                Files.size(lockPath) == 0L) { "CoreQA unsafe quarantine lock" }
        } else {
            check(create) { "CoreQA quarantine lock absent" }
        }
        val options = if (create) arrayOf<OpenOption>(CREATE, WRITE, NOFOLLOW_LINKS)
            else arrayOf<OpenOption>(WRITE, NOFOLLOW_LINKS)
        val channel = FileChannel.open(lockPath, *options)
        try {
            check(Files.isRegularFile(lockPath, NOFOLLOW_LINKS) &&
                channel.size() == 0L) { "CoreQA unsafe quarantine lock" }
            val lock = try {
                channel.tryLock()
            } catch (busy: OverlappingFileLockException) {
                throw IllegalStateException("CoreQA quarantine lock busy", busy)
            }
            return QuarantineFileLease(channel, checkNotNull(lock) { "CoreQA quarantine lock busy" })
        } catch (failure: Throwable) {
            try {
                channel.close()
            } catch (closeFailure: Throwable) {
                throw CoreQaProductStorageReleaseUnconfirmed(closeFailure).also { it.addSuppressed(failure) }
            }
            throw failure
        }
    }

    private fun stageLocked(
        base: Path,
        openSource: () -> InputStream,
        checkCancelled: () -> Unit,
        onCopied: (Long, Long) -> Unit,
    ): CoreQaQuarantineReceipt {
        checkCancelled()
        val directory = checkNotNull(quarantineDirectory(base, create = true))
        val entry = directory.resolve(ENTRY_NAME)
        check(!Files.exists(entry, NOFOLLOW_LINKS)) { "CoreQA quarantine occupied; explicit discard required" }
        val reserve = maxOf(MIN_RESERVE_BYTES, expectedBytes / 10L)
        ensureSpace(directory, expectedBytes, reserve)
        checkCancelled()

        var created = false
        var completed = false
        var primaryFailure: Throwable? = null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            // Fixed leaf, atomic create-new, no externally selected name or overwrite.
            FileChannel.open(entry, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                created = true
                openSource().use { input ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var copied = 0L
                    var nextSpaceCheck = SPACE_CHECK_INTERVAL_BYTES
                    while (copied < expectedBytes) {
                        checkCancelled()
                        val wanted = minOf(buffer.size.toLong(), expectedBytes - copied).toInt()
                        val count = input.read(buffer, 0, wanted)
                        check(count in 1..wanted) { "CoreQA model stream truncated or invalid" }
                        checkCancelled()
                        val pending = ByteBuffer.wrap(buffer, 0, count)
                        while (pending.hasRemaining()) {
                            checkCancelled()
                            check(channel.write(pending) > 0) { "CoreQA quarantine write did not progress" }
                        }
                        digest.update(buffer, 0, count)
                        copied += count.toLong()
                        if (copied >= nextSpaceCheck) {
                            ensureSpace(directory, expectedBytes - copied, reserve)
                            nextSpaceCheck = copied + SPACE_CHECK_INTERVAL_BYTES
                        }
                        onCopied(copied, expectedBytes)
                    }
                    checkCancelled()
                    // Read at most one additional byte; never write beyond the pinned size.
                    check(input.read() == -1) { "CoreQA model stream exceeds pinned length" }
                }
                check(hex(digest.digest()) == expectedSha256) { "CoreQA source digest mismatch" }
                checkCancelled()
                ensureSpace(directory, 0L, reserve)
                channel.force(true)
            }
            val receipt = verifyEntry(entry, checkCancelled)
            completed = true
            // No readiness marker is written. A restart/inspect always reports untrusted bytes.
            receipt
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            if (created && !completed) {
                try {
                    Files.deleteIfExists(entry)
                } catch (cleanup: Exception) {
                    // The fixed entry remains occupied and cannot be trusted or reused.
                    val primary = primaryFailure
                    if (primary != null) primary.addSuppressed(cleanup) else throw cleanup
                }
            }
        }
    }

    private fun verifyEntry(
        entry: Path,
        checkCancelled: () -> Unit,
        onChecked: (Long, Long) -> Unit = { _, _ -> },
    ): CoreQaQuarantineReceipt {
        checkCancelled()
        check(Files.isRegularFile(entry, NOFOLLOW_LINKS)) { "CoreQA quarantine entry not a regular file" }
        check(Files.size(entry) == expectedBytes) { "CoreQA quarantine file size mismatch" }
        val persisted = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(entry, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            var checked = 0L
            while (checked < expectedBytes) {
                checkCancelled()
                val wanted = minOf(buffer.size.toLong(), expectedBytes - checked).toInt()
                val count = input.read(buffer, 0, wanted)
                check(count in 1..wanted) { "CoreQA quarantine readback truncated" }
                persisted.update(buffer, 0, count)
                checked += count.toLong()
                onChecked(checked, expectedBytes)
            }
            checkCancelled()
            check(input.read() == -1) { "CoreQA quarantine readback oversized" }
        }
        checkCancelled()
        check(hex(persisted.digest()) == expectedSha256) { "CoreQA quarantine readback digest mismatch" }
        return CoreQaQuarantineReceipt(expectedBytes, expectedSha256)
    }

    fun discard() = transaction {
        val base = privateBase()
        withFileLease(base, create = true) {
            checkUnclaimedPinnedMutation(base)
            when (inspectLocked(base)) {
                CoreQaQuarantinePresence.ABSENT -> Unit
                CoreQaQuarantinePresence.UNSAFE_ENTRY -> error("CoreQA quarantine unsafe entry")
                CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT -> {
                    val directory = checkNotNull(quarantineDirectory(base, create = false))
                    val entry = directory.resolve(ENTRY_NAME)
                    // Never follow links, remove arbitrary directories, or touch another storage root.
                    check(Files.isRegularFile(entry, NOFOLLOW_LINKS)) { "CoreQA quarantine unsafe entry" }
                    Files.delete(entry)
                }
            }
        }
    }

    /**
     * CQ6-R12: the exact pinned candidate is no longer owned solely by the
     * foreground quarantine once any install-state root exists. Check inside
     * the SAME lease as stage/discard and R10 journal mutations. Even empty,
     * terminal, unreadable, symlink or uncertain roots require manual review.
     * No phase is interpreted as permission to remove the only copy.
     *
     * The generic tiny-data writer remains available to historical host
     * fixtures with a distinct identity; it is not a product model adapter.
     * The pinned wrapper and scoped journal both use the exact pin.
     */
    private fun checkUnclaimedPinnedMutation(base: Path) {
        if (expectedBytes != CoreQaPolicy.GEMMA_BYTES || expectedSha256 != CoreQaPolicy.GEMMA_SHA256) return
        check(Files.notExists(base.resolve("model-install-journal"), NOFOLLOW_LINKS) &&
            Files.notExists(base.resolve("models"), NOFOLLOW_LINKS)) {
            "CoreQA install state exists or is unresolved; preserve quarantine"
        }
    }

    private fun privateBase(): Path {
        val base = privateRoot.toPath().toAbsolutePath().normalize()
        check(Files.isDirectory(base, NOFOLLOW_LINKS)) { "CoreQA private root unavailable" }
        return base.toRealPath()
    }

    private fun quarantineDirectory(base: Path, create: Boolean): Path? {
        check(Files.isDirectory(base, NOFOLLOW_LINKS) && base.toRealPath() == base) { "CoreQA private root changed" }
        val directory = base.resolve(DIRECTORY_NAME)
        if (Files.notExists(directory, NOFOLLOW_LINKS)) {
            if (!create) return null
            Files.createDirectory(directory)
        }
        check(Files.isDirectory(directory, NOFOLLOW_LINKS) &&
            directory.toRealPath() == directory) { "CoreQA quarantine root is unsafe" }
        return directory
    }

    private fun ensureSpace(directory: Path, remaining: Long, reserve: Long) {
        val required = Math.addExact(remaining, reserve)
        check(usableSpaceBytes(directory) >= required) { "CoreQA quarantine insufficient free space" }
    }

    private companion object {
        val processLock = Any()
        var transactionActive = false
        const val DIRECTORY_NAME = "coreqa-model-quarantine"
        const val ENTRY_NAME = "candidate.quarantine"
        const val LOCK_NAME = "coreqa-quarantine.lock"
        const val BUFFER_BYTES = 1024 * 1024
        const val SPACE_CHECK_INTERVAL_BYTES = 16L * 1024 * 1024
        const val MIN_RESERVE_BYTES = 128L * 1024 * 1024
        fun hex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
