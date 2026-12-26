package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.LocalModelConfirmationState
import io.github.ioannes78.voica.model.ModelStorage
import io.github.ioannes78.voica.model.ModelDescriptorSnapshotCodec
import io.github.ioannes78.voica.model.ModelInstallTransientProtection
import io.github.ioannes78.voica.model.modelInstallPackagePartName
import io.github.ioannes78.voica.model.modelInstallStagingDirectoryName
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

private val MODEL_INSTALL_OPERATION_ID_REGEX = Regex("^[A-Za-z0-9._-]+$")

enum class ModelInstallOrigin {
    MANUAL,
    AUTO_SMALL,
}

enum class ModelInstallPhase {
    REQUESTED,
    DOWNLOAD,
    VERIFY,
    EXTRACT,
    FILE_VERIFY,
    RUNTIME_VALIDATE,
    ATOMIC_ACTIVATE,
    READY,
    INTERRUPTED,
    FAILED_RECOVERABLE,
    FAILED_INTEGRITY,
    FAILED_RUNTIME,
    FAILED_CONFIGURATION,
    CANCELLED,
    ;

    val terminal: Boolean
        get() =
            this == READY ||
                this == FAILED_INTEGRITY ||
                this == FAILED_RUNTIME ||
                this == FAILED_CONFIGURATION ||
                this == CANCELLED

    val protectsTransientStorage: Boolean
        get() = !terminal
}

/** Exact disk/journal classification; even READY_DISK_MATCH is not runtime authorization. */
internal enum class LocalConfirmationJournalEvidence {
    UNCONFIRMED, VALIDATION_PENDING, CONFIRMED_PENDING_INTENT,
    ACTIVATION_PENDING, POINTER_PENDING_READY, READY_DISK_MATCH, REVIEW_REQUIRED,
}

enum class ModelInstallExecutorKind {
    NONE,
    UIDT,
    WORK_MANAGER_DOWNLOAD,
    WORK_MANAGER_FINALIZE,
}

data class ModelInstallJournalRecord(
    val operationId: String,
    val snapshot: ModelDescriptorSnapshot,
    val origin: ModelInstallOrigin,
    val phase: ModelInstallPhase,
    val cancelRequested: Boolean = false,
    val requiresUserResume: Boolean = false,
    val attempt: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = snapshot.descriptor.downloadSizeBytes,
    val executorKind: ModelInstallExecutorKind = ModelInstallExecutorKind.NONE,
    val executorGeneration: Long = 1L,
    val lastFailureCode: String? = null,
    val lastFailureMessage: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long,
) {
    init {
        require(MODEL_INSTALL_OPERATION_ID_REGEX.matches(operationId))
        require(attempt >= 0)
        require(downloadedBytes >= 0L)
        require(totalBytes == null || totalBytes >= 0L)
        require(totalBytes == null || downloadedBytes <= totalBytes)
        require(executorGeneration >= 1L)
    }

    val modelId: String
        get() = snapshot.descriptor.modelId
}

