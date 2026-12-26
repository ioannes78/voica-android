package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.Properties
import java.util.concurrent.CancellationException

/**
 * R10 host-only metadata transaction foundation. Uses the EXISTING journal
 * directory/schema and R8 private cooperative lease, not a second model store.
 * No production/Activity/startup caller. The only writable phases are REQUESTED,
 * INTERRUPTED and CANCELLED. An intent is NOT verified bytes, an installer,
 * permission to promote, runtime admission, or durable readiness.
 */
internal class CoreQaScopedInstallJournal private constructor(
    private val applicationId: String,
    private val privateRoot: File,
    private val expected: ModelDescriptorSnapshot,
    private val nowMs: () -> Long,
) {
    private val candidate = expected.descriptor.files.single()
    private val lease = CoreQaQuarantineWriter(privateRoot, candidate.sizeBytes, requireNotNull(candidate.sha256))

    /** Explicit inspection only. May create the zero-byte lease, never a journal or model root. */
    fun inspect(): CoreQaInstallRecoveryEvidence = try {
        lease.withMetadataLease { base, quarantine -> inspectLocked(base, quarantine) }
    } catch (_: Exception) {
        CoreQaInstallRecoveryEvidence(applicationId, CoreQaQuarantinePresence.UNSAFE_ENTRY,
            CoreQaRecoveryJournal.UnreadableOrConflicting, CoreQaInstalledObservation.INVALID_OR_UNREADABLE, null)
    }

    /** R11 explicit read-only consistency review. Does not relax the R10 mutation guard. */
    fun inspectStorageReview(checkCancelled: () -> Unit = {}): CoreQaStorageConsistencyReview = try {
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val storage = CoreQaStorageReader(expected).inspect(base, checkCancelled)
            val evidence = CoreQaInstallRecoveryEvidence(applicationId, presence, readStrict(base),
                storage.installed, storage.activation)
            checkCancelled()
            reviewCoreQaPreservation(expected, evidence, integrity, storage)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        val storage = CoreQaStorageObservation.UNKNOWN
        val evidence = CoreQaInstallRecoveryEvidence(applicationId, CoreQaQuarantinePresence.UNSAFE_ENTRY,
            CoreQaRecoveryJournal.UnreadableOrConflicting, storage.installed, storage.activation)
        reviewCoreQaPreservation(expected, evidence, CoreQaQuarantineIntegrity.INVALID_OR_UNREADABLE, storage)
    }

    /** R15 read-only rollback plan; actual pinned deletion remains closed. */
    fun inspectStagingRollback(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): CoreQaStagingRollbackPlan =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val report = inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
            CoreQaStagingRollback(expected).inspectLocked(base, prior, report, checkCancelled)
        }

    /** Explicit synthetic fixture release only. No UI, startup or actual model caller. */
    fun releaseSyntheticStaging(prior: ModelInstallJournalRecord,
        reviewed: CoreQaStagingRollbackPlan, confirmed: Boolean,
        checkCancelled: () -> Unit = {}): CoreQaStagingRollbackReceipt =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val report = inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
            val receipt = CoreQaStagingRollback(expected).releaseSyntheticLocked(base, prior, report,
                reviewed, confirmed, checkCancelled)
            check(readStrict(base) == CoreQaRecoveryJournal.Recorded(prior))
            receipt
        }

    /** One explicit host-only retry, preserving the original terminal record byte for byte. */
    fun beginSyntheticRetry(prior: ModelInstallJournalRecord, confirmed: Boolean,
        checkCancelled: () -> Unit = {}): ModelInstallJournalRecord =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            check(isSyntheticRetryScope() && confirmed && prior.operationId == OPERATION_ID)
            val report = inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
            val plan = CoreQaStagingRollback(expected).inspectLocked(base, prior, report, checkCancelled)
            check(plan.detail == CoreQaStagingDetail.EMPTY_LAYOUT)
            check(coreQaExactlyEmptyModelLayout(base))
            check(Files.notExists(base.resolve(JOURNAL_DIRECTORY).resolve(RETRY_OPERATION_ID + SUFFIX), NOFOLLOW_LINKS))
            val now = maxOf(nowMs(), Math.addExact(prior.updatedAtMs, 1L))
            val retry = ModelInstallJournalRecord(operationId = RETRY_OPERATION_ID, snapshot = expected,
                origin = ModelInstallOrigin.MANUAL, phase = ModelInstallPhase.REQUESTED,
                createdAtMs = now, updatedAtMs = now, attempt = 1, executorGeneration = 2L)
            commitLocked(base, retry, checkCancelled)
        }

    fun copySyntheticRetry(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): CoreQaStagingCopyReceipt =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            check(isSyntheticRetryScope() && prior.operationId == RETRY_OPERATION_ID)
            val evidence = stagingEvidenceLocked(base, presence, prior, checkCancelled)
            CoreQaStagingTransfer(expected).copyLocked(base, prior, evidence, integrity, checkCancelled)
        }

    private fun isSyntheticRetryScope(): Boolean =
        expected.descriptor.modelId.startsWith("coreqa-host-r13-") &&
            candidate.sizeBytes in 1L..(4L * 1024 * 1024) && candidate.sha256 != CoreQaPolicy.GEMMA_SHA256

    private fun stagingEvidenceLocked(base: Path, presence: CoreQaQuarantinePresence,
        prior: ModelInstallJournalRecord, checkCancelled: () -> Unit): CoreQaInstallRecoveryEvidence {
        if (prior.operationId != RETRY_OPERATION_ID) return inspectLocked(base, presence)
        check(isSyntheticRetryScope())
        val storage = CoreQaStorageReader(expected).inspect(base, checkCancelled)
        return CoreQaInstallRecoveryEvidence(applicationId, presence, readStrict(base), storage.installed, storage.activation)
    }

    /** R17 review only; no runtime authorization or actual pinned mutation. */
    fun inspectPromotion(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): CoreQaPromotionPlan =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val report = inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
            CoreQaStagingPromotion(expected).inspectLocked(base, prior, report, checkCancelled)
        }

    /** Explicit synthetic promotion only; journal intent and original quarantine retained. */
    fun promoteSyntheticStaging(prior: ModelInstallJournalRecord,
        reviewed: CoreQaPromotionPlan, confirmed: Boolean,
        checkCancelled: () -> Unit = {}): CoreQaPromotionReceipt =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val report = inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
            val receipt = CoreQaStagingPromotion(expected).promoteSyntheticLocked(base, prior, report,
                reviewed, confirmed, checkCancelled)
            check(readStrict(base) == CoreQaRecoveryJournal.Recorded(prior))
            receipt
        }

    /** Read-only post-move verification, with activation explicitly denied. */
    fun inspectPromotionPreflight(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): CoreQaPromotionPreflight =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            promotionPreflightLocked(base, presence, integrity, prior, checkCancelled)
        }

    private fun promotionPreflightLocked(base: Path, presence: CoreQaQuarantinePresence,
        integrity: CoreQaQuarantineIntegrity, prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit): CoreQaPromotionPreflight {
        val storage = CoreQaStorageReader(expected).inspect(base, checkCancelled)
        val evidence = CoreQaInstallRecoveryEvidence(applicationId, presence, readStrict(base),
            storage.installed, storage.activation)
        val review = reviewCoreQaPreservation(expected, evidence, integrity, storage)
        return CoreQaStagingPromotion(expected).preflightLocked(base, prior, review, checkCancelled)
    }

    /** R18 synthetic-only handoff; same storage lease until fake close completes. */
    fun exerciseSyntheticCpuLifecycle(prior: ModelInstallJournalRecord,
        config: io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig,
        confirmed: Boolean, environment: () -> CoreQaCpuEnvironment,
        openFake: () -> CoreQaSyntheticCpuSession,
        checkCancelled: () -> Unit = {}): CoreQaCpuReview =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            check(isSyntheticRetryScope() && confirmed) { "CoreQA real CPU admission closed" }
            val preflight = promotionPreflightLocked(base, presence, integrity, prior, checkCancelled)
            check(!preflight.activationAllowed)
            val reviewed = CoreQaCpuRuntimeReview.evaluate(config, environment())
            checkCancelled()
            openFake().use { session ->
                checkCancelled()
                // Acquire then refresh resource observations before even fake work.
                check(CoreQaCpuRuntimeReview.evaluate(config, environment()) == reviewed)
                checkCancelled()
                session.review()
                checkCancelled()
            }
            // No return of an open handle; cancellation/close failure propagates.
            checkCancelled()
            check(promotionPreflightLocked(base, presence, integrity, prior, checkCancelled) == preflight)
            reviewed
        }

    /** Explicit recovery readback; never called from startup or a worker. */
    fun inspectStagingRecovery(checkCancelled: () -> Unit = {}): CoreQaStagingRecoveryReview =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
        }

    private fun inspectStagingRecoveryLocked(base: Path, presence: CoreQaQuarantinePresence,
        integrity: CoreQaQuarantineIntegrity, checkCancelled: () -> Unit): CoreQaStagingRecoveryReview {
        val reader = CoreQaStorageReader(expected)
        val storage = reader.inspect(base, checkCancelled)
        val evidence = CoreQaInstallRecoveryEvidence(applicationId, presence, readStrict(base),
            storage.installed, storage.activation)
        val consistency = reviewCoreQaPreservation(expected, evidence, integrity, storage)
        val detail = reader.inspectStagingDetail(base, checkCancelled)
        checkCancelled()
        return CoreQaStagingRecoveryReview(consistency, detail)
    }

    /**
     * R14 explicit journal-only reconciliation after an R13 staging attempt.
     * Never retry, delete, resume, promote or clear protected storage. Existing
     * R10 methods still reject all pre-existing model roots. Only this separate
     * path accepts a strictly understood empty/staging layout with reverified
     * quarantine and exact compare-and-set record.
     */
    fun markStagingInterrupted(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): ModelInstallJournalRecord =
        reconcileStaging(prior, ModelInstallPhase.INTERRUPTED, checkCancelled)

    fun cancelInterruptedStaging(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): ModelInstallJournalRecord =
        reconcileStaging(prior, ModelInstallPhase.CANCELLED, checkCancelled)

    private fun reconcileStaging(prior: ModelInstallJournalRecord, next: ModelInstallPhase,
        checkCancelled: () -> Unit): ModelInstallJournalRecord =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val report = inspectStagingRecoveryLocked(base, presence, integrity, checkCancelled)
            check(report.permitsMetadataReconciliation &&
                report.consistency.evidence.journal == CoreQaRecoveryJournal.Recorded(prior) &&
                ((prior.phase == ModelInstallPhase.REQUESTED && next == ModelInstallPhase.INTERRUPTED) ||
                    (prior.phase == ModelInstallPhase.INTERRUPTED && next == ModelInstallPhase.CANCELLED))) {
                "CoreQA staged intent recovery denied; preserve all data"
            }
            val updated = prior.copy(
                phase = next,
                requiresUserResume = next == ModelInstallPhase.INTERRUPTED,
                cancelRequested = next == ModelInstallPhase.CANCELLED,
                updatedAtMs = maxOf(nowMs(), Math.addExact(prior.updatedAtMs, 1L)),
            )
            // Existing R10 force/atomic move/strict readback transaction. No
            // cancellation after a possible move is represented as rollback.
            commitLocked(base, updated, checkCancelled)
        }

    /**
     * R13 read-only staging budget review, under the exact pin and durable
     * intent CAS. No real data-copy entry; not a reservation or install permit.
     */
    fun inspectStagingBudget(prior: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): CoreQaStagingBudget =
        lease.withIntegrityReviewLease(checkCancelled) { base, presence, integrity ->
            val evidence = stagingEvidenceLocked(base, presence, prior, checkCancelled)
            CoreQaStagingTransfer(expected).inspectBudgetLocked(base, prior, evidence, integrity, checkCancelled)
        }

    /**
     * Host review intent only. Occupied regular quarantine is still untrusted.
     * No readback of model bytes or promotion. A pre-existing model storage root
     * (even empty) is out of scope and requires a separate audited adapter.
     */
    fun beginIntent(checkCancelled: () -> Unit = {}): ModelInstallJournalRecord =
        lease.withMetadataLease { base, quarantine ->
            checkCancelled()
            val evidence = inspectLocked(base, quarantine)
            checkReviewScope(evidence)
            check(evidence.journal == CoreQaRecoveryJournal.Absent) { "CoreQA journal is not empty" }
            val now = nowMs()
            check(now >= 0L)
            val record = ModelInstallJournalRecord(
                operationId = OPERATION_ID,
                snapshot = expected,
                origin = ModelInstallOrigin.MANUAL,
                phase = ModelInstallPhase.REQUESTED,
                createdAtMs = now,
                updatedAtMs = now,
            )
            commitLocked(base, record, checkCancelled)
        }

    /** Journal-only terminal/interrupted evidence; no automatic resume, deletion or rollback. */
    fun markInterrupted(expectedRecord: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): ModelInstallJournalRecord =
        transition(expectedRecord, ModelInstallPhase.INTERRUPTED, checkCancelled)

    fun markCancelled(expectedRecord: ModelInstallJournalRecord,
        checkCancelled: () -> Unit = {}): ModelInstallJournalRecord =
        transition(expectedRecord, ModelInstallPhase.CANCELLED, checkCancelled)

    private fun transition(
        prior: ModelInstallJournalRecord,
        next: ModelInstallPhase,
        checkCancelled: () -> Unit,
    ): ModelInstallJournalRecord = lease.withMetadataLease { base, quarantine ->
        checkCancelled()
        val evidence = inspectLocked(base, quarantine)
        checkReviewScope(evidence)
        val actual = (evidence.journal as? CoreQaRecoveryJournal.Recorded)?.record
        check(actual == prior) { "CoreQA stale or missing journal" }
        check(prior.operationId == OPERATION_ID && prior.snapshot == expected &&
            prior.origin == ModelInstallOrigin.MANUAL && prior.executorKind == ModelInstallExecutorKind.NONE &&
            prior.downloadedBytes == 0L && prior.totalBytes == expected.descriptor.downloadSizeBytes &&
            prior.attempt == 0 && prior.executorGeneration == 1L &&
            prior.lastFailureCode == null && prior.lastFailureMessage == null &&
            !prior.cancelRequested && prior.createdAtMs >= 0L && prior.updatedAtMs >= prior.createdAtMs) {
            "CoreQA journal is not this scoped intent"
        }
        check((prior.phase == ModelInstallPhase.REQUESTED && !prior.requiresUserResume) ||
            (prior.phase == ModelInstallPhase.INTERRUPTED && prior.requiresUserResume &&
                next == ModelInstallPhase.CANCELLED)) { "CoreQA journal transition denied" }
        val updated = prior.copy(
            phase = next,
            requiresUserResume = next == ModelInstallPhase.INTERRUPTED,
            cancelRequested = next == ModelInstallPhase.CANCELLED,
            updatedAtMs = maxOf(nowMs(), Math.addExact(prior.updatedAtMs, 1L)),
        )
        commitLocked(base, updated, checkCancelled)
    }

    private fun checkReviewScope(evidence: CoreQaInstallRecoveryEvidence) {
        check(evidence.quarantine == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT &&
            evidence.installed == CoreQaInstalledObservation.ABSENT && evidence.activation == EMPTY_ACTIVATION) {
            "CoreQA review scope is not clean and occupied"
        }
        check(evidence.journal != CoreQaRecoveryJournal.UnreadableOrConflicting) {
            "CoreQA journal unreadable or conflicting"
        }
    }

    private fun inspectLocked(base: Path, quarantine: CoreQaQuarantinePresence): CoreQaInstallRecoveryEvidence {
        val modelsAbsent = Files.notExists(base.resolve("models"), NOFOLLOW_LINKS)
        return CoreQaInstallRecoveryEvidence(applicationId, quarantine, readStrict(base),
            if (modelsAbsent) CoreQaInstalledObservation.ABSENT else CoreQaInstalledObservation.INVALID_OR_UNREADABLE,
            if (modelsAbsent) EMPTY_ACTIVATION else null)
    }

    /**
     * Unlike legacy readAll(), never hide malformed records, extra records, unknown
     * entries or abandoned temp files. Zero or one canonical journal; only a validated synthetic retry pair may coexist.
     * No symlinks, bounded bytes, reject duplicate and unrecognized properties.
     */
    private fun readStrict(base: Path): CoreQaRecoveryJournal = try {
        val directory = base.resolve(JOURNAL_DIRECTORY)
        if (Files.notExists(directory, NOFOLLOW_LINKS)) CoreQaRecoveryJournal.Absent else {
            check(Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath() == directory)
            val records = mutableListOf<ModelInstallJournalRecord>()
            Files.newDirectoryStream(directory).use { entries ->
                for (entry in entries) {
                    check(records.size < 2)
                    records.add(readStrictRecord(entry))
                }
            }
            when (records.size) {
                0 -> CoreQaRecoveryJournal.Absent
                1 -> CoreQaRecoveryJournal.Recorded(records.single().also { check(it.operationId != RETRY_OPERATION_ID) })
                else -> {
                    check(isSyntheticRetryScope())
                    val original = records.single { it.operationId == OPERATION_ID }
                    val retry = records.single { it.operationId == RETRY_OPERATION_ID }
                    check(isCoreQaScopedRecord(expected, original) && isCoreQaScopedRecord(expected, retry) &&
                        original.phase == ModelInstallPhase.CANCELLED && retry.createdAtMs > original.updatedAtMs)
                    CoreQaRecoveryJournal.Recorded(retry)
                }
            }
        }
    } catch (_: Exception) {
        CoreQaRecoveryJournal.UnreadableOrConflicting
    }

    private fun readStrictRecord(entry: Path): ModelInstallJournalRecord {
        check(entry.fileName.toString().endsWith(SUFFIX))
        check(Files.isRegularFile(entry, NOFOLLOW_LINKS))
        check(Files.size(entry) in 1L..MAX_BYTES.toLong())
        val properties = object : Properties() {
            override fun put(key: Any, value: Any): Any? {
                check(!containsKey(key)) { "CoreQA duplicate journal property" }
                return super.put(key, value)
            }
        }
        ByteArrayInputStream(readBounded(entry)).use(properties::load)
        val record = ModelInstallJournalCodec.decode(properties)
        check(entry.fileName.toString() == record.operationId + SUFFIX)
        check(ModelInstallJournalCodec.encode(record) == properties)
        return record
    }

    private fun readBounded(entry: Path): ByteArray {
        val out = ByteArrayOutputStream()
        Files.newInputStream(entry, READ, NOFOLLOW_LINKS).use { input ->
            val buffer = ByteArray(4096)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                check(count > 0 && count <= MAX_BYTES - out.size()) { "CoreQA journal exceeds bound" }
                out.write(buffer, 0, count)
            }
        }
        return out.toByteArray()
    }

    /**
     * Same-directory create-new temporary, force data, atomic move only, force
     * directory, then strict readback. Never truncate the prior committed record.
     * Before-commit cancellation removes only this call's temp; after a possible
     * move, failure is uncertain and the target is preserved for manual review.
     */
    private fun commitLocked(base: Path, record: ModelInstallJournalRecord,
        checkCancelled: () -> Unit): ModelInstallJournalRecord {
        val directory = base.resolve(JOURNAL_DIRECTORY)
        if (Files.notExists(directory, NOFOLLOW_LINKS)) {
            Files.createDirectory(directory)
            forceDirectory(base)
        }
        check(Files.isDirectory(directory, NOFOLLOW_LINKS) && directory.toRealPath() == directory)
        check(record.operationId in setOf(OPERATION_ID, RETRY_OPERATION_ID))
        val target = directory.resolve(record.operationId + SUFFIX)
        val temporary = directory.resolve(record.operationId + SUFFIX + ".tmp")
        val creatingRetry = record.operationId == RETRY_OPERATION_ID && record.phase == ModelInstallPhase.REQUESTED
        if (creatingRetry) check(Files.notExists(target, NOFOLLOW_LINKS))
        val raw = ByteArrayOutputStream().apply {
            ModelInstallJournalCodec.encode(record).store(this, "CoreQA local review intent")
        }.toByteArray()
        check(raw.size in 1..MAX_BYTES)
        var created = false
        try {
            checkCancelled()
            FileChannel.open(temporary, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                created = true
                val buffer = ByteBuffer.wrap(raw)
                while (buffer.hasRemaining()) check(channel.write(buffer) > 0)
                channel.force(true)
            }
            checkCancelled()
            if (creatingRetry) {
                check(Files.notExists(target, NOFOLLOW_LINKS))
                Files.move(temporary, target, ATOMIC_MOVE)
            } else Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
            created = false
            forceDirectory(directory)
            check((readStrict(base) as? CoreQaRecoveryJournal.Recorded)?.record == record) {
                "CoreQA journal readback failed"
            }
            return record
        } catch (failure: Throwable) {
            if (created) {
                try {
                    if (Files.deleteIfExists(temporary)) forceDirectory(directory)
                } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            }
            throw failure
        }
    }

    private fun forceDirectory(directory: Path) {
        // No silent non-atomic/no-fsync fallback. Android support is not established.
        FileChannel.open(directory, READ, NOFOLLOW_LINKS).use { it.force(true) }
    }

    companion object {
        internal const val OPERATION_ID = "coreqa-local-pinned-v1"
        internal const val RETRY_OPERATION_ID = "$OPERATION_ID-retry-1"
        private const val JOURNAL_DIRECTORY = "model-install-journal"
        private const val SUFFIX = ".properties"
        private const val MAX_BYTES = 128 * 1024
        private val EMPTY_ACTIVATION = ModelActivationState(null, null, null, null)

        /** Distinct host fixture only; not a product identity or actual weights entrance. */
        internal fun forSyntheticRecoveryFixture(privateRoot: File, expected: ModelDescriptorSnapshot,
            nowMs: () -> Long = System::currentTimeMillis): CoreQaScopedInstallJournal {
            val descriptor = expected.descriptor
            val file = descriptor.files.single()
            require(descriptor.modelId.startsWith("coreqa-host-r13-") &&
                file.sizeBytes in 1L..(4L * 1024 * 1024) &&
                file.sha256 != CoreQaPolicy.GEMMA_SHA256)
            // Validate the same single-file data-copy contract without touching files.
            CoreQaStagingTransfer(expected)
            return CoreQaScopedInstallJournal(CoreQaPolicy.PACKAGE, privateRoot, expected, nowMs)
        }

        fun fromPinnedManifest(applicationId: String, privateRoot: File, manifest: InputStream,
            nowMs: () -> Long = System::currentTimeMillis): CoreQaScopedInstallJournal {
            val snapshot = manifest.use {
                require(CoreQaPolicy.isCoreQa(applicationId))
                CoreQaPinnedModelCatalog.readInstallReviewSnapshot(it)
            }
            return CoreQaScopedInstallJournal(applicationId, privateRoot, snapshot, nowMs)
        }
    }
}
