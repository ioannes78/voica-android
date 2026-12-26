package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.LocalUnconfirmedModelLocation
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelStorage
import java.io.File
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.util.concurrent.CancellationException

internal enum class CoreQaProductInstallEvidence {
    NO_INTENT, VERIFIED_STAGING, INSTALLED_UNCONFIRMED, REVIEW_REQUIRED,
}

/**
 * Formal data-only installation owner, not an admitted product entry.
 * First-install Gemma source is the exact existing quarantine leaf. Speech
 * imports need their own audited adapter later. Same storage, journal, and
 * cooperative private lease; no full manager, runtime, startup or worker.
 * Real invocation requires independent installation authorization and a
 * reviewed app-private root; the current source gate forbids app callers.
 */
internal class CoreQaProductInstallTransaction private constructor(
    private val privateRoot: File,
    private val inventory: Map<String, ModelDescriptorSnapshot>,
    private val modelId: String,
) {
    private val snapshot = requireNotNull(inventory[modelId])
    private val descriptor = snapshot.descriptor
    private val lease = CoreQaQuarantineWriter(privateRoot,
        requireNotNull(descriptor.downloadSizeBytes), requireNotNull(descriptor.packageSha256))

    /**
     * Explicit single attempt only. The retained package is never consumed.
     * FILE_VERIFY remains a nonterminal journal phase even after promotion;
     * only fresh strict disk evidence can distinguish the two locations.
     */
    fun installUnconfirmedLocalProduct(checkCancelled: () -> Unit): CoreQaProductInstallEvidence =
        lease.withVerifiedLocalPackageLease(checkCancelled) { base, retained ->
            val journalDir = base.resolve("model-install-journal")
            val models = base.resolve("models")
            requireSafeOrAbsent(journalDir)
            requireEmptyModelRoot(models)
            if (Files.isDirectory(journalDir, NOFOLLOW_LINKS)) {
                check(Files.newDirectoryStream(journalDir).use { !it.iterator().hasNext() }) {
                    "existing local install intent requires review"
                }
            }
            checkCancelled()
            val journal = ModelInstallJournalStore(journalDir.toFile())
            var prior = journal.beginLocalProductInstall(inventory, modelId, checkCancelled)
            try {
                prior = journal.advanceLocalProductInstall(inventory, prior, ModelInstallPhase.EXTRACT,
                    checkCancelled = checkCancelled)
                requireEmptyModelRoot(models)
                val storage = ModelStorage(models.toFile())
                forceDirectory(models)
                forceDirectory(base)
                storage.stageVerifiedLocalPackage(snapshot, retained, checkCancelled)
                prior = journal.advanceLocalProductInstall(inventory, prior, ModelInstallPhase.FILE_VERIFY,
                    checkCancelled = checkCancelled)
                check(storage.promoteLocalUnconfirmedModel(snapshot, checkCancelled) == LocalUnconfirmedModelLocation.INSTALLED)
                check(journal.readLocalProductInstallRecords(inventory) == listOf(prior))
                CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED
            } catch (failure: Exception) {
                // If a write might have committed, CAS must fail rather than
                // guessing. Never delete a temp, source, stage or installed data.
                try {
                    journal.advanceLocalProductInstall(inventory, prior, ModelInstallPhase.INTERRUPTED,
                        userCancelled = failure is CancellationException, checkCancelled = {})
                } catch (recovery: Exception) {
                    failure.addSuppressed(recovery)
                }
                throw failure
            }
        }

    /**
     * Explicit read-only classification after reopen. Never resumes, confirms
     * or mutates a record, and cannot authorize activation. An incomplete or
     * conflicting tree/record, absent source or residual temp denies recovery.
     */
    fun inspectUnconfirmedLocalProduct(checkCancelled: () -> Unit): CoreQaProductInstallEvidence = try {
        lease.withVerifiedLocalPackageLease(checkCancelled) { base, _ ->
            val journalDir = base.resolve("model-install-journal")
            val models = base.resolve("models")
            requireSafeOrAbsent(journalDir)
            requireSafeOrAbsent(models)
            if (Files.notExists(journalDir, NOFOLLOW_LINKS) && Files.notExists(models, NOFOLLOW_LINKS)) {
                return@withVerifiedLocalPackageLease CoreQaProductInstallEvidence.NO_INTENT
            }
            check(Files.isDirectory(journalDir, NOFOLLOW_LINKS))
            val records = ModelInstallJournalStore(journalDir.toFile()).readLocalProductInstallRecords(inventory)
            val record = records.single()
            check(record.modelId == modelId && record.phase == ModelInstallPhase.FILE_VERIFY)
            requireExistingModelLayout(models)
            val stageName = "${descriptor.modelId}-${descriptor.revision}-${descriptor.version}"
            for ((name, allowed) in listOf(".staging" to setOf(stageName), "installed" to setOf(modelId), "state" to emptySet<String>())) {
                Files.newDirectoryStream(models.resolve(name)).use { entries ->
                    for (entry in entries) check(entry.fileName.toString() in allowed)
                }
            }
            when (ModelStorage(models.toFile()).inspectLocalUnconfirmedModel(snapshot, checkCancelled)) {
                LocalUnconfirmedModelLocation.STAGED -> CoreQaProductInstallEvidence.VERIFIED_STAGING
                LocalUnconfirmedModelLocation.INSTALLED -> CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED
                LocalUnconfirmedModelLocation.ABSENT -> CoreQaProductInstallEvidence.REVIEW_REQUIRED
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CoreQaProductInstallEvidence.REVIEW_REQUIRED
    }

    private fun requireSafeOrAbsent(path: Path) {
        check(Files.notExists(path, NOFOLLOW_LINKS) ||
            (Files.isDirectory(path, NOFOLLOW_LINKS) && path.toRealPath() == path))
    }

    private fun requireExistingModelLayout(models: Path) {
        check(Files.isDirectory(models, NOFOLLOW_LINKS) && models.toRealPath() == models)
        val required = setOf(".staging", "installed", "state").map { models.resolve(it) }.toSet()
        val observed = Files.newDirectoryStream(models).use { it.toSet() }
        check(observed == required)
        for (directory in required) {
            check(Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath() == directory)
        }
    }

    private fun requireEmptyModelRoot(models: Path) {
        requireSafeOrAbsent(models)
        if (!Files.notExists(models, NOFOLLOW_LINKS)) {
            requireExistingModelLayout(models)
            for (name in listOf(".staging", "installed", "state")) {
                check(Files.newDirectoryStream(models.resolve(name)).use { !it.iterator().hasNext() })
            }
        }
    }

    private fun forceDirectory(path: Path) {
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { it.force(true) }
    }

    companion object {
        /** Exact product package and pinned raw metadata only; not a real execution grant. */
        fun fromPinnedLocalProductManifest(applicationId: String, privateRoot: File, manifest: InputStream): CoreQaProductInstallTransaction {
            val inventory = manifest.use {
                require(CoreQaPolicy.isCoreQa(applicationId))
                CoreQaPinnedModelCatalog.readProductInstallSnapshots(it)
            }
            return CoreQaProductInstallTransaction(privateRoot, inventory, STAGE17_GEMMA_4_E2B_CANDIDATE_ID)
        }

        /** Distinct, bounded test identity; never used by the app or workers. */
        internal fun forLocalProductTestFixture(privateRoot: File, snapshot: ModelDescriptorSnapshot): CoreQaProductInstallTransaction {
            val descriptor = snapshot.descriptor
            require(descriptor.modelId == "cq6-product-install-fixture" &&
                requireNotNull(descriptor.downloadSizeBytes) in 1L..(1024L * 1024L) &&
                descriptor.packageSha256 != CoreQaPolicy.GEMMA_SHA256)
            return CoreQaProductInstallTransaction(privateRoot, mapOf(descriptor.modelId to snapshot), descriptor.modelId)
        }
    }
}