class ModelInstallJournalStore(
    rootDirectory: File,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val requestedRoot = rootDirectory.absoluteFile
    private val root = rootDirectory.canonicalFile
    private val lock = Any()

    init {
        require(root.mkdirs() || root.isDirectory)
    }

    fun newRecord(
        operationId: String,
        snapshot: ModelDescriptorSnapshot,
        origin: ModelInstallOrigin,
    ): ModelInstallJournalRecord {
        val now = nowMs()
        return ModelInstallJournalRecord(
            operationId = operationId,
            snapshot = snapshot,
            origin = origin,
            phase = ModelInstallPhase.REQUESTED,
            createdAtMs = now,
            updatedAtMs = now,
        )
    }

    fun write(record: ModelInstallJournalRecord): ModelInstallJournalRecord =
        synchronized(lock) {
            val normalized = record.copy(updatedAtMs = nowMs())
            writeAtomic(fileFor(normalized.operationId), ModelInstallJournalCodec.encode(normalized))
            normalized
        }

    fun read(operationId: String): ModelInstallJournalRecord? =
        synchronized(lock) {
            val file = fileFor(operationId)
            if (!file.isFile) return@synchronized null
            ModelInstallJournalCodec.decode(load(file))
        }

    fun readAll(): List<ModelInstallJournalRecord> =
        synchronized(lock) {
            root.listFiles()
                .orEmpty()
                .filter { it.isFile && it.name.endsWith(JOURNAL_SUFFIX) }
                .mapNotNull { file ->
                    runCatching { ModelInstallJournalCodec.decode(load(file)) }.getOrNull()
                }
                .sortedWith(
                    compareBy<ModelInstallJournalRecord> { it.createdAtMs }
                        .thenBy { it.operationId },
                )
        }

    /**
     * Strict local-product journal path, in the existing schema/directory.
     * Caller MUST hold the exclusive app-private storage/installation lease over
     * inspection, journal and filesystem work, and supply freshly pin-validated
     * inventory. Never mix with legacy manager/cleanup or host review owners.
     * Currently no app, startup or worker callers. No runtime/activation grant.
     */
    internal fun readLocalProductInstallRecords(
        inventory: Map<String, ModelDescriptorSnapshot>,
    ): List<ModelInstallJournalRecord> = synchronized(lock) {
        readLocalRecordsLocked(inventory)
    }

    internal fun beginLocalProductInstall(
        inventory: Map<String, ModelDescriptorSnapshot>,
        modelId: String,
        checkCancelled: () -> Unit,
    ): ModelInstallJournalRecord = synchronized(lock) {
        checkCancelled()
        val snapshot = requireNotNull(inventory[modelId])
        val records = readLocalRecordsLocked(inventory)
        check(records.none { it.modelId == modelId }) { "local install requires recovery review" }
        val record = newRecord(localOperationId(modelId), snapshot, ModelInstallOrigin.MANUAL)
        validateLocalRecord(record, inventory)
        commitLocalRecordLocked(inventory, records, record, checkCancelled)
    }

    /**
     * Persist only milestones supported by the current data path. EXTRACT is
     * intent before writing data; FILE_VERIFY means caller finished staging,
     * NOT installed, confirmed or ready. INTERRUPTED always protects the bytes,
     * including user cancellation, until a separately reviewed recovery.
     */
    internal fun advanceLocalProductInstall(
        inventory: Map<String, ModelDescriptorSnapshot>,
        prior: ModelInstallJournalRecord,
        next: ModelInstallPhase,
        userCancelled: Boolean = false,
        checkCancelled: () -> Unit,
    ): ModelInstallJournalRecord = synchronized(lock) {
        checkCancelled()
        val records = readLocalRecordsLocked(inventory)
        check(records.singleOrNull { it.operationId == prior.operationId } == prior) {
            "stale local install journal"
        }
        check(
            (prior.phase == ModelInstallPhase.REQUESTED && next == ModelInstallPhase.EXTRACT) ||
                (prior.phase == ModelInstallPhase.EXTRACT && next == ModelInstallPhase.FILE_VERIFY) ||
                (prior.phase in LOCAL_WORK_PHASES && next == ModelInstallPhase.INTERRUPTED)
        ) { "local install phase transition denied" }
        check(!userCancelled || next == ModelInstallPhase.INTERRUPTED)
        val updated = prior.copy(
            phase = next,
            downloadedBytes = if (next == ModelInstallPhase.FILE_VERIFY) requireNotNull(prior.totalBytes)
                else prior.downloadedBytes,
            cancelRequested = userCancelled,
            requiresUserResume = next == ModelInstallPhase.INTERRUPTED,
            updatedAtMs = maxOf(nowMs(), Math.addExact(prior.updatedAtMs, 1L)),
        )
        validateLocalRecord(updated, inventory)
        commitLocalRecordLocked(inventory, records, updated, checkCancelled)
    }

    /**
     * Persist confirmation/activation milestones only after fresh strict disk
     * readback. This is NOT proof of runtime validation or consent. The future
     * scoped owner must independently authorize and validate CPU before marker
     * publication, and independently authorize pointer publication. No app or
     * worker caller is currently permitted. READY must never be used alone.
     */
    internal fun advanceLocalProductConfirmationJournal(
        inventory: Map<String, ModelDescriptorSnapshot>,
        prior: ModelInstallJournalRecord,
        next: ModelInstallPhase,
        storage: ModelStorage,
        checkCancelled: () -> Unit,
    ): ModelInstallJournalRecord = synchronized(lock) {
        checkCancelled()
        val records = readLocalRecordsLocked(inventory)
        check(records.singleOrNull { it.operationId == prior.operationId } == prior)
        val expectedDisk = when {
            prior.phase == ModelInstallPhase.FILE_VERIFY && next == ModelInstallPhase.RUNTIME_VALIDATE ->
                LocalModelConfirmationState.UNCONFIRMED
            prior.phase == ModelInstallPhase.RUNTIME_VALIDATE && next == ModelInstallPhase.ATOMIC_ACTIVATE ->
                LocalModelConfirmationState.CONFIRMED
            prior.phase == ModelInstallPhase.ATOMIC_ACTIVATE && next == ModelInstallPhase.READY ->
                LocalModelConfirmationState.POINTED
            else -> error("local confirmation journal transition denied")
        }
        // Resolve the existing journal's sibling model root, never a new store.
        check(storage.matchesLocalConfirmationRoot(root.resolveSibling("models")))
        check(storage.inspectLocalConfirmationState(prior.snapshot, checkCancelled) == expectedDisk)
        val updated = prior.copy(phase = next,
            updatedAtMs = maxOf(nowMs(), Math.addExact(prior.updatedAtMs, 1L)))
        validateLocalRecord(updated, inventory)
        commitLocalRecordLocked(inventory, records, updated, checkCancelled)
    }

    /** Explicit non-mutating recovery classification. No automatic confirmation,
     * pointer write, READY commit, retry, cleanup or model execution. */
    internal fun inspectLocalProductConfirmationJournal(
        inventory: Map<String, ModelDescriptorSnapshot>,
        modelId: String,
        storage: ModelStorage,
        checkCancelled: () -> Unit,
    ): LocalConfirmationJournalEvidence = synchronized(lock) {
        try {
            checkCancelled()
            check(storage.matchesLocalConfirmationRoot(root.resolveSibling("models")))
            val record = readLocalRecordsLocked(inventory).single { it.modelId == modelId }
            val disk = storage.inspectLocalConfirmationState(record.snapshot, checkCancelled)
            when (record.phase to disk) {
                ModelInstallPhase.FILE_VERIFY to LocalModelConfirmationState.UNCONFIRMED ->
                    LocalConfirmationJournalEvidence.UNCONFIRMED
                ModelInstallPhase.RUNTIME_VALIDATE to LocalModelConfirmationState.UNCONFIRMED ->
                    LocalConfirmationJournalEvidence.VALIDATION_PENDING
                ModelInstallPhase.RUNTIME_VALIDATE to LocalModelConfirmationState.CONFIRMED ->
                    LocalConfirmationJournalEvidence.CONFIRMED_PENDING_INTENT
                ModelInstallPhase.ATOMIC_ACTIVATE to LocalModelConfirmationState.CONFIRMED ->
                    LocalConfirmationJournalEvidence.ACTIVATION_PENDING
                ModelInstallPhase.ATOMIC_ACTIVATE to LocalModelConfirmationState.POINTED ->
                    LocalConfirmationJournalEvidence.POINTER_PENDING_READY
                ModelInstallPhase.READY to LocalModelConfirmationState.POINTED ->
                    LocalConfirmationJournalEvidence.READY_DISK_MATCH
                else -> LocalConfirmationJournalEvidence.REVIEW_REQUIRED
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LocalConfirmationJournalEvidence.REVIEW_REQUIRED
        }
    }

    private fun localOperationId(modelId: String): String {
        require(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$").matches(modelId))
        return "cq6-product-local-$modelId"
    }

    private fun validateLocalRecord(
        record: ModelInstallJournalRecord,
        inventory: Map<String, ModelDescriptorSnapshot>,
    ) {
        check(record.snapshot == inventory[record.modelId] && record.operationId == localOperationId(record.modelId))
        check(record.origin == ModelInstallOrigin.MANUAL && record.executorKind == ModelInstallExecutorKind.NONE)
        check(record.attempt == 0 && record.executorGeneration == 1L)
        check(record.createdAtMs >= 0L && record.updatedAtMs >= record.createdAtMs)
        check(record.totalBytes == record.snapshot.descriptor.downloadSizeBytes && requireNotNull(record.totalBytes) > 0L)
        check(record.lastFailureCode == null && record.lastFailureMessage == null)
        check(record.phase in LOCAL_WORK_PHASES || record.phase == ModelInstallPhase.INTERRUPTED || record.phase == ModelInstallPhase.READY)
        check(record.requiresUserResume == (record.phase == ModelInstallPhase.INTERRUPTED))
        check(!record.cancelRequested || record.phase == ModelInstallPhase.INTERRUPTED)
        check(when (record.phase) {
            ModelInstallPhase.FILE_VERIFY, ModelInstallPhase.RUNTIME_VALIDATE, ModelInstallPhase.ATOMIC_ACTIVATE, ModelInstallPhase.READY ->
                record.downloadedBytes == record.totalBytes
            ModelInstallPhase.INTERRUPTED -> record.downloadedBytes == 0L || record.downloadedBytes == record.totalBytes
            else -> record.downloadedBytes == 0L
        })
    }

    private fun readLocalRecordsLocked(
        inventory: Map<String, ModelDescriptorSnapshot>,
    ): List<ModelInstallJournalRecord> {
        check(inventory.isNotEmpty() && inventory.size <= 32)
        check(inventory.all { (id, snapshot) -> id == snapshot.descriptor.modelId && localOperationId(id).isNotEmpty() })
        check(requestedRoot == root && Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) &&
            root.toPath().toRealPath() == root.toPath()) { "unsafe local journal directory" }
        val allowedNames = inventory.keys.mapTo(hashSetOf()) { localOperationId(it) + JOURNAL_SUFFIX }
        val records = mutableListOf<ModelInstallJournalRecord>()
        Files.newDirectoryStream(root.toPath()).use { entries ->
            for (entry in entries) {
                check(records.size < inventory.size && entry.fileName.toString() in allowedNames)
                check(Files.isRegularFile(entry, NOFOLLOW_LINKS) && Files.size(entry) in 1L..LOCAL_MAX_BYTES.toLong())
                val raw = ByteArrayOutputStream()
                Files.newInputStream(entry, READ, NOFOLLOW_LINKS).use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        check(count > 0 && count <= LOCAL_MAX_BYTES - raw.size())
                        raw.write(buffer, 0, count)
                    }
                }
                val properties = object : Properties() {
                    override fun put(key: Any, value: Any): Any? {
                        check(!containsKey(key)) { "duplicate local journal property" }
                        return super.put(key, value)
                    }
                }
                ByteArrayInputStream(raw.toByteArray()).use(properties::load)
                val record = ModelInstallJournalCodec.decode(properties)
                check(ModelInstallJournalCodec.encode(record) == properties)
                check(entry.fileName.toString() == record.operationId + JOURNAL_SUFFIX)
                validateLocalRecord(record, inventory)
                check(records.none { it.modelId == record.modelId })
                records.add(record)
            }
        }
        return records.sortedBy { it.operationId }
    }

    private fun commitLocalRecordLocked(
        inventory: Map<String, ModelDescriptorSnapshot>,
        before: List<ModelInstallJournalRecord>,
        record: ModelInstallJournalRecord,
        checkCancelled: () -> Unit,
    ): ModelInstallJournalRecord {
        // No fallback rename or truncation. An abandoned temp blocks all future
        // strict operations; do not delete it or guess which record won.
        check(readLocalRecordsLocked(inventory) == before)
        val target = fileFor(record.operationId).toPath()
        val temporary = target.resolveSibling(target.fileName.toString() + ".tmp")
        val raw = ByteArrayOutputStream().apply {
            ModelInstallJournalCodec.encode(record).store(this, "Voica local product install")
        }.toByteArray()
        check(raw.size in 1..LOCAL_MAX_BYTES)
        val prior = before.singleOrNull { it.operationId == record.operationId }
        // The legacy constructor may have created the journal directory. Make
        // that parent entry durable before recording the first local intent.
        FileChannel.open(root.toPath().parent, READ, NOFOLLOW_LINKS).use { it.force(true) }
        checkCancelled()
        FileChannel.open(temporary, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
            val bytes = ByteBuffer.wrap(raw)
            while (bytes.hasRemaining()) check(channel.write(bytes) > 0)
            channel.force(true)
        }
        // Always preserve the temporary on cancellation or failure. A caller
        // cannot assume rollback even if an atomic move throws.
        checkCancelled()
        if (prior == null) {
            check(Files.notExists(target, NOFOLLOW_LINKS))
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE)
        } else {
            check(Files.isRegularFile(target, NOFOLLOW_LINKS))
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
        FileChannel.open(root.toPath(), READ, NOFOLLOW_LINKS).use { it.force(true) }
        val expected = (before.filterNot { it.operationId == record.operationId } + record).sortedBy { it.operationId }
        check(readLocalRecordsLocked(inventory) == expected) { "local journal readback mismatch" }
        return record
    }

    fun latestForModel(modelId: String): ModelInstallJournalRecord? =
        readAll()
            .filter { it.modelId == modelId }
            .maxByOrNull { it.updatedAtMs }

    fun activeForModel(modelId: String): ModelInstallJournalRecord? =
        readAll()
            .filter { it.modelId == modelId && !it.phase.terminal }
            .maxByOrNull { it.updatedAtMs }

    fun delete(operationId: String): Boolean =
        synchronized(lock) {
            val file = fileFor(operationId)
            !file.exists() || file.delete()
        }

    fun transientProtection(): ModelInstallTransientProtection {
        val protectedRecords = readAll().filter { it.phase.protectsTransientStorage }
        return ModelInstallTransientProtection(
            packagePartNames =
                protectedRecords
                    .mapTo(linkedSetOf()) { modelInstallPackagePartName(it.snapshot) },
            stagingDirectoryNames =
                protectedRecords
                    .mapTo(linkedSetOf()) { modelInstallStagingDirectoryName(it.snapshot) },
        )
    }

    private fun fileFor(operationId: String): File {
        require(MODEL_INSTALL_OPERATION_ID_REGEX.matches(operationId))
        return File(root, operationId + JOURNAL_SUFFIX)
    }

    private fun load(file: File): Properties =
        Properties().apply {
            file.inputStream().use { input -> load(input) }
        }

    private fun writeAtomic(target: File, properties: Properties) {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.outputStream().use { output ->
            properties.store(output, "Voica durable model install journal")
        }
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private companion object {
        const val JOURNAL_SUFFIX = ".properties"
        const val LOCAL_MAX_BYTES = 128 * 1024
        val LOCAL_WORK_PHASES = setOf(ModelInstallPhase.REQUESTED, ModelInstallPhase.EXTRACT, ModelInstallPhase.FILE_VERIFY,
            ModelInstallPhase.RUNTIME_VALIDATE, ModelInstallPhase.ATOMIC_ACTIVATE)
    }
}

