package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelDescriptorSnapshotCodec
import io.github.ioannes78.voica.model.ModelPackageFormat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.CancellationException

internal enum class CoreQaStorageLayout {
    ABSENT, EMPTY_LAYOUT, STAGING_UNTRUSTED, PROMOTED_UNCONFIRMED, CONFIRMED, INVALID_OR_CONFLICTING,
}

internal data class CoreQaStorageObservation(
    val layout: CoreQaStorageLayout,
    val installed: CoreQaInstalledObservation,
    val activation: ModelActivationState?,
) {
    companion object {
        val UNKNOWN = CoreQaStorageObservation(CoreQaStorageLayout.INVALID_OR_CONFLICTING,
            CoreQaInstalledObservation.INVALID_OR_UNREADABLE, null)
    }
}

/**
 * R11 read-only observer of the EXISTING ModelStorage tree. Never constructs
 * ModelStorage (its constructor creates directories), never follows external
 * paths, and never exposes a file handle or performs install/rollback/activation.
 * Call under the common private lease. Generic snapshot injection is for tiny
 * deterministic host fixtures; the scoped journal wrapper supplies the exact pin.
 */
internal class CoreQaStorageReader(private val expected: ModelDescriptorSnapshot) {
    private val descriptor = expected.descriptor
    private val file = descriptor.files.single()
    init {
        require(descriptor.packageFormat == ModelPackageFormat.SINGLE_FILE)
        require(descriptor.modelId !in setOf(".", "..") && descriptor.version !in setOf(".", ".."))
        require(file.relativePath.matches(Regex("[A-Za-z0-9._-]+")) &&
            file.relativePath !in setOf(".", "..", DESCRIPTOR, MARKER))
        require(file.sizeBytes > 0L && file.sha256.matches(Regex("[0-9a-f]{64}")))
    }

    fun inspect(base: Path, checkCancelled: () -> Unit = {}): CoreQaStorageObservation = try {
        checkCancelled()
        inspectTree(base.resolve("models"), checkCancelled)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CoreQaStorageObservation.UNKNOWN
    }

