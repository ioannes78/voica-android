package io.github.ioannes78.voica.model

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.channels.FileChannel
import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Properties

enum class ModelVerificationFailure {
    DIRECTORY_MISSING,
    FILE_MISSING,
    FILE_OUTSIDE_MODEL_DIRECTORY,
    SIZE_MISMATCH,
    SHA256_MISMATCH,
}

sealed interface ModelVerificationResult {
    data object Valid : ModelVerificationResult

    data class Invalid(
        val failure: ModelVerificationFailure,
        val relativePath: String? = null,
    ) : ModelVerificationResult
}

data class InstalledModelVersion(
    val modelId: String,
    val version: String,
    val revision: Long,
    val directory: File,
    val confirmedGood: Boolean,
)

data class ModelActivationState(
    val activeVersion: String?,
    val activeRevision: Long?,
    val previousVersion: String?,
    val previousRevision: Long?,
)

data class StoredModelVersion(
    val snapshot: ModelDescriptorSnapshot,
    val directory: File,
    val sizeBytes: Long,
)

class ModelStorage(
    rootDirectory: File,
) {
    private val root = rootDirectory.canonicalFile
    private val stagingRoot = File(root, ".staging")
    private val installedRoot = File(root, "installed")
    private val stateRoot = File(root, "state")

    init {
        require(root.mkdirs() || root.isDirectory)
        require(stagingRoot.mkdirs() || stagingRoot.isDirectory)
        require(installedRoot.mkdirs() || installedRoot.isDirectory)
        require(stateRoot.mkdirs() || stateRoot.isDirectory)
    }

    internal fun storageRootDirectory(): File = root

    fun createStagingDirectory(descriptor: ModelDescriptor): File {
        val directory =
            File(
                stagingRoot,
                "${descriptor.modelId}-${descriptor.revision}-${descriptor.version}",
            )
        if (directory.exists()) directory.deleteRecursively()
        check(directory.mkdirs()) { "failed to create staging directory" }
        return directory
    }

    /**
     * Local product installation foundation. Unlike createStagingDirectory this
     * never replaces an existing directory or starts a recovery/cleanup.
     * Caller must hold the scoped storage/intent lease continuously and approve
     * the exact descriptor BEFORE constructing ModelStorage or invoking this API.
     * No app caller is admitted yet; this method alone does not authorize install.
     */
    fun createFreshLocalStagingDirectory(descriptor: ModelDescriptor): File {
        val stage = File(stagingRoot, "${descriptor.modelId}-${descriptor.revision}-${descriptor.version}")
        val target = versionDirectory(descriptor.modelId, descriptor.version, descriptor.revision)
        // The constructor creates roots for legacy callers. Require the exact
        // existing layout to be real directories, not redirected links.
        for (dir in listOf(root, stagingRoot, installedRoot, stateRoot)) {
            check(Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)) { "unsafe local model layout" }
            check(dir.canonicalFile == dir.absoluteFile) { "redirected local model layout" }
        }
        val modelParent = requireNotNull(target.parentFile)
        val state = stateFile(descriptor.modelId)
        val stateTemp = File(stateRoot, "${state.name}.tmp")
        check(Files.notExists(state.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            Files.notExists(stateTemp.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "local model activation state already exists or is unknown"
        }
        // First-install scope only. Existing versions and unknown parents require
        // a separate preservation/recovery review; never overwrite them.
        check(Files.notExists(modelParent.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            (Files.isDirectory(modelParent.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                modelParent.canonicalFile == modelParent.absoluteFile &&
                Files.newDirectoryStream(modelParent.toPath()).use { !it.iterator().hasNext() })) {
            "existing local installed model state"
        }
        check(Files.notExists(stage.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            "local model staging exists or is unknown"
        }
        Files.createDirectory(stage.toPath())
        // A failed force leaves the newly created directory preserved and
        // untrusted. Do not infer rollback or retry.
        FileChannel.open(stagingRoot.toPath(), StandardOpenOption.READ).use { it.force(true) }
        return stage
    }

    /**
     * Local package -> fresh ModelStorage staging, data-only.
     * Intentionally not wired to app/worker/startup. The scoped journal, consent,
     * quota, integrity lease and recovery admission are mandatory caller prerequisites.
     * Never installs, confirms, activates or removes the source on success/failure.
     */
    fun stageVerifiedLocalPackage(
        snapshot: ModelDescriptorSnapshot,
        retainedPackage: File,
        checkCancelled: () -> Unit,
    ): File {
        checkCancelled()
        val descriptor = snapshot.descriptor
        val total = descriptor.files.fold(0L) { sum, file -> Math.addExact(sum, file.sizeBytes) }
        val reserve = maxOf(128L * 1024 * 1024, total / 10L)
        val required = Math.addExact(Math.addExact(maxOf(total, descriptor.installedSizeBytes), reserve), 128L * 1024)
        check(stagingRoot.usableSpace >= required) { "insufficient local staging space" }
        // Exact snapshot codec and bound are checked before any stage creation.
        val metadata = ByteArrayOutputStream().use { output ->
            ModelDescriptorSnapshotCodec.encode(snapshot).store(output, "Voica installed model descriptor")
            output.toByteArray()
        }
        check(metadata.size in 1..(128 * 1024)) { "local descriptor snapshot size invalid" }
        checkCancelled()
        val stage = createFreshLocalStagingDirectory(descriptor)
        ModelPackageExtractor().extractVerifiedLocalPackage(descriptor, retainedPackage, stage, checkCancelled)
        checkCancelled()
        check(stage.usableSpace >= reserve + metadata.size) { "insufficient local descriptor space" }
        val target = File(stage, DESCRIPTOR_SNAPSHOT).toPath()
        FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS).use { channel ->
            val bytes = ByteBuffer.wrap(metadata)
            while (bytes.hasRemaining()) {
                checkCancelled()
                check(channel.write(bytes) > 0) { "local descriptor write stalled" }
            }
            channel.force(true)
        }
        FileChannel.open(stage.toPath(), StandardOpenOption.READ).use { it.force(true) }
        check(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) && Files.size(target) == metadata.size.toLong())
        val readback = ByteArray(metadata.size)
        Files.newInputStream(target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
            var offset = 0
            while (offset < readback.size) {
                checkCancelled()
                val count = input.read(readback, offset, readback.size - offset)
                check(count > 0) { "local descriptor readback truncated" }
                offset += count
            }
            check(input.read() == -1) { "local descriptor readback oversized" }
        }
        check(readback.contentEquals(metadata)) { "local descriptor readback changed" }
        val stored = Properties()
        ByteArrayInputStream(readback).use { stored.load(it) }
        check(ModelDescriptorSnapshotCodec.decode(stored) == snapshot) { "local snapshot readback mismatch" }
        checkCancelled()
        return stage
    }

    fun verifyDirectory(
        descriptor: ModelDescriptor,
        directory: File,
    ): ModelVerificationResult {
        if (!directory.isDirectory) {
            return ModelVerificationResult.Invalid(
                ModelVerificationFailure.DIRECTORY_MISSING,
            )
        }
        val canonicalRoot = directory.canonicalFile

        descriptor.files.forEach { expected ->
            val file = File(canonicalRoot, expected.relativePath)
            val canonical = runCatching { file.canonicalFile }.getOrNull()
                ?: return ModelVerificationResult.Invalid(
                    ModelVerificationFailure.FILE_OUTSIDE_MODEL_DIRECTORY,
                    expected.relativePath,
                )
            if (!isInside(canonicalRoot, canonical)) {
                return ModelVerificationResult.Invalid(
                    ModelVerificationFailure.FILE_OUTSIDE_MODEL_DIRECTORY,
                    expected.relativePath,
                )
            }
            if (!canonical.isFile) {
                return ModelVerificationResult.Invalid(
                    ModelVerificationFailure.FILE_MISSING,
                    expected.relativePath,
                )
            }
            if (canonical.length() != expected.sizeBytes) {
                return ModelVerificationResult.Invalid(
                    ModelVerificationFailure.SIZE_MISMATCH,
                    expected.relativePath,
                )
            }
            if (!sha256Hex(canonical).equals(expected.sha256, ignoreCase = true)) {
                return ModelVerificationResult.Invalid(
                    ModelVerificationFailure.SHA256_MISMATCH,
                    expected.relativePath,
                )
            }
        }

        return ModelVerificationResult.Valid
    }

    fun promoteVerifiedStaging(
        descriptor: ModelDescriptor,
        stagingDirectory: File,
        manifestDigest: String? = null,
    ): InstalledModelVersion {
        require(isInside(stagingRoot, stagingDirectory.canonicalFile)) {
            "staging directory is outside managed staging root"
        }
        check(verifyDirectory(descriptor, stagingDirectory) == ModelVerificationResult.Valid) {
            "staging verification failed"
        }

        manifestDigest?.let {
            writeDescriptorSnapshot(
                directory = stagingDirectory,
                descriptor = descriptor,
                manifestDigest = it,
            )
        }

        val target = versionDirectory(descriptor.modelId, descriptor.version, descriptor.revision)
        target.parentFile?.mkdirs()

        if (target.exists()) {
            check(verifyDirectory(descriptor, target) == ModelVerificationResult.Valid) {
                "existing model version is corrupted"
            }
            stagingDirectory.deleteRecursively()
            manifestDigest?.let {
                writeDescriptorSnapshot(
                    directory = target,
                    descriptor = descriptor,
                    manifestDigest = it,
                )
            }
        } else {
            Files.move(
                stagingDirectory.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        }

        return InstalledModelVersion(
            modelId = descriptor.modelId,
            version = descriptor.version,
            revision = descriptor.revision,
            directory = target,
            confirmedGood = confirmedMarker(target).isFile,
        )
    }

    fun confirmGood(descriptor: ModelDescriptor): InstalledModelVersion {
        val target = versionDirectory(descriptor.modelId, descriptor.version, descriptor.revision)
        check(verifyDirectory(descriptor, target) == ModelVerificationResult.Valid) {
            "cannot confirm an invalid model installation"
        }

        atomicWrite(
            confirmedMarker(target),
            "confirmed=${descriptor.modelId}:${descriptor.revision}:${descriptor.version}\n",
        )

        val previous = activationState(descriptor.modelId)
        val next =
            if (previous.activeVersion == descriptor.version &&
                previous.activeRevision == descriptor.revision
            ) {
                previous
            } else {
                ModelActivationState(
                    activeVersion = descriptor.version,
                    activeRevision = descriptor.revision,
                    previousVersion = previous.activeVersion,
                    previousRevision = previous.activeRevision,
                )
            }
        writeActivationState(descriptor.modelId, next)

        return InstalledModelVersion(
            modelId = descriptor.modelId,
            version = descriptor.version,
            revision = descriptor.revision,
            directory = target,
            confirmedGood = true,
        )
    }

    fun activationState(modelId: String): ModelActivationState {
        require(SAFE_PATH_SEGMENT_REGEX.matches(modelId))
        val file = stateFile(modelId)
        if (!file.isFile) {
            return ModelActivationState(null, null, null, null)
        }
        val properties = Properties()
        file.inputStream().use(properties::load)
        return ModelActivationState(
            activeVersion = properties.getProperty("activeVersion"),
            activeRevision = properties.getProperty("activeRevision")?.toLongOrNull(),
            previousVersion = properties.getProperty("previousVersion"),
            previousRevision = properties.getProperty("previousRevision")?.toLongOrNull(),
        )
    }

    fun installedSnapshot(
        modelId: String,
        version: String,
        revision: Long,
    ): ModelDescriptorSnapshot? {
        val directory = versionDirectory(modelId, version, revision)
        if (!directory.isDirectory) return null
        val metadata = File(directory, DESCRIPTOR_SNAPSHOT)
        if (!metadata.isFile) return null

        val properties = Properties()
        metadata.inputStream().use(properties::load)
        val snapshot =
            runCatching {
                ModelDescriptorSnapshotCodec.decode(properties)
            }.getOrNull() ?: return null
        val descriptor = snapshot.descriptor
        if (descriptor.modelId != modelId ||
            descriptor.version != version ||
            descriptor.revision != revision
        ) {
            return null
        }
        if (verifyDirectory(descriptor, directory) != ModelVerificationResult.Valid) {
            return null
        }
        return snapshot
    }

    fun refreshDescriptorSnapshot(
        descriptor: ModelDescriptor,
        manifestDigest: String,
    ): ModelDescriptorSnapshot {
        require(SHA256_REGEX.matches(manifestDigest.lowercase()))
        val directory =
            versionDirectory(
                descriptor.modelId,
                descriptor.version,
                descriptor.revision,
            )
        check(verifyDirectory(descriptor, directory) == ModelVerificationResult.Valid) {
            "cannot refresh metadata for an invalid model installation"
        }
        writeDescriptorSnapshot(
            directory = directory,
            descriptor = descriptor,
            manifestDigest = manifestDigest,
        )
        return checkNotNull(
            installedSnapshot(
                modelId = descriptor.modelId,
                version = descriptor.version,
                revision = descriptor.revision,
            ),
        ) {
            "refreshed model descriptor snapshot could not be read back"
        }
    }

    fun installedVersion(descriptor: ModelDescriptor): InstalledModelVersion? {
        val directory =
            versionDirectory(
                descriptor.modelId,
                descriptor.version,
                descriptor.revision,
            )
        if (!directory.isDirectory) return null
        if (verifyDirectory(descriptor, directory) != ModelVerificationResult.Valid) {
            return null
        }
        return InstalledModelVersion(
            modelId = descriptor.modelId,
            version = descriptor.version,
            revision = descriptor.revision,
            directory = directory,
            confirmedGood = confirmedMarker(directory).isFile,
        )
    }

    fun activeDirectory(modelId: String): File? {
        val state = activationState(modelId)
        val version = state.activeVersion ?: return null
        val revision = state.activeRevision ?: return null
        val directory = versionDirectory(modelId, version, revision)
        return directory.takeIf { it.isDirectory && confirmedMarker(it).isFile }
    }

    fun clearActivation(modelId: String): ModelActivationState {
        require(SAFE_PATH_SEGMENT_REGEX.matches(modelId))
        val file = stateFile(modelId)
        if (file.exists()) {
            check(file.delete()) { "failed to clear model activation state" }
        }
        return ModelActivationState(null, null, null, null)
    }

    fun clearPrevious(modelId: String): ModelActivationState {
        val current = activationState(modelId)
        val cleared =
            current.copy(
                previousVersion = null,
                previousRevision = null,
            )
        writeActivationState(modelId, cleared)
        return cleared
    }

    fun rollback(modelId: String): ModelActivationState {
        val current = activationState(modelId)
        val previousVersion = current.previousVersion
            ?: throw IllegalStateException("no previous confirmed-good model")
        val previousRevision = current.previousRevision
            ?: throw IllegalStateException("no previous confirmed-good model")

        val previousDirectory = versionDirectory(modelId, previousVersion, previousRevision)
        check(previousDirectory.isDirectory && confirmedMarker(previousDirectory).isFile) {
            "previous model is not confirmed-good"
        }

        val rolledBack =
            ModelActivationState(
                activeVersion = previousVersion,
                activeRevision = previousRevision,
                previousVersion = current.activeVersion,
                previousRevision = current.activeRevision,
            )
        writeActivationState(modelId, rolledBack)
        return rolledBack
    }

    fun installedVersions(): List<StoredModelVersion> =
        installedRoot
            .listFiles()
            .orEmpty()
            .filter(File::isDirectory)
            .flatMap { modelDirectory ->
                modelDirectory
                    .listFiles()
                    .orEmpty()
                    .filter(File::isDirectory)
                    .mapNotNull { versionDirectory ->
                        val metadata = File(versionDirectory, DESCRIPTOR_SNAPSHOT)
                        if (!metadata.isFile) return@mapNotNull null
                        val properties = Properties()
                        val snapshot =
                            runCatching {
                                metadata.inputStream().use(properties::load)
                                ModelDescriptorSnapshotCodec.decode(properties)
                            }.getOrNull() ?: return@mapNotNull null
                        if (
                            verifyDirectory(
                                snapshot.descriptor,
                                versionDirectory,
                            ) != ModelVerificationResult.Valid
                        ) {
                            return@mapNotNull null
                        }
                        StoredModelVersion(
                            snapshot = snapshot,
                            directory = versionDirectory,
                            sizeBytes = physicalBytes(versionDirectory),
                        )
                    }
            }

    fun removeVersion(
        modelId: String,
        version: String,
        revision: Long,
    ): Boolean {
        require(SAFE_PATH_SEGMENT_REGEX.matches(modelId))
        require(SAFE_PATH_SEGMENT_REGEX.matches(version))
        val state = activationState(modelId)
        check(!(state.activeVersion == version && state.activeRevision == revision)) {
            "cannot remove active model version"
        }
        check(!(state.previousVersion == version && state.previousRevision == revision)) {
            "cannot remove rollback model version"
        }

        val directory = versionDirectory(modelId, version, revision)
        return !directory.exists() || directory.deleteRecursively()
    }

    fun cleanupStaging(): Long {
        var reclaimed = 0L
        stagingRoot.listFiles().orEmpty().forEach { entry ->
            reclaimed += physicalBytes(entry)
            entry.deleteRecursively()
        }
        return reclaimed
    }

    private fun physicalBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles().orEmpty().sumOf(::physicalBytes)
    }

    private fun writeDescriptorSnapshot(
        directory: File,
        descriptor: ModelDescriptor,
        manifestDigest: String,
    ) {
        val target = File(directory, DESCRIPTOR_SNAPSHOT)
        val properties =
            ModelDescriptorSnapshotCodec.encode(
                ModelDescriptorSnapshot(
                    descriptor = descriptor,
                    manifestDigest = manifestDigest,
                ),
            )
        target.outputStream().use { output ->
            properties.store(output, "Voica installed model descriptor")
        }
    }

    private fun writeActivationState(
        modelId: String,
        state: ModelActivationState,
    ) {
        val content = buildString {
            state.activeVersion?.let { append("activeVersion=").append(it).append('\n') }
            state.activeRevision?.let { append("activeRevision=").append(it).append('\n') }
            state.previousVersion?.let { append("previousVersion=").append(it).append('\n') }
            state.previousRevision?.let { append("previousRevision=").append(it).append('\n') }
        }
        atomicWrite(stateFile(modelId), content)
    }

    private fun atomicWrite(
        target: File,
        content: String,
    ) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(content)
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private fun stateFile(modelId: String) =
        File(stateRoot, "$modelId.properties")

    private fun versionDirectory(
        modelId: String,
        version: String,
        revision: Long,
    ): File {
        require(SAFE_PATH_SEGMENT_REGEX.matches(modelId))
        require(SAFE_PATH_SEGMENT_REGEX.matches(version))
        require(revision >= 1L)
        return File(File(installedRoot, modelId), "$revision-$version")
    }

    private fun confirmedMarker(directory: File) =
        File(directory, ".confirmed-good")

    private fun isInside(
        parent: File,
        child: File,
    ): Boolean {
        val parentPath = parent.canonicalPath
        val childPath = child.canonicalPath
        return childPath == parentPath ||
            childPath.startsWith(parentPath + File.separator)
    }
}

fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered(SHA_BUFFER_SIZE).use { input ->
        val buffer = ByteArray(SHA_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") {
        (it.toInt() and 0xFF).toString(16).padStart(2, '0')
    }
}

private const val SHA_BUFFER_SIZE = 64 * 1024
private const val DESCRIPTOR_SNAPSHOT = ".voica-model-descriptor.properties"