/** Shared on-disk schema; legacy store behavior is unchanged. */
internal object ModelInstallJournalCodec {
    private const val SCHEMA_VERSION = 1
    private const val SNAPSHOT_PREFIX = "snapshot."

    fun encode(record: ModelInstallJournalRecord): Properties {
        val properties = Properties()
        properties.setProperty("schemaVersion", SCHEMA_VERSION.toString())
        properties.setProperty("operationId", record.operationId)
        properties.setProperty("origin", record.origin.name)
        properties.setProperty("phase", record.phase.name)
        properties.setProperty("cancelRequested", record.cancelRequested.toString())
        properties.setProperty("requiresUserResume", record.requiresUserResume.toString())
        properties.setProperty("attempt", record.attempt.toString())
        properties.setProperty("downloadedBytes", record.downloadedBytes.toString())
        record.totalBytes?.let { properties.setProperty("totalBytes", it.toString()) }
        properties.setProperty("executorKind", record.executorKind.name)
        properties.setProperty("executorGeneration", record.executorGeneration.toString())
        record.lastFailureCode?.let { properties.setProperty("lastFailureCode", it) }
        record.lastFailureMessage?.let { properties.setProperty("lastFailureMessage", it) }
        properties.setProperty("createdAtMs", record.createdAtMs.toString())
        properties.setProperty("updatedAtMs", record.updatedAtMs.toString())

        val snapshotProperties = ModelDescriptorSnapshotCodec.encode(record.snapshot)
        snapshotProperties.stringPropertyNames().forEach { key ->
            properties.setProperty(
                SNAPSHOT_PREFIX + key,
                snapshotProperties.getProperty(key),
            )
        }
        return properties
    }