    /**
     * R14 detail, only for explicit recovery under the common lease. A hash
     * match here is data evidence, never an installed or executable model.
     */
    fun inspectStagingDetail(base: Path, checkCancelled: () -> Unit = {}): CoreQaStagingDetail = try {
        val observed = inspect(base, checkCancelled)
        when (observed.layout) {
            CoreQaStorageLayout.ABSENT -> CoreQaStagingDetail.NO_STAGING
            CoreQaStorageLayout.EMPTY_LAYOUT -> CoreQaStagingDetail.EMPTY_LAYOUT
            CoreQaStorageLayout.STAGING_UNTRUSTED -> {
                val dir = base.resolve("models").resolve(".staging")
                    .resolve("${descriptor.modelId}-${descriptor.revision}-${descriptor.version}")
                val leaves = children(dir, 2)
                check(leaves.all { it == file.relativePath || it == DESCRIPTOR })
                val hasData = file.relativePath in leaves
                val hasSnapshot = DESCRIPTOR in leaves
                if (hasSnapshot) check(readSnapshot(dir.resolve(DESCRIPTOR)) == expected)
                val data = dir.resolve(file.relativePath)
                if (!hasData) {
                    check(!hasSnapshot)
                    CoreQaStagingDetail.EMPTY_STAGING
                } else {
                    check(Files.isRegularFile(data, NOFOLLOW_LINKS))
                    val size = Files.size(data)
                    check(size in 0L..file.sizeBytes)
                    if (size < file.sizeBytes) {
                        check(!hasSnapshot) // R13 writes snapshot only after full readback
                        CoreQaStagingDetail.PARTIAL_DATA
                    } else {
                        verifyFile(data, checkCancelled)
                        if (hasSnapshot) CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT
                        else CoreQaStagingDetail.FULL_DATA_NO_SNAPSHOT
                    }
                }
            }
            else -> CoreQaStagingDetail.DENY_UNKNOWN_OR_INSTALLED
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CoreQaStagingDetail.DENY_UNKNOWN_OR_INSTALLED
    }

    private fun inspectTree(root: Path, checkCancelled: () -> Unit): CoreQaStorageObservation {
        if (Files.notExists(root, NOFOLLOW_LINKS)) return observation(CoreQaStorageLayout.ABSENT)
        check(children(root, 3) == setOf(".staging", "installed", "state"))
        val stagingRoot = root.resolve(".staging")
        val installedRoot = root.resolve("installed")
        val stateRoot = root.resolve("state")
        val stagingName = "${descriptor.modelId}-${descriptor.revision}-${descriptor.version}"
        val stageEntries = children(stagingRoot, 1)
        check(stageEntries.all { it == stagingName })
        val modelEntries = children(installedRoot, 1)
        check(modelEntries.all { it == descriptor.modelId })
        val targetName = "${descriptor.revision}-${descriptor.version}"
        val versionEntries = if (modelEntries.isEmpty()) emptySet()
            else children(installedRoot.resolve(descriptor.modelId), 1)
        check(versionEntries.all { it == targetName })
        val stateEntries = children(stateRoot, 1)
        val stateName = descriptor.modelId + ".properties"
        check(stateEntries.all { it == stateName })
        val activation = if (stateEntries.isEmpty()) EMPTY_ACTIVATION
            else readActivation(stateRoot.resolve(stateName))
        checkCancelled()

        if (stageEntries.isNotEmpty()) {
            // Conflicting copies / partial promotion are not silently normalized.
            check(versionEntries.isEmpty() && stateEntries.isEmpty())
            val stage = stagingRoot.resolve(stagingName)
            val leaves = children(stage, 2)
            check(leaves.all { it == file.relativePath || it == DESCRIPTOR })
            if (file.relativePath in leaves) {
                val candidate = stage.resolve(file.relativePath)
                check(Files.isRegularFile(candidate, NOFOLLOW_LINKS) && Files.size(candidate) <= file.sizeBytes)
            }
            if (DESCRIPTOR in leaves) check(readSnapshot(stage.resolve(DESCRIPTOR)) == expected)
            // Even a full-size staging entry remains untrusted; never used as installed evidence.
            return CoreQaStorageObservation(CoreQaStorageLayout.STAGING_UNTRUSTED,
                CoreQaInstalledObservation.INVALID_OR_UNREADABLE, EMPTY_ACTIVATION)
        }
        if (versionEntries.isEmpty()) {
            check(stateEntries.isEmpty()) // orphan pointer is not absence
            return observation(CoreQaStorageLayout.EMPTY_LAYOUT)
        }

        val target = installedRoot.resolve(descriptor.modelId).resolve(targetName)
        val leaves = children(target, 3)
        check(leaves == setOf(file.relativePath, DESCRIPTOR) ||
            leaves == setOf(file.relativePath, DESCRIPTOR, MARKER))
        check(readSnapshot(target.resolve(DESCRIPTOR)) == expected)
        verifyFile(target.resolve(file.relativePath), checkCancelled)
        val marked = MARKER in leaves
        if (marked) {
            val expectedMarker = "confirmed=${descriptor.modelId}:${descriptor.revision}:${descriptor.version}\n"
            check(readBytes(target.resolve(MARKER), 4096).contentEquals(expectedMarker.toByteArray(Charsets.UTF_8)))
        }
        if (stateEntries.isNotEmpty()) check(marked)
        checkCancelled()
        return CoreQaStorageObservation(
            if (marked) CoreQaStorageLayout.CONFIRMED else CoreQaStorageLayout.PROMOTED_UNCONFIRMED,
            if (marked) CoreQaInstalledObservation.VERIFIED_CONFIRMED else CoreQaInstalledObservation.VERIFIED_UNCONFIRMED,
            activation,
        )
    }

    private fun observation(layout: CoreQaStorageLayout) =
        CoreQaStorageObservation(layout, CoreQaInstalledObservation.ABSENT, EMPTY_ACTIVATION)

    private fun children(directory: Path, max: Int): Set<String> {
        check(Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath() == directory)
        return Files.newDirectoryStream(directory).use { entries ->
            val names = linkedSetOf<String>()
            for (entry in entries) {
                check(names.size < max) { "CoreQA unexpected storage entries" }
                check(names.add(entry.fileName.toString()))
            }
            names
        }
    }

    private fun readSnapshot(path: Path): ModelDescriptorSnapshot {
        val properties = readProperties(path, 128 * 1024)
        val snapshot = ModelDescriptorSnapshotCodec.decode(properties)
        check(ModelDescriptorSnapshotCodec.encode(snapshot) == properties)
        return snapshot
    }

    private fun readActivation(path: Path): ModelActivationState {
        val properties = readProperties(path, 4096)
        // Only the current pinned candidate is in scope. A partial/previous/
        // historical pointer is an unresolved conflict, never a rollback permit.
        check(properties.stringPropertyNames() == setOf("activeVersion", "activeRevision"))
        check(properties.getProperty("activeVersion") == descriptor.version &&
            properties.getProperty("activeRevision") == descriptor.revision.toString())
        return ModelActivationState(descriptor.version, descriptor.revision, null, null)
    }

    private fun readProperties(path: Path, bound: Int): Properties {
        val properties = object : Properties() {
            override fun put(key: Any, value: Any): Any? {
                check(!containsKey(key)) { "CoreQA duplicate storage metadata" }
                return super.put(key, value)
            }
        }
        ByteArrayInputStream(readBytes(path, bound)).use(properties::load)
        return properties
    }

    private fun readBytes(path: Path, bound: Int): ByteArray {
        check(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) in 1L..bound.toLong())
        val out = ByteArrayOutputStream()
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                check(count > 0 && count <= bound - out.size())
                out.write(buffer, 0, count)
            }
        }
        return out.toByteArray()
    }

    private fun verifyFile(path: Path, checkCancelled: () -> Unit) {
        check(Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.size(path) == file.sizeBytes)
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(1024 * 1024)
            var read = 0L
            while (read < file.sizeBytes) {
                checkCancelled()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), file.sizeBytes - read).toInt())
                check(count > 0)
                digest.update(buffer, 0, count)
                read += count.toLong()
            }
            checkCancelled()
            check(input.read() == -1)
        }
        checkCancelled()
        val sha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        check(sha == file.sha256)
    }

    private companion object {
        const val DESCRIPTOR = ".voica-model-descriptor.properties"
        const val MARKER = ".confirmed-good"
        val EMPTY_ACTIVATION = ModelActivationState(null, null, null, null)
    }
}

