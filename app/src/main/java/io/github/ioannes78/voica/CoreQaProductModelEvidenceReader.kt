package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ActiveModel
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelSourceType
import io.github.ioannes78.voica.model.ModelStorage
import io.github.ioannes78.voica.model.ModelUseRegistry
import io.github.ioannes78.voica.model.ModelLease
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest

/**
 * Exact pinned data evidence for A4/B/C. No model handle, path exposure,
 * native owner or execution authorization. Explicit call only, under the
 * existing private quarantine/file lease. The owner must independently grant
 * any actual installation, validation or runtime operation.
 */
internal class CoreQaProductModelEvidenceReader(
    private val inventory: Map<String, ModelDescriptorSnapshot>,
    private val privateRoot: File,
) {
    private val lease = CoreQaQuarantineWriter(privateRoot,
        CoreQaPolicy.GEMMA_BYTES, CoreQaPolicy.GEMMA_SHA256)

    /**
     * Evidence is scoped to the callback while the cooperative lease is held.
     * Only exact built-in bytes or matching durable first-install journal and
     * strict installed tree can satisfy a requested model. No fallback from
     * an interrupted/unknown override to a builtin model.
     */
    internal fun <T> withVerifiedProductModelEvidence(
        modelIds: List<String>,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        consume: (Map<String, CoreQaRuntimeModelEvidence>) -> T,
    ): T = lease.withMetadataLease { base, presence ->
        consume(inspectProductModelEvidenceLocked(base, presence, modelIds, openBuiltinAsset, checkCancelled).evidence)
    }

    /** Verify once while holding the same non-thread-affine storage lock, then
     * acquire the existing per-version use leases before returning the scope. */
    internal fun acquireVerifiedProductModelUse(
        modelIds: List<String>,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        registry: ModelUseRegistry,
    ): CoreQaProtectedModelUse {
        val storageLease = lease.acquireProductModelStorageLease(checkCancelled)
        val leases = mutableListOf<ModelLease>()
        try {
            val readback = inspectProductModelEvidenceLocked(storageLease.base, storageLease.presence,
                modelIds, openBuiltinAsset, checkCancelled)
            for (id in modelIds) {
                checkCancelled()
                val descriptor = requireNotNull(inventory[id]).descriptor
                leases.add(registry.acquire(id, descriptor.version, descriptor.revision))
            }
            checkCancelled()
            return CoreQaProtectedModelUse(storageLease, leases.toList(), readback.evidence, readback.readyModels, readback.validationRecords)
        } catch (failure: Throwable) {
            try {
                leases.asReversed().forEach { it.close() }
                storageLease.close()
            } catch (closeFailure: Throwable) {
                throw CoreQaProductStorageReleaseUnconfirmed(closeFailure).also { it.addSuppressed(failure) }
            }
            throw failure
        }
    }

    private data class Readback(
        val evidence: Map<String, CoreQaRuntimeModelEvidence>,
        val readyModels: Map<String, ActiveModel>,
        val validationRecords: Map<String, ModelInstallJournalRecord>,
    )

    private fun inspectProductModelEvidenceLocked(
        base: Path,
        presence: CoreQaQuarantinePresence,
        modelIds: List<String>,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
    ): Readback {
        checkCancelled()
        check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
        check(modelIds.isNotEmpty() && modelIds.size == modelIds.toSet().size)
        val requested = modelIds.map { requireNotNull(inventory[it]) }
        val journalRoot = base.resolve("model-install-journal")
        val modelRoot = base.resolve("models")
        val journalAbsent = Files.notExists(journalRoot, NOFOLLOW_LINKS)
        val modelsAbsent = Files.notExists(modelRoot, NOFOLLOW_LINKS)
        // No constructors which implicitly create data directories during readback.
        check(journalAbsent == modelsAbsent) { "incomplete product model layout" }
        val journal = if (journalAbsent) null else {
            requireDirectory(journalRoot)
            ModelInstallJournalStore(journalRoot.toFile())
        }
        val records = journal?.readLocalProductInstallRecords(inventory).orEmpty()
        val storage = if (modelsAbsent) null else {
            requireDirectory(modelRoot)
            requireEntries(modelRoot, setOf(".staging", "installed", "state"), exact = true)
            for (name in listOf(".staging", "installed", "state")) requireDirectory(modelRoot.resolve(name))
            // Other known model records may coexist, but unknown roots/temps
            // cannot be normalized or silently ignored. This is not cleanup.
            check(records.all { it.phase == ModelInstallPhase.FILE_VERIFY || it.phase == ModelInstallPhase.READY })
            requireEntries(modelRoot.resolve(".staging"), records.map {
                "${it.modelId}-${it.snapshot.descriptor.revision}-${it.snapshot.descriptor.version}"
            }.toSet())
            requireEntries(modelRoot.resolve("installed"), records.map { it.modelId }.toSet())
            requireEntries(modelRoot.resolve("state"), records.filter { it.phase == ModelInstallPhase.READY }
                .map { "${it.modelId}.properties" }.toSet(), exact = true)
            ModelStorage(modelRoot.toFile())
        }
        val evidence = linkedMapOf<String, CoreQaRuntimeModelEvidence>()
        val readyModels = linkedMapOf<String, ActiveModel>()
        for (snapshot in requested) {
            checkCancelled()
            val model = snapshot.descriptor
            val record = records.singleOrNull { it.modelId == model.modelId }
            evidence[model.modelId] = if (record == null) {
                requireVerifiedBuiltin(snapshot, openBuiltinAsset, checkCancelled)
                readyModels[model.modelId] = ActiveModel(model, snapshot.manifestDigest, null)
                CoreQaRuntimeModelEvidence.VERIFIED_BUILTIN
            } else {
                val result = checkNotNull(journal).inspectLocalProductConfirmationJournal(
                    inventory, model.modelId, checkNotNull(storage), checkCancelled)
                when (result) {
                    LocalConfirmationJournalEvidence.UNCONFIRMED -> CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED
                    LocalConfirmationJournalEvidence.READY_DISK_MATCH -> {
                        val active = checkNotNull(storage).activeDirectory(model.modelId)
                            ?: error("verified product activation pointer disappeared")
                        // The strict journal readback already verified this exact tree,
                        // confirmation marker and pointer under the same storage lease.
                        val expected = modelRoot.resolve("installed").resolve(model.modelId)
                            .resolve("${model.revision}-${model.version}")
                        check(active.toPath() == expected)
                        requireDirectory(expected)
                        readyModels[model.modelId] = ActiveModel(model, snapshot.manifestDigest, active)
                        CoreQaRuntimeModelEvidence.VERIFIED_READY
                    }
                    else -> error("product model data unresolved")
                }
            }
        }
        checkCancelled()
        return Readback(evidence.toMap(), readyModels.toMap(), records.filter { it.modelId in modelIds }.associateBy { it.modelId })
    }

    /**
     * Recheck the same pinned journal and strict installed tree inside the
     * isolated validation service. Parent must retain the existing OS lease
     * throughout authenticated T-A work; do not reacquire it in the child.
     * This path stays disabled independently of all metadata/fixture APIs.
     */
    internal fun recheckValidationUnderParentLease(
        applicationId: String,
        envelope: CoreQaValidationEnvelope,
        checkCancelled: () -> Unit,
    ): List<CoreQaValidationDiskCandidate> {
        check(CoreQaPolicy.allowsProductCpuValidation(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        check(android.os.Build.VERSION.SDK_INT >= 28 &&
            android.app.Application.getProcessName() == applicationId + MODEL_VALIDATOR_PROCESS_SUFFIX)
        checkCancelled()
        val base = privateRoot.absoluteFile.toPath()
        requireDirectory(base)
        val journalRoot = base.resolve("model-install-journal")
        val modelRoot = base.resolve("models")
        requireDirectory(journalRoot)
        requireDirectory(modelRoot)
        requireEntries(modelRoot, setOf(".staging", "installed", "state"), exact = true)
        for (name in listOf(".staging", "installed", "state")) requireDirectory(modelRoot.resolve(name))
        val journal = ModelInstallJournalStore(journalRoot.toFile())
        val storage = ModelStorage(modelRoot.toFile())
        val records = journal.readLocalProductInstallRecords(inventory)
        check(records.all { it.phase == ModelInstallPhase.FILE_VERIFY || it.phase == ModelInstallPhase.READY })
        return envelope.models.mapIndexed { index, pin ->
            checkCancelled()
            val record = records.single { it.modelId == pin.modelId }
            check(validationJournalDigest(record) == pin.journalSha256)
            check(!record.cancelRequested && !record.requiresUserResume)
            val actual = journal.inspectLocalProductConfirmationJournal(inventory, pin.modelId, storage, checkCancelled)
            check(actual == LocalConfirmationJournalEvidence.UNCONFIRMED ||
                (index == 1 && envelope.models.size == 2 && actual == LocalConfirmationJournalEvidence.READY_DISK_MATCH))
            val snapshot = record.snapshot
            val descriptor = snapshot.descriptor
            val path = modelRoot.resolve("installed").resolve(descriptor.modelId)
                .resolve("${descriptor.revision}-${descriptor.version}")
            requireDirectory(path)
            CoreQaValidationDiskCandidate(snapshot, path.toFile())
        }.also { checkCancelled() }
    }

    private fun requireDirectory(path: Path) {
        check(Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path)
    }

    private fun requireEntries(path: Path, allowed: Set<String>, exact: Boolean = false) {
        val observed = Files.newDirectoryStream(path).use { entries ->
            val names = linkedSetOf<String>()
            for (entry in entries) {
                check(entry.fileName.toString() in allowed && !Files.isSymbolicLink(entry))
                names.add(entry.fileName.toString())
            }
            names
        }
        if (exact) check(observed == allowed)
    }

    private fun requireVerifiedBuiltin(
        snapshot: ModelDescriptorSnapshot,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
    ) {
        val model = snapshot.descriptor
        check(model.sourceType in setOf(ModelSourceType.BUILTIN, ModelSourceType.BUILTIN_WITH_OVERRIDE))
        val asset = requireNotNull(model.builtinAssetPath)
        val file = model.files.single()
        check(file.sizeBytes > 0L && model.installedSizeBytes == file.sizeBytes)
        val digest = MessageDigest.getInstance("SHA-256")
        checkCancelled()
        openBuiltinAsset(asset).use { input ->
            val buffer = ByteArray(64 * 1024)
            var remaining = file.sizeBytes
            while (remaining > 0L) {
                checkCancelled()
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                check(count > 0) { "builtin model truncated" }
                digest.update(buffer, 0, count)
                remaining -= count.toLong()
            }
            check(input.read() == -1) { "builtin model oversized" }
        }
        check(digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == file.sha256.lowercase())
        checkCancelled()
    }
}


/** Worker-only verified path; never returned to a UI or used for business inference. */
internal data class CoreQaValidationDiskCandidate(val snapshot: ModelDescriptorSnapshot, val directory: File)

/** No model path or runnable handle. Release only through the protected task
 * lifecycle; a native uncertain release retains this scope, not merely a flag. */
internal class CoreQaProtectedModelUse internal constructor(
    private val storageLease: CoreQaProductStorageLease,
    private val modelLeases: List<ModelLease>,
    internal val evidence: Map<String, CoreQaRuntimeModelEvidence>,
    private val readyModels: Map<String, ActiveModel>,
    private val validationRecords: Map<String, ModelInstallJournalRecord> = emptyMap(),
) : AutoCloseable {
    private var closed = false
    private var uncertain = false

    /** Exact protected runtime data binding only. Neither paths nor model
     * handles leave this scope, and an unconfirmed model cannot bind. */
    @Synchronized
    internal fun requireExactReadyModelBinding(expected: List<ModelDescriptorSnapshot>) {
        check(!closed && !uncertain)
        val ids = expected.map { it.descriptor.modelId }
        check(ids.isNotEmpty() && ids.size == ids.toSet().size && readyModels.keys == ids.toSet())
        for (snapshot in expected) {
            val id = snapshot.descriptor.modelId
            val active = readyModels.getValue(id)
            check(ModelDescriptorSnapshot(active.descriptor, active.manifestDigest) == snapshot)
            when (evidence.getValue(id)) {
                CoreQaRuntimeModelEvidence.VERIFIED_BUILTIN -> check(active.installedDirectory == null)
                CoreQaRuntimeModelEvidence.VERIFIED_READY -> check(active.installedDirectory != null)
                CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED -> error("unconfirmed model cannot bind")
            }
        }
    }

    /** Only the existing coordinator may consume these exact models through its
     * still-reserved protected task. The independently closed gate is checked
     * again here before returning a model path to that adapter. */
    @Synchronized
    internal fun bindProtectedFileModels(applicationId: String, expected: List<ModelDescriptorSnapshot>): List<ActiveModel> {
        check(CoreQaPolicy.allowsProductFileInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        requireExactReadyModelBinding(expected)
        return expected.map { readyModels.getValue(it.descriptor.modelId) }
    }

    @Synchronized
    internal fun bindProtectedSummaryModel(applicationId: String, expected: ModelDescriptorSnapshot): ActiveModel {
        check(CoreQaPolicy.allowsProductSummaryInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        requireExactReadyModelBinding(listOf(expected))
        return readyModels.getValue(expected.descriptor.modelId)
    }

    @Synchronized
    internal fun bindProtectedDiarizationModels(applicationId: String, expected: List<ModelDescriptorSnapshot>): List<ActiveModel> {
        check(CoreQaPolicy.allowsProductDiarizationInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        requireExactReadyModelBinding(expected)
        return expected.map { readyModels.getValue(it.descriptor.modelId) }
    }

    /** Validation metadata from the exact verified storage readback. The
     * protected lease remains owned by the task; no model path is returned. */
    @Synchronized
    internal fun requireExactValidationRecords(modelIds: List<String>): List<ModelInstallJournalRecord> {
        check(!closed && !uncertain)
        check(modelIds.size in 1..2 && modelIds.size == modelIds.toSet().size)
        check(evidence.keys == modelIds.toSet() && validationRecords.keys == evidence.keys)
        return modelIds.mapIndexed { index, id ->
            val record = validationRecords.getValue(id)
            val status = evidence.getValue(id)
            check(record.modelId == id && !record.cancelRequested && !record.requiresUserResume)
            when (status) {
                CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED -> check(record.phase == ModelInstallPhase.FILE_VERIFY)
                CoreQaRuntimeModelEvidence.VERIFIED_READY -> check(index == 1 && modelIds.size == 2 &&
                    record.phase == ModelInstallPhase.READY)
                CoreQaRuntimeModelEvidence.VERIFIED_BUILTIN -> error("builtin model is not an installed validation candidate")
            }
            record
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        check(!uncertain) { "CoreQA model use release unconfirmed" }
        try {
            modelLeases.asReversed().forEach { it.close() }
            storageLease.close()
            closed = true
        } catch (failure: Throwable) {
            uncertain = true
            throw CoreQaProductStorageReleaseUnconfirmed(failure)
        }
    }
}
