package io.github.ioannes78.voica

import android.content.Context
import io.github.ioannes78.voica.model.LocalUnconfirmedModelLocation
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelStorage
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelSourceType
import io.github.ioannes78.voica.model.modelInstallPackagePartName
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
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
 * Gemma uses the exact existing quarantine leaf; speech uses the existing
 * model package cache. Source selection/authorization adapter remains closed. Same storage, journal, and
 * cooperative private lease; no full manager, runtime, startup or worker.
 * Real invocation requires independent installation authorization and a
 * reviewed app-private root; the current source gate forbids app callers.
 */
internal class CoreQaProductInstallTransaction private constructor(
    private val privateRoot: File,
    private val inventory: Map<String, ModelDescriptorSnapshot>,
    private val modelId: String,
    private val cacheRoot: File? = null,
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
            check(cacheRoot == null) { "speech uses the separate local package input" }
            installRetained(base, retained, checkCancelled)
        }

    /**
     * Explicit speech package import only. Existing manager package cache and
     * exact descriptor part name; no network, journal mutation or installation.
     * Failure preserves untrusted part; no automatic overwrite/resume/delete.
     * A future isolated caller must obtain independent source/import consent.
     */
    fun importLocalSpeechPackage(openSource: () -> InputStream, checkCancelled: () -> Unit): CoreQaQuarantineReceipt =
        lease.withMetadataLease { base, presence ->
            check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
            inspectStableExisting(base, checkCancelled)
            val part = speechPackagePart(base, create = true)
            val temporary = importTemporary(part)
            check(Files.notExists(part, NOFOLLOW_LINKS) && Files.notExists(temporary, NOFOLLOW_LINKS)) {
                "local package part or unfinished import exists; review required"
            }
            val bytes = requireNotNull(descriptor.downloadSizeBytes)
            val reserve = maxOf(128L * 1024 * 1024, bytes / 10L)
            check(Files.getFileStore(part.parent).usableSpace >= Math.addExact(bytes, reserve))
            checkCancelled()
            val digest = MessageDigest.getInstance("SHA-256")
            FileChannel.open(temporary, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { output ->
                forceDirectory(part.parent)
                checkCancelled()
                openSource().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = bytes
                    var untilSpaceReview = 0L
                    while (remaining > 0L) {
                        checkCancelled()
                        if (untilSpaceReview <= 0L) {
                            check(Files.getFileStore(part.parent).usableSpace >= Math.addExact(remaining, reserve))
                            untilSpaceReview = 16L * 1024 * 1024
                        }
                        val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        check(count > 0)
                        digest.update(buffer, 0, count)
                        val data = ByteBuffer.wrap(buffer, 0, count)
                        while (data.hasRemaining()) {
                            checkCancelled()
                            check(output.write(data) > 0)
                        }
                        remaining -= count
                        untilSpaceReview -= count
                    }
                    check(input.read() == -1)
                }
                check(Files.getFileStore(part.parent).usableSpace >= reserve)
                check(digest.hex() == descriptor.packageSha256)
                checkCancelled()
                output.force(true)
            }
            verifySpeechPart(temporary, checkCancelled)
            checkCancelled()
            check(Files.notExists(part, NOFOLLOW_LINKS))
            Files.move(temporary, part, ATOMIC_MOVE)
            forceDirectory(part.parent)
            verifySpeechPart(part, checkCancelled)
            CoreQaQuarantineReceipt(bytes, requireNotNull(descriptor.packageSha256))
        }

    /** Separate install operation; import success is not install permission. */
    fun installUnconfirmedLocalSpeechPackage(checkCancelled: () -> Unit): CoreQaProductInstallEvidence =
        lease.withMetadataLease { base, presence ->
            check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
            val retained = speechPackagePart(base, create = false)
            check(Files.notExists(importTemporary(retained), NOFOLLOW_LINKS))
            verifySpeechPart(retained, checkCancelled)
            installRetained(base, retained.toFile(), checkCancelled)
        }

    private fun speechPackagePart(base: Path, create: Boolean): Path {
        val cache = requireNotNull(cacheRoot).toPath().toAbsolutePath()
        check(Files.isDirectory(cache, NOFOLLOW_LINKS) && cache.toRealPath() == cache)
        check(!cache.startsWith(base) && !base.startsWith(cache))
        val packages = cache.resolve("model-packages")
        if (create && Files.notExists(packages, NOFOLLOW_LINKS)) {
            Files.createDirectory(packages)
            forceDirectory(cache)
        }
        check(Files.isDirectory(packages, NOFOLLOW_LINKS) && packages.toRealPath() == packages)
        val result = packages.resolve(modelInstallPackagePartName(snapshot))
        check(result.parent == packages)
        return result
    }

    private fun importTemporary(part: Path): Path = part.resolveSibling(part.fileName.toString() + ".local-import.tmp")

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun verifySpeechPart(part: Path, checkCancelled: () -> Unit) {
        val bytes = requireNotNull(descriptor.downloadSizeBytes)
        check(Files.isRegularFile(part, NOFOLLOW_LINKS) && part.toRealPath() == part && Files.size(part) == bytes)
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(part, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(64 * 1024)
            var remaining = bytes
            while (remaining > 0L) {
                checkCancelled()
                val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                check(count > 0)
                remaining -= count
                digest.update(buffer, 0, count)
            }
            check(input.read() == -1)
        }
        check(digest.hex() == descriptor.packageSha256)
        checkCancelled()
    }

    /** Only completed, exact prior first-installs may coexist. No repair of
     * ambiguous records, abandoned stages, unexpected entries or old versions. */
    private fun inspectStableExisting(base: Path, checkCancelled: () -> Unit): List<ModelInstallJournalRecord> {
        val journalDir = base.resolve("model-install-journal")
        val models = base.resolve("models")
        requireSafeOrAbsent(journalDir)
        requireSafeOrAbsent(models)
        val absent = Files.notExists(journalDir, NOFOLLOW_LINKS)
        check(absent == Files.notExists(models, NOFOLLOW_LINKS))
        if (absent) return emptyList()
        requireExistingModelLayout(models)
        val journal = ModelInstallJournalStore(journalDir.toFile())
        val records = journal.readLocalProductInstallRecords(inventory)
        check(records.none { it.modelId == modelId })
        requireExactChildren(models.resolve(".staging"), emptySet())
        requireExactChildren(models.resolve("installed"), records.map { it.modelId }.toSet())
        requireExactChildren(models.resolve("state"), records.filter { it.phase == ModelInstallPhase.READY }
            .map { "${it.modelId}.properties" }.toSet())
        val storage = ModelStorage(models.toFile())
        for (record in records) {
            val expected = when (record.phase) {
                ModelInstallPhase.FILE_VERIFY -> LocalConfirmationJournalEvidence.UNCONFIRMED
                ModelInstallPhase.READY -> LocalConfirmationJournalEvidence.READY_DISK_MATCH
                else -> error("existing local install requires review")
            }
            check(journal.inspectLocalProductConfirmationJournal(inventory, record.modelId, storage, checkCancelled) == expected)
        }
        return records
    }

    private fun requireExactChildren(parent: Path, expected: Set<String>) {
        Files.newDirectoryStream(parent).use { entries ->
            val actual = entries.map { entry ->
                check(!Files.isSymbolicLink(entry))
                entry.fileName.toString()
            }.toSet()
            check(actual == expected)
        }
    }

    private fun installRetained(base: Path, retained: File, checkCancelled: () -> Unit): CoreQaProductInstallEvidence {
        val existing = inspectStableExisting(base, checkCancelled)
        val journalDir = base.resolve("model-install-journal")
        val models = base.resolve("models")
        checkCancelled()
        val journal = ModelInstallJournalStore(journalDir.toFile())
        var prior = journal.beginLocalProductInstall(inventory, modelId, checkCancelled)
        try {
            prior = journal.advanceLocalProductInstall(inventory, prior, ModelInstallPhase.EXTRACT,
                checkCancelled = checkCancelled)
            val storage = ModelStorage(models.toFile())
            forceDirectory(models)
            forceDirectory(base)
            storage.stageVerifiedLocalPackage(snapshot, retained, checkCancelled)
            prior = journal.advanceLocalProductInstall(inventory, prior, ModelInstallPhase.FILE_VERIFY,
                checkCancelled = checkCancelled)
            check(storage.promoteLocalUnconfirmedModel(snapshot, checkCancelled) == LocalUnconfirmedModelLocation.INSTALLED)
            check(journal.readLocalProductInstallRecords(inventory) == (existing + prior).sortedBy { it.operationId })
            return CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED
        } catch (failure: Exception) {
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
        check(cacheRoot == null)
        lease.withVerifiedLocalPackageLease(checkCancelled) { base, _ -> inspectOwnRecord(base, checkCancelled) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CoreQaProductInstallEvidence.REVIEW_REQUIRED
    }

    /** Cached source is temporary: missing or changed package denies readback,
     * never reinstalls or repairs previously committed data. */
    fun inspectUnconfirmedLocalSpeechPackage(checkCancelled: () -> Unit): CoreQaProductInstallEvidence = try {
        lease.withMetadataLease { base, presence ->
            check(presence != CoreQaQuarantinePresence.UNSAFE_ENTRY)
            val part = speechPackagePart(base, create = false)
            check(Files.notExists(importTemporary(part), NOFOLLOW_LINKS))
            verifySpeechPart(part, checkCancelled)
            inspectOwnRecord(base, checkCancelled)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CoreQaProductInstallEvidence.REVIEW_REQUIRED
    }

    private fun inspectOwnRecord(base: Path, checkCancelled: () -> Unit): CoreQaProductInstallEvidence {
        val journalDir = base.resolve("model-install-journal")
        val models = base.resolve("models")
        requireSafeOrAbsent(journalDir)
        requireSafeOrAbsent(models)
        if (Files.notExists(journalDir, NOFOLLOW_LINKS)) {
            check(Files.notExists(models, NOFOLLOW_LINKS))
            return CoreQaProductInstallEvidence.NO_INTENT
        }
        requireExistingModelLayout(models)
        val journal = ModelInstallJournalStore(journalDir.toFile())
        val records = journal.readLocalProductInstallRecords(inventory)
        val own = records.singleOrNull { it.modelId == modelId }
        if (own == null) {
            inspectStableExisting(base, checkCancelled)
            return CoreQaProductInstallEvidence.NO_INTENT
        }
        check(own.phase == ModelInstallPhase.FILE_VERIFY)
        val others = records.filter { it.modelId != modelId }
        val storage = ModelStorage(models.toFile())
        for (record in others) {
            val expected = when (record.phase) {
                ModelInstallPhase.FILE_VERIFY -> LocalConfirmationJournalEvidence.UNCONFIRMED
                ModelInstallPhase.READY -> LocalConfirmationJournalEvidence.READY_DISK_MATCH
                else -> error("existing local install requires review")
            }
            check(journal.inspectLocalProductConfirmationJournal(inventory, record.modelId, storage, checkCancelled) == expected)
        }
        val location = storage.inspectLocalUnconfirmedModel(snapshot, checkCancelled)
        check(location != LocalUnconfirmedModelLocation.ABSENT)
        val stage = if (location == LocalUnconfirmedModelLocation.STAGED)
            setOf("${descriptor.modelId}-${descriptor.revision}-${descriptor.version}") else emptySet()
        requireExactChildren(models.resolve(".staging"), stage)
        requireExactChildren(models.resolve("installed"), (others.map { it.modelId } +
            if (location == LocalUnconfirmedModelLocation.INSTALLED) listOf(modelId) else emptyList()).toSet())
        requireExactChildren(models.resolve("state"), others.filter { it.phase == ModelInstallPhase.READY }
            .map { "${it.modelId}.properties" }.toSet())
        return if (location == LocalUnconfirmedModelLocation.STAGED) CoreQaProductInstallEvidence.VERIFIED_STAGING
            else CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED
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

        /** Exact pinned managed speech identity only; no source or runtime admission. */
        fun fromPinnedLocalSpeechManifest(context: Context, manifest: InputStream,
                                          modelId: String): CoreQaProductInstallTransaction {
            val app = context.applicationContext
            val inventory = manifest.use {
                require(CoreQaPolicy.isCoreQa(app.packageName))
                CoreQaPinnedModelCatalog.readProductInstallSnapshots(it)
            }
            val chosen = requireNotNull(inventory[modelId]).descriptor
            require(chosen.kind != ModelKind.LOCAL_LLM &&
                chosen.sourceType in setOf(ModelSourceType.MANAGED_DOWNLOAD, ModelSourceType.BUILTIN_WITH_OVERRIDE) &&
                chosen.downloadSizeBytes != null && chosen.packageSha256 != null)
            return CoreQaProductInstallTransaction(app.noBackupFilesDir, inventory, modelId, app.cacheDir)
        }

        internal fun forLocalSpeechProductTestFixture(privateRoot: File, cacheRoot: File,
            inventory: Map<String, ModelDescriptorSnapshot>, modelId: String): CoreQaProductInstallTransaction {
            require(inventory.values.all { it.descriptor.modelId.startsWith("cq6-product-install-fixture") &&
                requireNotNull(it.descriptor.downloadSizeBytes) in 1L..(1024L * 1024L) &&
                it.descriptor.packageSha256 != CoreQaPolicy.GEMMA_SHA256 })
            return CoreQaProductInstallTransaction(privateRoot, inventory, modelId, cacheRoot)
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