/** Advisory preservation classes only, never executable cleanup/rollback operations. */
internal enum class CoreQaPreservationFinding {
    NO_INSTALLED_DATA_OBSERVED,
    PRESERVE_UNTRUSTED_STAGING,
    PRESERVE_SOLE_VERIFIED_INSTALLED_COPY,
    PRESERVE_BOTH_VERIFIED_COPIES,
    DENY_AND_PRESERVE_ALL,
}

internal data class CoreQaStorageConsistencyReview(
    val evidence: CoreQaInstallRecoveryEvidence,
    val quarantineIntegrity: CoreQaQuarantineIntegrity,
    val storage: CoreQaStorageObservation,
    val preservation: CoreQaPreservationFinding,
)

/** Two verified copies are evidence, NOT authorization to delete either one. */
internal fun reviewCoreQaPreservation(expected: ModelDescriptorSnapshot,
    evidence: CoreQaInstallRecoveryEvidence, integrity: CoreQaQuarantineIntegrity,
    storage: CoreQaStorageObservation): CoreQaStorageConsistencyReview {
    val record = (evidence.journal as? CoreQaRecoveryJournal.Recorded)?.record
    val scoped = record == null || isCoreQaScopedRecord(expected, record)
    val expectedInstalled = when (storage.layout) {
        CoreQaStorageLayout.ABSENT, CoreQaStorageLayout.EMPTY_LAYOUT -> CoreQaInstalledObservation.ABSENT
        CoreQaStorageLayout.STAGING_UNTRUSTED, CoreQaStorageLayout.INVALID_OR_CONFLICTING -> CoreQaInstalledObservation.INVALID_OR_UNREADABLE
        CoreQaStorageLayout.PROMOTED_UNCONFIRMED -> CoreQaInstalledObservation.VERIFIED_UNCONFIRMED
        CoreQaStorageLayout.CONFIRMED -> CoreQaInstalledObservation.VERIFIED_CONFIRMED
    }
    val consistent = storage.installed == expectedInstalled &&
        evidence.installed == storage.installed && evidence.activation == storage.activation &&
        ((evidence.quarantine == CoreQaQuarantinePresence.ABSENT && integrity == CoreQaQuarantineIntegrity.ABSENT) ||
            (evidence.quarantine == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT &&
                integrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY))
    val finding = when {
        !CoreQaPolicy.isCoreQa(evidence.applicationId) || !scoped || !consistent ||
            evidence.journal == CoreQaRecoveryJournal.UnreadableOrConflicting ||
            storage.activation == null || storage.activation != ModelActivationState(null, null, null, null) ||
            storage.layout == CoreQaStorageLayout.INVALID_OR_CONFLICTING ||
            storage.layout == CoreQaStorageLayout.CONFIRMED -> CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL
        storage.layout == CoreQaStorageLayout.STAGING_UNTRUSTED -> CoreQaPreservationFinding.PRESERVE_UNTRUSTED_STAGING
        storage.layout == CoreQaStorageLayout.PROMOTED_UNCONFIRMED ->
            if (integrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY) CoreQaPreservationFinding.PRESERVE_BOTH_VERIFIED_COPIES
            else CoreQaPreservationFinding.PRESERVE_SOLE_VERIFIED_INSTALLED_COPY
        record != null && integrity == CoreQaQuarantineIntegrity.ABSENT -> CoreQaPreservationFinding.DENY_AND_PRESERVE_ALL
        else -> CoreQaPreservationFinding.NO_INSTALLED_DATA_OBSERVED
    }
    return CoreQaStorageConsistencyReview(evidence, integrity, storage, finding)
}


