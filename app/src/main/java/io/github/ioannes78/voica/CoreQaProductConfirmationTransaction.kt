package io.github.ioannes78.voica

import android.content.Context
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelStorage
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.CancellationException

/**
 * An exact disk/journal review, never a runtime validation receipt or consent.
 * A null record/evidence means no intent for the selected model. An unsafe
 * read has REVIEW_REQUIRED with no usable CAS record.
 */
internal data class CoreQaProductConfirmationReview(
    val modelId: String,
    val record: ModelInstallJournalRecord?,
    val evidence: LocalConfirmationJournalEvidence?,
)

/**
 * Single scoped data transaction for confirmation, activation, and explicit
 * recovery. The exact pinned CoreQA factory is READ ONLY in this build.
 * The bounded host fixture factory exercises the same persistent write order,
 * but cannot admit a real model. No native validation, model handle, worker,
 * implicit recovery, or user-facing execution entry exists here.
 */
internal class CoreQaProductConfirmationTransaction private constructor(
    private val privateRoot: File,
    private val inventory: Map<String, ModelDescriptorSnapshot>,
    private val fixtureWriteScope: Boolean,
) {
    private val lease = CoreQaQuarantineWriter(privateRoot, CoreQaPolicy.GEMMA_BYTES, CoreQaPolicy.GEMMA_SHA256)

    /** Read-only classification, no recovery from startup and no consent. */
    fun reviewProductConfirmation(modelId: String, checkCancelled: () -> Unit): CoreQaProductConfirmationReview = try {
        requireNotNull(inventory[modelId])
        lease.withMetadataLease { base, presence ->
            check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
            inspectLocked(base, modelId, checkCancelled).review
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CoreQaProductConfirmationReview(modelId, null, LocalConfirmationJournalEvidence.REVIEW_REQUIRED)
    }

    /**
     * Durable confirmation write order. The production path is hard denied
     * before opening storage; a future separately authorized adapter must
     * bind a genuine CPU validation AND release receipt to the same model,
     * journal and protected runtime lease. The fixture CAS is not that receipt.
     */
    fun confirmProductModelAfterValidation(
        expected: CoreQaProductConfirmationReview,
        checkCancelled: () -> Unit,
    ): CoreQaProductConfirmationReview = mutateFixture(expected, LocalConfirmationJournalEvidence.UNCONFIRMED,
        checkCancelled) { disk ->
        val record = checkNotNull(disk.review.record)
        val journal = checkNotNull(disk.journal)
        val storage = checkNotNull(disk.storage)
        journal.advanceLocalProductConfirmationJournal(inventory, record,
            ModelInstallPhase.RUNTIME_VALIDATE, storage, checkCancelled)
        // Marker publication is a separate durable edge from journal intent.
        storage.writeLocalConfirmationMarker(record.snapshot, checkCancelled)
        inspectLocked(disk.base, expected.modelId, checkCancelled).review.also {
            check(it.evidence == LocalConfirmationJournalEvidence.CONFIRMED_PENDING_INTENT)
        }
    }

    /** Separate activation call, no activation from confirmation or readback. */
    fun activateConfirmedProductModel(
        expected: CoreQaProductConfirmationReview,
        checkCancelled: () -> Unit,
    ): CoreQaProductConfirmationReview = mutateFixture(expected, LocalConfirmationJournalEvidence.CONFIRMED_PENDING_INTENT,
        checkCancelled) { disk ->
        val journal = checkNotNull(disk.journal)
        val storage = checkNotNull(disk.storage)
        val record = journal.advanceLocalProductConfirmationJournal(inventory, checkNotNull(disk.review.record),
            ModelInstallPhase.ATOMIC_ACTIVATE, storage, checkCancelled)
        publishPointerAndReady(disk, record, publishPointer = true, checkCancelled = checkCancelled)
    }

    /**
     * Explicit, reviewed activation recovery only. Never re-run validation,
     * recreate a marker, overwrite a pointer, or clear an interrupted log.
     * A valid already-published pointer may only finish its exact READY CAS.
     * Real recovery remains denied like all write operations.
     */
    fun recoverProductActivation(
        expected: CoreQaProductConfirmationReview,
        checkCancelled: () -> Unit,
    ): CoreQaProductConfirmationReview {
        val evidence = expected.evidence
        check(evidence == LocalConfirmationJournalEvidence.ACTIVATION_PENDING ||
            evidence == LocalConfirmationJournalEvidence.POINTER_PENDING_READY)
        return mutateFixture(expected, checkNotNull(evidence), checkCancelled) { disk ->
            publishPointerAndReady(disk, checkNotNull(disk.review.record),
                publishPointer = evidence == LocalConfirmationJournalEvidence.ACTIVATION_PENDING,
                checkCancelled = checkCancelled)
        }
    }

    private fun publishPointerAndReady(
        disk: ReviewedDisk,
        record: ModelInstallJournalRecord,
        publishPointer: Boolean,
        checkCancelled: () -> Unit,
    ): CoreQaProductConfirmationReview {
        val storage = checkNotNull(disk.storage)
        val journal = checkNotNull(disk.journal)
        if (publishPointer) storage.writeLocalActivationPointer(record.snapshot, checkCancelled)
        checkCancelled()
        journal.advanceLocalProductConfirmationJournal(inventory, record,
            ModelInstallPhase.READY, storage, checkCancelled)
        return inspectLocked(disk.base, record.modelId, checkCancelled).review.also {
            check(it.evidence == LocalConfirmationJournalEvidence.READY_DISK_MATCH)
        }
    }

    /**
     * No production write capability exists today. All real mutation must
     * later use separate audited authority and real runtime evidence; it must
     * not simply switch this fixture guard to a caller boolean. Recheck the
     * entire disk state and expected CAS inside the same exclusive lease.
     */
    private fun mutateFixture(
        expected: CoreQaProductConfirmationReview,
        required: LocalConfirmationJournalEvidence,
        checkCancelled: () -> Unit,
        change: (ReviewedDisk) -> CoreQaProductConfirmationReview,
    ): CoreQaProductConfirmationReview {
        check(fixtureWriteScope) { "CoreQA confirmation/activation not authorized" }
        check(expected.evidence == required && expected.record != null)
        return lease.withMetadataLease { base, presence ->
            check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
            val disk = inspectLocked(base, expected.modelId, checkCancelled)
            check(disk.review == expected) { "stale confirmation review" }
            checkCancelled()
            change(disk)
        }
    }

    private data class ReviewedDisk(
        val base: Path,
        val review: CoreQaProductConfirmationReview,
        val journal: ModelInstallJournalStore?,
        val storage: ModelStorage?,
    )

    private fun inspectLocked(base: Path, modelId: String, checkCancelled: () -> Unit): ReviewedDisk {
        checkCancelled()
        requireNotNull(inventory[modelId])
        val models = base.resolve("models")
        val logs = base.resolve("model-install-journal")
        val absent = Files.notExists(models, NOFOLLOW_LINKS)
        check(absent == Files.notExists(logs, NOFOLLOW_LINKS))
        if (absent) return ReviewedDisk(base, CoreQaProductConfirmationReview(modelId, null, null), null, null)
        requireDirectory(models)
        requireDirectory(logs)
        requireChildren(models, setOf(".staging", "installed", "state"))
        for (name in listOf(".staging", "installed", "state")) requireDirectory(models.resolve(name))
        val journal = ModelInstallJournalStore(logs.toFile())
        val records = journal.readLocalProductInstallRecords(inventory)
        requireChildren(models.resolve(".staging"), emptySet())
        requireChildren(models.resolve("installed"), records.map { it.modelId }.toSet())
        val storage = ModelStorage(models.toFile())
        val own = records.singleOrNull { it.modelId == modelId }
        val pointers = mutableSetOf<String>()
        var ownEvidence: LocalConfirmationJournalEvidence? = null
        for (record in records) {
            checkCancelled()
            val evidence = journal.inspectLocalProductConfirmationJournal(inventory, record.modelId, storage, checkCancelled)
            check(evidence != LocalConfirmationJournalEvidence.REVIEW_REQUIRED)
            if (record.modelId == modelId) {
                ownEvidence = evidence
            } else {
                // Only one unresolved confirmation/activation may be reviewed
                // for mutation. Never repair or hide another model's transition.
                check(evidence == LocalConfirmationJournalEvidence.UNCONFIRMED ||
                    evidence == LocalConfirmationJournalEvidence.READY_DISK_MATCH)
            }
            if (evidence == LocalConfirmationJournalEvidence.READY_DISK_MATCH ||
                evidence == LocalConfirmationJournalEvidence.POINTER_PENDING_READY) {
                pointers.add("${record.modelId}.properties")
            }
        }
        requireChildren(models.resolve("state"), pointers)
        checkCancelled()
        return ReviewedDisk(base, CoreQaProductConfirmationReview(modelId, own, ownEvidence), journal, storage)
    }

    private fun requireDirectory(path: Path) {
        check(Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path)
    }

    private fun requireChildren(parent: Path, expected: Set<String>) {
        val observed = Files.newDirectoryStream(parent).use { entries ->
            entries.map {
                check(!Files.isSymbolicLink(it))
                it.fileName.toString()
            }.toSet()
        }
        check(observed == expected)
    }

    companion object {
        /** Exact pinned product inventory, read-only until independent gates. */
        fun fromPinnedProductConfirmationManifest(context: Context, manifest: InputStream): CoreQaProductConfirmationTransaction {
            val app = context.applicationContext
            val inventory = manifest.use {
                require(CoreQaPolicy.isCoreQa(app.packageName))
                CoreQaPinnedModelCatalog.readProductInstallSnapshots(it)
            }
            return CoreQaProductConfirmationTransaction(app.noBackupFilesDir, inventory, fixtureWriteScope = false)
        }

        /** Only tiny non-product snapshots in a host fixture; no actual weights. */
        internal fun forProductConfirmationFixture(
            privateRoot: File,
            inventory: Map<String, ModelDescriptorSnapshot>,
            writes: Boolean = true,
        ): CoreQaProductConfirmationTransaction {
            require(inventory.isNotEmpty() && inventory.all { (modelId, snapshot) ->
                val model = snapshot.descriptor
                modelId == model.modelId && modelId.startsWith("cq6-product-install-fixture") &&
                    requireNotNull(model.downloadSizeBytes) in 1L..(1024L * 1024L) &&
                    model.installedSizeBytes in 1L..(1024L * 1024L) &&
                    model.packageSha256 != CoreQaPolicy.GEMMA_SHA256
            })
            return CoreQaProductConfirmationTransaction(privateRoot, inventory.toMap(), fixtureWriteScope = writes)
        }
    }
}
