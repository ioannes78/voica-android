package io.github.ioannes78.voica.model

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

data class ModelDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long?,
)

fun interface ModelDownloadProgressListener {
    suspend fun onProgress(progress: ModelDownloadProgress)
}

interface ModelPackageDownloader {
    suspend fun download(
        url: String,
        destinationPart: File,
        expectedBytes: Long?,
        progressListener: ModelDownloadProgressListener? = null,
    )
}

class HttpModelPackageDownloader(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModelPackageDownloader {
    override suspend fun download(
        url: String,
        destinationPart: File,
        expectedBytes: Long?,
        progressListener: ModelDownloadProgressListener?,
    ) = withContext(ioDispatcher) {
        require(url.startsWith("https://")) { "model downloads require HTTPS" }
        require(expectedBytes == null || expectedBytes >= 0L)

        destinationPart.parentFile?.mkdirs()
        if (expectedBytes != null && destinationPart.length() > expectedBytes) {
            destinationPart.delete()
        }

        var existingBytes =
            destinationPart.takeIf { it.isFile }?.length() ?: 0L

        if (expectedBytes != null && existingBytes == expectedBytes) {
            progressListener?.onProgress(
                ModelDownloadProgress(
                    downloadedBytes = existingBytes,
                    totalBytes = expectedBytes,
                ),
            )
            return@withContext
        }

        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.requestMethod = "GET"
        if (existingBytes > 0L) {
            connection.setRequestProperty("Range", "bytes=${existingBytes}-")
        }

        try {
            connection.connect()
            check(connection.url.protocol.equals("https", ignoreCase = true)) {
                "model download redirect left HTTPS"
            }

            val code = connection.responseCode
            val resumed =
                existingBytes > 0L &&
                    code == HttpURLConnection.HTTP_PARTIAL

            if (resumed) {
                val contentRange = connection.getHeaderField("Content-Range")
                val expectedPrefix = "bytes ${existingBytes}-"
                check(
                    contentRange != null &&
                        contentRange.startsWith(expectedPrefix),
                ) { "model download returned invalid Content-Range" }
            } else {
                check(code in 200..299) { "model download HTTP $code" }
                if (existingBytes > 0L) {
                    destinationPart.delete()
                    existingBytes = 0L
                }
            }

            val total =
                expectedBytes
                    ?: connection.contentLengthLong
                        .takeIf { it >= 0L }
                        ?.let { length ->
                            if (resumed) existingBytes + length else length
                        }

            var downloaded = existingBytes
            val emitter =
                DownloadProgressEmitter(
                    listener = progressListener,
                    totalBytes = total,
                )
            emitter.emit(downloaded, force = true)

            BufferedInputStream(connection.inputStream, BUFFER_BYTES).use { input ->
                FileOutputStream(destinationPart, resumed)
                    .buffered(BUFFER_BYTES)
                    .use { output ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (expectedBytes != null &&
                                downloaded > expectedBytes
                            ) {
                                destinationPart.delete()
                                error("download exceeded manifest size")
                            }
                            emitter.emit(downloaded)
                        }
                        output.flush()
                    }
            }

            check(expectedBytes == null || downloaded == expectedBytes) {
                "download size mismatch: expected $expectedBytes, got $downloaded"
            }
            emitter.emit(downloaded, force = true)
        } finally {
            connection.disconnect()
        }
    }

    private class DownloadProgressEmitter(
        private val listener: ModelDownloadProgressListener?,
        private val totalBytes: Long?,
    ) {
        private var lastBytes = Long.MIN_VALUE
        private var lastNanos = 0L

        suspend fun emit(
            downloadedBytes: Long,
            force: Boolean = false,
        ) {
            val target = listener ?: return
            val now = System.nanoTime()
            val enoughBytes =
                lastBytes == Long.MIN_VALUE ||
                    downloadedBytes - lastBytes >= PROGRESS_STEP_BYTES
            val enoughTime =
                lastNanos == 0L ||
                    now - lastNanos >= PROGRESS_INTERVAL_NANOS
            val complete =
                totalBytes != null &&
                    downloadedBytes >= totalBytes

            if (force || complete || enoughBytes || enoughTime) {
                target.onProgress(
                    ModelDownloadProgress(
                        downloadedBytes = downloadedBytes,
                        totalBytes = totalBytes,
                    ),
                )
                lastBytes = downloadedBytes
                lastNanos = now
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_STEP_BYTES = 512L * 1024L
        const val PROGRESS_INTERVAL_NANOS = 250_000_000L
    }
}

class ModelPackageExtractor {
    fun verifyPackage(
        descriptor: ModelDescriptor,
        packageFile: File,
    ) {
        val expectedSize = descriptor.downloadSizeBytes
            ?: error("descriptor has no downloadable package size")
        val expectedSha = descriptor.packageSha256
            ?: error("descriptor has no downloadable package SHA-256")

        check(packageFile.isFile) { "model package missing" }
        check(packageFile.length() == expectedSize) { "model package size mismatch" }
        check(sha256Hex(packageFile).equals(expectedSha, ignoreCase = true)) {
            "model package SHA-256 mismatch"
        }
    }

    fun extract(
        descriptor: ModelDescriptor,
        packageFile: File,
        stagingDirectory: File,
    ) {
        require(stagingDirectory.isDirectory)
        visitExpectedEntries(descriptor, packageFile, {}, false) { input, expected ->
            writeExpectedStream(input, expected, stagingDirectory)
        }
    }

    /**
     * Scoped local-install data path; no network, runtime, activation or cleanup.
     * The caller must hold its integrity/storage lease, verify the descriptor
     * provenance, and pass a fresh staging directory in the existing ModelStorage.
     * No app caller is admitted yet. Failures preserve partial files for review.
     */
    fun extractVerifiedLocalPackage(
        descriptor: ModelDescriptor,
        packageFile: File,
        stagingDirectory: File,
        checkCancelled: () -> Unit,
    ) {
        val stage = stagingDirectory.toPath()
        check(Files.isDirectory(stage, LinkOption.NOFOLLOW_LINKS) &&
            stagingDirectory.canonicalFile == stagingDirectory.absoluteFile &&
            Files.newDirectoryStream(stage).use { !it.iterator().hasNext() }) {
            "local install requires fresh staging"
        }
        check(descriptor.files.map { normalize(it.packagePath) }.distinct().size == descriptor.files.size)
        check(descriptor.files.map { normalize(it.relativePath) }.distinct().size == descriptor.files.size)
        check(descriptor.files.all { it.relativePath == normalize(it.relativePath) &&
            it.relativePath.split('/').none { part -> part.isBlank() || part == "." } })
        val expectedSize = requireNotNull(descriptor.downloadSizeBytes)
        val expectedSha = requireNotNull(descriptor.packageSha256)
        check(!packageFile.toPath().toAbsolutePath().normalize().startsWith(stage.toAbsolutePath().normalize())) {
            "local package must be retained outside staging"
        }
        verifyLocalFile(packageFile, expectedSize, expectedSha, checkCancelled)
        val seen = mutableSetOf<String>()
        var remainingTotal = descriptor.files.fold(0L) { sum, file -> Math.addExact(sum, file.sizeBytes) }
        val reserve = maxOf(128L * 1024 * 1024, remainingTotal / 10L)
        var bytesUntilSpaceReview = 0L
        fun reviewSpace() {
            if (bytesUntilSpaceReview <= 0L) {
                check(stagingDirectory.usableSpace >= Math.addExact(remainingTotal, reserve)) {
                    "insufficient space for local model staging"
                }
                bytesUntilSpaceReview = 16L * 1024 * 1024
            }
        }
        reviewSpace()
        visitExpectedEntries(descriptor, packageFile, checkCancelled, true) { input, expected ->
            check(seen.add(expected.relativePath)) { "duplicate local package entry" }
            val target = stage.resolve(expected.relativePath)
            var parent = stage
            for (part in expected.relativePath.split('/').dropLast(1)) {
                val next = parent.resolve(part)
                if (Files.notExists(next, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectory(next)
                    FileChannel.open(parent, StandardOpenOption.READ).use { it.force(true) }
                }
                check(Files.isDirectory(next, LinkOption.NOFOLLOW_LINKS) &&
                    next.toFile().canonicalFile == next.toFile().absoluteFile) {
                    "unsafe local staging parent"
                }
                parent = next
            }
            val digest = MessageDigest.getInstance("SHA-256")
            FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS).use { output ->
                val buffer = ByteArray(BUFFER_BYTES)
                var remaining = expected.sizeBytes
                while (remaining > 0) {
                    checkCancelled()
                    reviewSpace()
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    check(count > 0) { "local package entry truncated" }
                    digest.update(buffer, 0, count)
                    val bytes = ByteBuffer.wrap(buffer, 0, count)
                    while (bytes.hasRemaining()) {
                        checkCancelled()
                        check(output.write(bytes) > 0) { "local stage write stalled" }
                    }
                    remaining -= count
                    remainingTotal -= count
                    bytesUntilSpaceReview -= count
                }
                check(input.read() == -1) { "local package entry exceeds declared size" }
                check(digest.digest().hex().equals(expected.sha256, ignoreCase = true)) {
                    "local package entry digest mismatch"
                }
                checkCancelled()
                output.force(true)
            }
            FileChannel.open(parent, StandardOpenOption.READ).use { it.force(true) }
            verifyLocalFile(target.toFile(), expected.sizeBytes, expected.sha256, checkCancelled)
        }
        check(seen.size == descriptor.files.size && remainingTotal == 0L) { "local package missing required files" }
        check(stagingDirectory.usableSpace >= reserve) { "local model staging reserve exhausted" }
        // Reject unknown staging entries instead of normalizing or deleting them.
        val expectedFiles = descriptor.files.map { stage.resolve(it.relativePath) }.toSet()
        val expectedDirectories = mutableSetOf(stage)
        for (file in expectedFiles) {
            var parent = file.parent
            while (parent != stage) {
                expectedDirectories.add(parent)
                parent = parent.parent
            }
        }
        Files.walk(stage).use { tree ->
            val entries = tree.iterator()
            while (entries.hasNext()) {
                checkCancelled()
                val entry = entries.next()
                check((entry in expectedDirectories && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) ||
                    (entry in expectedFiles && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))) {
                    "unexpected local staging entry"
                }
            }
        }
        // Recheck every staged file and retained source before returning data-only success.
        for (file in descriptor.files) {
            verifyLocalFile(stage.resolve(file.relativePath).toFile(), file.sizeBytes, file.sha256, checkCancelled)
        }
        verifyLocalFile(packageFile, expectedSize, expectedSha, checkCancelled)
        checkCancelled()
    }

    internal fun verifyLocalFile(file: File, expectedSize: Long, expectedSha: String, checkCancelled: () -> Unit) {
        val path = file.toPath()
        check(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
            file.canonicalFile == file.absoluteFile && Files.size(path) == expectedSize) {
            "local model file unsafe or wrong size"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            var remaining = expectedSize
            while (remaining > 0) {
                checkCancelled()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                check(count > 0) { "local model file truncated" }
                digest.update(buffer, 0, count)
                remaining -= count
            }
            check(input.read() == -1) { "local model file exceeds declared size" }
        }
        check(digest.digest().hex().equals(expectedSha, ignoreCase = true)) { "local model SHA-256 mismatch" }
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Common archive mapping; the legacy path keeps its existing writer semantics. */
    private fun visitExpectedEntries(
        descriptor: ModelDescriptor,
        packageFile: File,
        checkCancelled: () -> Unit,
        noFollow: Boolean,
        consume: (java.io.InputStream, ModelFileDescriptor) -> Unit,
    ) {
        val format = descriptor.packageFormat ?: error("descriptor has no package format")
        val expectedByPackagePath = descriptor.files.associateBy { normalize(it.packagePath) }
        fun open(): java.io.InputStream =
            if (noFollow) Files.newInputStream(packageFile.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
            else FileInputStream(packageFile)
        when (format) {
            ModelPackageFormat.SINGLE_FILE -> {
                check(descriptor.files.size == 1) {
                    "single-file package must contain exactly one installed file"
                }
                val expected = descriptor.files.single()
                check(packageFile.length() == expected.sizeBytes) { "single-file installed size mismatch" }
                open().use { consume(it, expected) }
            }
            ModelPackageFormat.ZIP -> ZipInputStream(BufferedInputStream(open())).use { zip ->
                while (true) {
                    checkCancelled()
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory) {
                        expectedByPackagePath[normalize(entry.name)]?.let { consume(zip, it) }
                    }
                    zip.closeEntry()
                }
            }
            ModelPackageFormat.TAR_BZ2 -> TarArchiveInputStream(
                BZip2CompressorInputStream(BufferedInputStream(open()), true),
            ).use { tar ->
                while (true) {
                    checkCancelled()
                    val entry = tar.nextEntry ?: break
                    if (entry.isFile) {
                        expectedByPackagePath[normalize(entry.name)]?.let {
                            check(entry.size == it.sizeBytes) { "archive entry size mismatch: ${it.packagePath}" }
                            consume(tar, it)
                        }
                    }
                }
            }
        }
    }

    private fun writeExpectedStream(
        input: java.io.InputStream,
        expected: ModelFileDescriptor,
        stagingDirectory: File,
    ) {
        val target = safeTarget(stagingDirectory, expected.relativePath)
        target.parentFile?.mkdirs()

        var written = 0L
        FileOutputStream(target).buffered(BUFFER_BYTES).use { output ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (written < expected.sizeBytes) {
                val remaining = expected.sizeBytes - written
                val read =
                    input.read(
                        buffer,
                        0,
                        minOf(buffer.size.toLong(), remaining).toInt(),
                    )
                check(read > 0) { "archive entry shorter than manifest" }
                output.write(buffer, 0, read)
                written += read
            }
            output.flush()
        }
        check(written == expected.sizeBytes)
    }

    private fun safeTarget(
        root: File,
        relativePath: String,
    ): File {
        require(isSafeRelativePath(relativePath))
        val canonicalRoot = root.canonicalFile
        val target = File(canonicalRoot, relativePath).canonicalFile
        val rootPath = canonicalRoot.path
        check(
            target.path == rootPath ||
                target.path.startsWith(rootPath + File.separator),
        ) { "archive path escapes staging root" }
        return target
    }

    private fun normalize(path: String): String {
        val normalized = path.replace('\\', '/').removePrefix("./")
        require(isSafeRelativePath(normalized)) { "unsafe archive path" }
        return normalized
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
    }
}