/** Staging is untrusted even when the file digest and exact snapshot match. */
internal enum class CoreQaStagingDetail {
    NO_STAGING, EMPTY_LAYOUT, EMPTY_STAGING, PARTIAL_DATA, FULL_DATA_NO_SNAPSHOT,
    FULL_DATA_WITH_SNAPSHOT, DENY_UNKNOWN_OR_INSTALLED,
}

/** Recovery report only, no delete/resume/installation permission. */
internal data class CoreQaStagingRecoveryReview(
    val consistency: CoreQaStorageConsistencyReview,
    val detail: CoreQaStagingDetail,
) {
    // Explicit metadata reconciliation needs a verified retained source, exact
    // scoped intent and no installed/activation state. Never infer a deletion permit.
    val permitsMetadataReconciliation: Boolean
        get() = consistency.quarantineIntegrity == CoreQaQuarantineIntegrity.VERIFIED_DATA_ONLY &&
            (consistency.evidence.journal as? CoreQaRecoveryJournal.Recorded)?.record?.phase in
                setOf(ModelInstallPhase.REQUESTED, ModelInstallPhase.INTERRUPTED) &&
            ((detail == CoreQaStagingDetail.EMPTY_LAYOUT &&
                consistency.storage.layout == CoreQaStorageLayout.EMPTY_LAYOUT &&
                consistency.preservation == CoreQaPreservationFinding.NO_INSTALLED_DATA_OBSERVED) ||
                (consistency.storage.layout == CoreQaStorageLayout.STAGING_UNTRUSTED &&
                consistency.preservation == CoreQaPreservationFinding.PRESERVE_UNTRUSTED_STAGING &&
                detail in setOf(CoreQaStagingDetail.EMPTY_STAGING, CoreQaStagingDetail.PARTIAL_DATA,
                    CoreQaStagingDetail.FULL_DATA_NO_SNAPSHOT, CoreQaStagingDetail.FULL_DATA_WITH_SNAPSHOT)))
}

internal fun isCoreQaScopedRecord(expected: ModelDescriptorSnapshot, record: ModelInstallJournalRecord): Boolean {
    return ((record.operationId == CoreQaScopedInstallJournal.OPERATION_ID && record.attempt == 0 && record.executorGeneration == 1L) ||
        (record.operationId == CoreQaScopedInstallJournal.RETRY_OPERATION_ID && record.attempt == 1 && record.executorGeneration == 2L)) && (
        record.snapshot == expected && record.origin == ModelInstallOrigin.MANUAL &&
        record.executorKind == ModelInstallExecutorKind.NONE && record.downloadedBytes == 0L &&
        record.totalBytes == expected.descriptor.downloadSizeBytes && record.createdAtMs >= 0L &&
        record.updatedAtMs >= record.createdAtMs &&
        record.lastFailureCode == null && record.lastFailureMessage == null &&
        when (record.phase) {
            ModelInstallPhase.REQUESTED -> !record.cancelRequested && !record.requiresUserResume
            ModelInstallPhase.INTERRUPTED -> !record.cancelRequested && record.requiresUserResume
            ModelInstallPhase.CANCELLED -> record.cancelRequested && !record.requiresUserResume
            else -> false
        })
}