    fun decode(properties: Properties): ModelInstallJournalRecord {
        require(properties.requiredInt("schemaVersion") == SCHEMA_VERSION) {
            "unsupported model install journal schema"
        }
        val snapshotProperties = Properties()
        properties.stringPropertyNames()
            .filter { it.startsWith(SNAPSHOT_PREFIX) }
            .forEach { key ->
                snapshotProperties.setProperty(
                    key.removePrefix(SNAPSHOT_PREFIX),
                    properties.getProperty(key),
                )
            }
        val snapshot = ModelDescriptorSnapshotCodec.decode(snapshotProperties)
        return ModelInstallJournalRecord(
            operationId = properties.required("operationId"),
            snapshot = snapshot,
            origin = enumValueOf(properties.required("origin")),
            phase = enumValueOf(properties.required("phase")),
            cancelRequested = properties.requiredBoolean("cancelRequested"),
            requiresUserResume = properties.requiredBoolean("requiresUserResume"),
            attempt = properties.requiredInt("attempt"),
            downloadedBytes = properties.requiredLong("downloadedBytes"),
            totalBytes = properties.optionalLong("totalBytes"),
            executorKind = enumValueOf(properties.required("executorKind")),
            executorGeneration = properties.requiredLong("executorGeneration"),
            lastFailureCode = properties.optional("lastFailureCode"),
            lastFailureMessage = properties.optional("lastFailureMessage"),
            createdAtMs = properties.requiredLong("createdAtMs"),
            updatedAtMs = properties.requiredLong("updatedAtMs"),
        )
    }

    private fun Properties.required(key: String): String =
        getProperty(key)?.takeIf { it.isNotEmpty() }
            ?: throw IllegalArgumentException("missing model install journal field: $key")

    private fun Properties.optional(key: String): String? =
        getProperty(key)?.takeIf { it.isNotEmpty() }

    private fun Properties.requiredLong(key: String): Long = required(key).toLong()

    private fun Properties.optionalLong(key: String): Long? = optional(key)?.toLong()

    private fun Properties.requiredInt(key: String): Int = required(key).toInt()

    private fun Properties.requiredBoolean(key: String): Boolean = required(key).toBooleanStrict()

}
