package io.github.ioannes78.voica

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest

/** A disk entry is never treated as a verified or installed model on inspection/restart. */
internal enum class CoreQaQuarantinePresence {
    ABSENT,
    UNTRUSTED_BYTES_PRESENT,
    UNSAFE_ENTRY,
}

/** Evidence of one completed data-only transaction, not a handle or execution capability. */
internal data class CoreQaQuarantineReceipt(val bytes: Long, val sha256: String)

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

    /** Explicit discard only; no automatic startup recovery or deletion. */
    fun discard() = writer.discard()
}

/**
 * Data-only implementation with an injectable bounded identity for tiny host
 * fixtures. Product-facing use must go through CoreQaPinnedModelQuarantine.
 * All methods serialize in this process and must be called off the Android main
 * thread; this is NOT a cross-process/device lock. The Android adapter requests cancellation and descriptor closure;
 * actual provider behavior still needs separate device evidence.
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
        val directory = try {
            quarantineDirectory(create = false)
        } catch (_: Exception) {
            return@synchronized CoreQaQuarantinePresence.UNSAFE_ENTRY
        } ?: return@synchronized CoreQaQuarantinePresence.ABSENT
        val entry = directory.resolve(ENTRY_NAME)
        when {
            !Files.exists(entry, NOFOLLOW_LINKS) -> CoreQaQuarantinePresence.ABSENT
            Files.isRegularFile(entry, NOFOLLOW_LINKS) -> CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT
            else -> CoreQaQuarantinePresence.UNSAFE_ENTRY
        }
    }

    fun stage(
        openSource: () -> InputStream,
        checkCancelled: () -> Unit,
        onCopied: (Long, Long) -> Unit = { _, _ -> },
    ): CoreQaQuarantineReceipt = synchronized(processLock) {
        check(!transactionActive) { "CoreQA quarantine transaction already active" }
        transactionActive = true
        try {
            stageLocked(openSource, checkCancelled, onCopied)
        } finally {
            transactionActive = false
        }
    }

    private fun stageLocked(
        openSource: () -> InputStream,
        checkCancelled: () -> Unit,
        onCopied: (Long, Long) -> Unit,
    ): CoreQaQuarantineReceipt {
        checkCancelled()
        val directory = checkNotNull(quarantineDirectory(create = true))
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
            checkCancelled()
            check(Files.isRegularFile(entry, NOFOLLOW_LINKS)) { "CoreQA quarantine entry not a regular file" }
            check(Files.size(entry) == expectedBytes) { "CoreQA quarantine file size mismatch" }
            // Re-read the persisted file using the same bounded-memory contract.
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
                }
                check(input.read() == -1) { "CoreQA quarantine readback oversized" }
            }
            checkCancelled()
            check(hex(persisted.digest()) == expectedSha256) { "CoreQA quarantine readback digest mismatch" }
            completed = true
            // No readiness marker is written. A restart/inspect always reports untrusted bytes.
            CoreQaQuarantineReceipt(expectedBytes, expectedSha256)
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

    fun discard() = synchronized(processLock) {
        check(!transactionActive) { "CoreQA quarantine transaction active" }
        val directory = quarantineDirectory(create = false) ?: return@synchronized
        val entry = directory.resolve(ENTRY_NAME)
        if (Files.exists(entry, NOFOLLOW_LINKS)) {
            // Never follow links, remove arbitrary directories, or touch another storage root.
            check(Files.isRegularFile(entry, NOFOLLOW_LINKS)) { "CoreQA quarantine unsafe entry" }
            Files.delete(entry)
        }
    }

    private fun quarantineDirectory(create: Boolean): Path? {
        val base = privateRoot.toPath().toAbsolutePath().normalize()
        check(Files.isDirectory(base, NOFOLLOW_LINKS)) { "CoreQA private root unavailable" }
        val realBase = base.toRealPath()
        val directory = realBase.resolve(DIRECTORY_NAME)
        if (!Files.exists(directory, NOFOLLOW_LINKS)) {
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
        const val BUFFER_BYTES = 1024 * 1024
        const val SPACE_CHECK_INTERVAL_BYTES = 16L * 1024 * 1024
        const val MIN_RESERVE_BYTES = 128L * 1024 * 1024
        fun hex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
