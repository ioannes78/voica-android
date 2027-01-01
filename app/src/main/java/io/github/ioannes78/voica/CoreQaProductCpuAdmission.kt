package io.github.ioannes78.voica

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.StatFs
import io.github.ioannes78.voica.localllm.AndroidLocalLlmResourceProbe
import io.github.ioannes78.voica.localllm.LiteRtLmRuntimeContract
import io.github.ioannes78.voica.localllm.LocalLlmBackend
import io.github.ioannes78.voica.localllm.LocalLlmBackendPolicy
import io.github.ioannes78.voica.localllm.LocalLlmBackendResolver
import io.github.ioannes78.voica.localllm.LocalLlmResourceGate
import io.github.ioannes78.voica.localllm.LocalLlmResourceSnapshot
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeState
import io.github.ioannes78.voica.localllm.LocalLlmThermalLevel
import io.github.ioannes78.voica.model.CpuCandidateValidationObservation
import io.github.ioannes78.voica.model.CpuCandidateValidationCoverage
import io.github.ioannes78.voica.model.CpuCandidateBackendSelection
import io.github.ioannes78.voica.model.CpuCandidateCloseObservation
import io.github.ioannes78.voica.model.Stage16BCandidateRuntimes
import io.github.ioannes78.voica.sherpa.SherpaRuntime
import io.github.ioannes78.voica.model.ActiveModel
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelEnvironment
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelPunctuationMode
import io.github.ioannes78.voica.model.ModelSourceType
import io.github.ioannes78.voica.model.ModelUseRegistry
import io.github.ioannes78.voica.model.SpeakerModelRole
import io.github.ioannes78.voica.model.compatibilityWith
import java.io.InputStream

internal enum class CoreQaCpuTask { FILE_ASR, DIARIZATION, STRUCTURED_SUMMARY, MODEL_VALIDATION }
internal enum class CoreQaHeavyOwnerState { IDLE, BUSY, UNKNOWN, POISONED }
internal enum class CoreQaPriorSafetyState { CLEAR, BLOCKED, UNKNOWN }
internal enum class CoreQaRuntimeModelEvidence { VERIFIED_UNCONFIRMED, VERIFIED_READY, VERIFIED_BUILTIN }

/** Caller observations are not authorization or a native validation receipt. */
internal data class CoreQaProductCpuObservation(
    val environment: ModelEnvironment,
    val packagedAbi: String,
    val resources: LocalLlmResourceSnapshot,
    val usablePrivateBytes: Long,
    val audio: CoreQaHeavyOwnerState,
    val speech: CoreQaHeavyOwnerState,
    val llm: LocalLlmRuntimeState,
    val historicalSafety: CoreQaPriorSafetyState,
    val modelEvidence: Map<String, CoreQaRuntimeModelEvidence>,
)

internal data class CoreQaProductCpuRequest(
    val task: CoreQaCpuTask,
    val taskId: String,
    val modelIds: List<String>,
    val effectiveSummaryConfig: LocalLlmRuntimeConfig? = null,
    val fileAsrSelection: CoreQaFileAsrSelection? = null,
)

/** Matched coverage only; it cannot release a protected owner or authorize confirmation. */
internal data class CoreQaProductCpuValidationReview(val modelIds: List<String>) {
    val requiresIndependentNativeRelease: Boolean get() = true
    val allowsConfirmation: Boolean get() = false
}

internal data class CoreQaProductCpuBudget(val minimumAvailableMemoryBytes: Long, val minimumPrivateFreeBytes: Long) {
    // A resource result never opens a native/runtime gate in this code build.
    val executionAllowed: Boolean get() = false
}

/** Android-side read-only resource inputs, not model readiness or native ABI evidence. */
internal data class CoreQaProductCpuDeviceResources(
    val processAbi: String,
    val sdkInt: Int,
    val resources: LocalLlmResourceSnapshot,
    val usablePrivateBytes: Long,
)

/** Future explicit admission adapter, never called by startup or workers.
 * Reuse AndroidLocalLlmResourceProbe; only the exact private storage root.
 * Packaged runtime ABI/version and prior owner state still need independent evidence. */
internal fun readProductCpuDeviceResources(context: Context): CoreQaProductCpuDeviceResources {
    val app = context.applicationContext
    require(CoreQaPolicy.isCoreQa(app.packageName))
    val root = app.noBackupFilesDir
    check(root.isDirectory && root.canonicalFile.isDirectory)
    val arch = System.getProperty("os.arch")
    check(Process.is64Bit() && arch in setOf("aarch64", "arm64") &&
        "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS)
    return CoreQaProductCpuDeviceResources(
        processAbi = "arm64-v8a",
        sdkInt = Build.VERSION.SDK_INT,
        resources = AndroidLocalLlmResourceProbe(app).snapshot(),
        usablePrivateBytes = StatFs(root.path).availableBytes,
    )
}

/**
 * A4 product policy and shared logical ownership, distinct from historical R18
 * host-only review. Reuses existing model compatibility, CPU resolver, resource
 * gate and OfflineAiTaskAdmission. No engine, native callback, actual model
 * path or authorization is exposed. Future adapter must obtain fresh real
 * observations and independently authorized CPU execution, not infer consent
 * from a passing budget or the durable model state.
 */
internal class CoreQaProductCpuAdmission private constructor(
    private val inventory: Map<String, ModelDescriptorSnapshot>,
    private val arbiter: CoreQaProductHeavyArbiter,
) {
    fun reviewProductCpuBudget(request: CoreQaProductCpuRequest, observed: CoreQaProductCpuObservation): CoreQaProductCpuBudget {
        require(request.taskId.isNotBlank() && request.modelIds.isNotEmpty() &&
            request.modelIds.size == request.modelIds.toSet().size)
        val models = request.modelIds.map { requireNotNull(inventory[it]).descriptor }
        check(models.all { !it.deprecated && it.installedSizeBytes > 0L })
        val kinds = models.map { it.kind }
        val gemma = STAGE17_GEMMA_4_E2B_CANDIDATE_ID
        when (request.task) {
            CoreQaCpuTask.FILE_ASR -> {
                check(kinds.count { it in ASR_KINDS } == 1 && kinds.count { it == ModelKind.VAD } == 1)
                check(kinds.all { it in ASR_KINDS || it == ModelKind.VAD || it == ModelKind.PUNCTUATION })
                check(kinds.count { it == ModelKind.PUNCTUATION } <= 1)
                val plan = request.fileAsrSelection
                if (plan != null) {
                    check(request.modelIds == plan.requiredModelIds())
                } else {
                    // Metadata-only policy review, not the storage-backed product task.
                    val asr = models.single { it.kind in ASR_KINDS }
                    if (asr.capabilities.punctuationMode == ModelPunctuationMode.EXTERNAL)
                        check(kinds.count { it == ModelKind.PUNCTUATION } == 1)
                }
            }
            CoreQaCpuTask.DIARIZATION -> {
                check(kinds.size == 3 && kinds.count { it == ModelKind.VAD } == 1 &&
                    models.count { it.kind == ModelKind.SPEAKER && it.speakerRole == SpeakerModelRole.DIARIZATION_SEGMENTATION } == 1 &&
                    models.count { it.kind == ModelKind.SPEAKER && it.speakerRole == SpeakerModelRole.EMBEDDING } == 1)
            }
            CoreQaCpuTask.STRUCTURED_SUMMARY -> {
                check(request.modelIds == listOf(gemma))
                val config = requireNotNull(request.effectiveSummaryConfig)
                // Accept only the frozen effective CPU config, after the existing
                // structured-summary AUTO containment; never modify that contract.
                check(config.backendPolicy == LocalLlmBackendPolicy.CPU && !config.speculativeDecoding &&
                    config.maxNumTokens == 4_000 && config.maxOutputTokens == 1_024 &&
                    config.topK == 64 && config.topP == 0.95 && config.temperature == 1.0 &&
                    !config.responseJsonSchema.isNullOrBlank())
            }
            CoreQaCpuTask.MODEL_VALIDATION -> {
                check(models.size == 1 || models.size == 2)
                if (models.size == 1) {
                    check(models.single().speakerRole != SpeakerModelRole.DIARIZATION_SEGMENTATION) {
                        "segmentation requires the existing diarization bundle"
                    }
                } else {
                    check(models[0].kind == ModelKind.SPEAKER &&
                        models[0].speakerRole == SpeakerModelRole.DIARIZATION_SEGMENTATION &&
                        models[1].kind == ModelKind.SPEAKER && models[1].speakerRole == SpeakerModelRole.EMBEDDING &&
                        models.all { it.runtimeId == SherpaRuntime.RUNTIME_ID })
                }
            }
        }
        if (request.task != CoreQaCpuTask.STRUCTURED_SUMMARY) check(request.effectiveSummaryConfig == null)
        if (request.task != CoreQaCpuTask.FILE_ASR) check(request.fileAsrSelection == null)
        val requiredEvidence = if (request.task == CoreQaCpuTask.MODEL_VALIDATION)
            CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED else CoreQaRuntimeModelEvidence.VERIFIED_READY
        check(models.all { model ->
            observed.modelEvidence[model.modelId] == requiredEvidence ||
                (request.task == CoreQaCpuTask.MODEL_VALIDATION && models.size == 2 &&
                    model.modelId == models[1].modelId && observed.modelEvidence[model.modelId] == CoreQaRuntimeModelEvidence.VERIFIED_READY) ||
                (request.task != CoreQaCpuTask.MODEL_VALIDATION &&
                    observed.modelEvidence[model.modelId] == CoreQaRuntimeModelEvidence.VERIFIED_BUILTIN &&
                    model.sourceType in setOf(ModelSourceType.BUILTIN, ModelSourceType.BUILTIN_WITH_OVERRIDE))
        })
        check(observed.environment.abi == "arm64-v8a" && observed.packagedAbi == "arm64-v8a" &&
            observed.environment.appVersionCode == 97)
        check(models.all { "arm64-v8a" in it.abis && it.compatibilityWith(observed.environment).compatible })
        if (gemma in request.modelIds) {
            check(observed.environment.runtimeVersionFor(LiteRtLmRuntimeContract.RUNTIME_ID) == "0.18.0")
        }
        check(observed.historicalSafety == CoreQaPriorSafetyState.CLEAR &&
            observed.audio == CoreQaHeavyOwnerState.IDLE && observed.speech == CoreQaHeavyOwnerState.IDLE &&
            observed.llm == LocalLlmRuntimeState.IDLE) { "heavy owner or prior safety state unavailable" }
        val r = observed.resources
        check(r.totalMemoryBytes > 0L && r.availableMemoryBytes <= r.totalMemoryBytes &&
            r.lowMemoryThresholdBytes in 1L until r.totalMemoryBytes && !r.lowMemory &&
            r.thermalLevel in setOf(LocalLlmThermalLevel.NONE, LocalLlmThermalLevel.LIGHT, LocalLlmThermalLevel.MODERATE))
        val required = models.fold(r.lowMemoryThresholdBytes) { bytes, model ->
            // Provisional conservative sum: model size + margin or published
            // peak estimate, whichever is larger. NOT a certified device PSS.
            val margin = maxOf(if (model.modelId == gemma) 512L * MIB else 128L * MIB, model.installedSizeBytes / 2L)
            val floor = maxOf(Math.addExact(model.installedSizeBytes, margin), model.estimatedPeakRamBytes ?: 0L)
            Math.addExact(bytes, floor)
        }
        val storageFloor = maxOf(128L * MIB, models.maxOf { it.installedSizeBytes } / 10L)
        check(r.availableMemoryBytes >= required && observed.usablePrivateBytes >= storageFloor)
        val decision = LocalLlmResourceGate().evaluate(r)
        check(decision.cpuAllowed)
        val resolution = LocalLlmBackendResolver().resolve(LocalLlmBackendPolicy.CPU, decision).single()
        check(resolution.resolvedBackend == LocalLlmBackend.CPU && !resolution.fallbackAttempted)
        return CoreQaProductCpuBudget(required, storageFloor)
    }

    /**
     * Classify the concrete runtime's observation against exact pinned
     * descriptors and packaged runtime contract. A matched observation is
     * NOT release evidence, authorization, or a trusted worker receipt.
     */
    fun reviewProductCpuValidationObservation(
        request: CoreQaProductCpuRequest,
        observation: CpuCandidateValidationObservation,
    ): CoreQaProductCpuValidationReview {
        check(request.task == CoreQaCpuTask.MODEL_VALIDATION && request.taskId.isNotBlank())
        val descriptors = request.modelIds.map { requireNotNull(inventory[it]).descriptor }
        check(descriptors == observation.descriptors && descriptors.isNotEmpty())
        check(observation.closeObservation == CpuCandidateCloseObservation.CLOSE_CALLS_RETURNED)
        val runtime = observation.runtimeId
        val expected = when (runtime) {
            LiteRtLmRuntimeContract.RUNTIME_ID -> {
                check(descriptors.size == 1 && descriptors.single().modelId == STAGE17_GEMMA_4_E2B_CANDIDATE_ID)
                Triple(LiteRtLmRuntimeContract.RUNTIME_VERSION, CpuCandidateValidationCoverage.CONVERSATION_INITIALIZATION,
                    CpuCandidateBackendSelection.EXPLICIT_CPU)
            }
            Stage16BCandidateRuntimes.FSMN_VAD_ID -> {
                check(descriptors.size == 1 && descriptors.single().kind == ModelKind.VAD)
                Triple(Stage16BCandidateRuntimes.FSMN_VAD_VERSION, CpuCandidateValidationCoverage.BOUNDED_INFERENCE,
                    CpuCandidateBackendSelection.ORT_DEFAULT_CPU)
            }
            SherpaRuntime.RUNTIME_ID -> {
                val coverage = if (descriptors.size == 2) {
                    check(descriptors[0].speakerRole == SpeakerModelRole.DIARIZATION_SEGMENTATION &&
                        descriptors[1].speakerRole == SpeakerModelRole.EMBEDDING)
                    CpuCandidateValidationCoverage.DIARIZATION_BUNDLE_INFERENCE
                } else {
                    check(descriptors.size == 1 &&
                        descriptors.single().speakerRole != SpeakerModelRole.DIARIZATION_SEGMENTATION)
                    CpuCandidateValidationCoverage.BOUNDED_INFERENCE
                }
                Triple(SherpaRuntime.RUNTIME_VERSION, coverage, CpuCandidateBackendSelection.EXPLICIT_CPU)
            }
            else -> error("unsupported CPU validation runtime")
        }
        check(observation.packagedRuntimeVersion == expected.first && observation.coverage == expected.second &&
            observation.backend == expected.third && !observation.confirmsNativeRelease && !observation.authorizesConfirmation)
        return CoreQaProductCpuValidationReview(request.modelIds.toList())
    }

    /** Acquire process-wide logical ownership then take a fresh resource observation.
     * No native execution capability and no automatic waiting/preemption. */
    fun reserveProductCpuTask(request: CoreQaProductCpuRequest, observe: () -> CoreQaProductCpuObservation): CoreQaProductHeavyArbiter.Reservation? {
        val fixed = request.copy(modelIds = request.modelIds.toList())
        val lease = arbiter.reserve(fixed) ?: return null
        try {
            reviewProductCpuBudget(fixed, observe())
            return lease
        } catch (failure: Throwable) {
            arbiter.releaseUnused(lease)
            throw failure
        }
    }

    /**
     * Actual storage-backed resource review, not the caller-supplied metadata
     * path used by policy tests. Any incoming modelEvidence is replaced by
     * freshly verified disk/builtin evidence under the shared storage lease.
     * No native run or actual execution permit; future runtime adapter must
     * acquire evidence again before opening a model and hold a usage lease.
     */
    fun reserveProductCpuTaskFromStorage(
        request: CoreQaProductCpuRequest,
        privateRoot: java.io.File,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        observe: () -> CoreQaProductCpuObservation,
    ): CoreQaProductHeavyArbiter.Reservation? {
        val fixed = request.copy(modelIds = request.modelIds.toList())
        if (fixed.task == CoreQaCpuTask.FILE_ASR) requireNotNull(fixed.fileAsrSelection)
        // Acquire logical task first, so concurrent contenders do not hash
        // multi-GB models. No wait/preempt. Recheck resources under the disk lease.
        val reservation = arbiter.reserve(fixed) ?: return null
        try {
            CoreQaProductModelEvidenceReader(inventory, privateRoot).withVerifiedProductModelEvidence(
                fixed.modelIds, openBuiltinAsset, checkCancelled,
            ) { evidence ->
                reviewProductCpuBudget(fixed, observe().copy(modelEvidence = evidence))
                checkCancelled()
            }
            return reservation
        } catch (failure: Throwable) {
            arbiter.releaseUnused(reservation)
            throw failure
        }
    }

    /**
     * Protected product task scope: single heavy owner, exact evidence and
     * existing per-model usage registry plus the same stable OS lock. All
     * remain held until explicit no-open cancellation or confirmed release.
     * No engine/model handle, permission or native call is provided.
     */
    fun reserveProtectedProductCpuTask(
        request: CoreQaProductCpuRequest,
        privateRoot: java.io.File,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        observe: () -> CoreQaProductCpuObservation,
    ): CoreQaProtectedCpuTask? {
        val fixed = request.copy(modelIds = request.modelIds.toList())
        if (fixed.task == CoreQaCpuTask.FILE_ASR) requireNotNull(fixed.fileAsrSelection)
        val reservation = arbiter.reserve(fixed) ?: return null
        var protection: CoreQaProtectedModelUse? = null
        try {
            val acquired = CoreQaProductModelEvidenceReader(inventory, privateRoot).acquireVerifiedProductModelUse(
                fixed.modelIds, openBuiltinAsset, checkCancelled, arbiter.modelUseRegistry,
            )
            protection = acquired
            arbiter.attachProtection(reservation, acquired)
            reviewProductCpuBudget(fixed, observe().copy(modelEvidence = acquired.evidence))
            checkCancelled()
            return CoreQaProtectedCpuTask(arbiter, reservation, acquired)
        } catch (failure: Throwable) {
            if (failure is CoreQaProductStorageReleaseUnconfirmed) {
                arbiter.poisonProtected(reservation, protection)
                throw failure
            }
            try {
                protection?.close()
            } catch (closeFailure: Throwable) {
                arbiter.poisonProtected(reservation, protection)
                throw CoreQaProductStorageReleaseUnconfirmed(closeFailure).also { it.addSuppressed(failure) }
            }
            check(arbiter.releaseUnused(reservation))
            throw failure
        }
    }

    /** B4: one prepared file request is bound to the actual protected
     * ready/builtin model set. No runnable handle, database write or native
     * ownership attempt. Caller still needs separately authorized execution.
     */
    suspend fun reservePreparedFileAsrTask(
        prepared: CoreQaPreparedFileTranscription,
        privateRoot: java.io.File,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        observe: () -> CoreQaProductCpuObservation,
    ): CoreQaProtectedCpuTask? {
        prepared.requirePinnedPreparedFilePlan(inventory)
        prepared.input.requireCurrent()
        checkCancelled()
        val scope = reserveProtectedProductCpuTask(
            prepared.cpuRequest, privateRoot, openBuiltinAsset, checkCancelled, observe,
        ) ?: return null
        try {
            scope.requirePreparedFileModelBinding(prepared.cpuRequest, prepared.modelMetadata.all)
            prepared.input.requireCurrent()
            checkCancelled()
            return scope
        } catch (failure: Throwable) {
            try {
                check(cancelUnusedProtectedCpuTask(scope))
            } catch (closeFailure: Throwable) {
                if (closeFailure !== failure) closeFailure.addSuppressed(failure)
                throw closeFailure
            }
            throw failure
        }
    }

    /** C1: only the existing frozen summary schema families; no native execution. */
    fun prepareProductSummaryRuntime(
        taskId: String,
        shape: CoreQaSummaryOutputShape,
        allowedEvidenceRefs: Set<String>,
        allowedSourceRefs: Set<String> = emptySet(),
    ): CoreQaPreparedSummaryRuntime =
        buildCoreQaPreparedSummaryRuntime(inventory, taskId, shape, allowedEvidenceRefs, allowedSourceRefs)

    fun reservePreparedSummaryRuntime(
        prepared: CoreQaPreparedSummaryRuntime,
        privateRoot: java.io.File,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        observe: () -> CoreQaProductCpuObservation,
    ): CoreQaProtectedCpuTask? {
        val rebuilt = prepareProductSummaryRuntime(prepared.cpuRequest.taskId, prepared.shape,
            prepared.allowedEvidenceRefs, prepared.allowedSourceRefs)
        check(rebuilt == prepared) { "prepared summary runtime plan changed" }
        checkCancelled()
        val scope = reserveProtectedProductCpuTask(
            rebuilt.cpuRequest, privateRoot, openBuiltinAsset, checkCancelled, observe,
        ) ?: return null
        try {
            scope.requirePreparedSummaryModelBinding(rebuilt.cpuRequest, rebuilt.model)
            checkCancelled()
            return scope
        } catch (failure: Throwable) {
            try { check(cancelUnusedProtectedCpuTask(scope)) }
            catch (closeFailure: Throwable) {
                if (closeFailure !== failure) closeFailure.addSuppressed(failure)
                throw closeFailure
            }
            throw failure
        }
    }

    /** The existing speaker selection and exact pinned model set use the same
     * arbiter/storage lease as file ASR and summary. No second provider. */
    fun reservePreparedDiarizationTask(
        applicationId: String,
        taskId: String,
        settings: LocalSpeechSettings,
        privateRoot: java.io.File,
        openBuiltinAsset: (String) -> InputStream,
        checkCancelled: () -> Unit,
        observe: () -> CoreQaProductCpuObservation,
    ): CoreQaProtectedCpuTask? {
        check(CoreQaPolicy.allowsProductDiarizationInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        val request = buildProductDiarizationRequest(taskId, settings)
        checkCancelled()
        return reserveProtectedProductCpuTask(request, privateRoot, openBuiltinAsset, checkCancelled, observe)
    }

    fun bindPreparedDiarizationModels(applicationId: String, scope: CoreQaProtectedCpuTask,
        taskId: String, settings: LocalSpeechSettings): List<ActiveModel> {
        check(CoreQaPolicy.allowsProductDiarizationInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        val request = buildProductDiarizationRequest(taskId, settings)
        return scope.bindProtectedDiarizationModels(applicationId, request,
            request.modelIds.map { inventory.getValue(it) })
    }

    /** Bookkeeping only. Always refresh resource observations under the still
     * held storage/use protection. Future native adapter must have independent authorization. */
    fun recordProtectedCpuOwnershipAttempt(scope: CoreQaProtectedCpuTask, observe: () -> CoreQaProductCpuObservation) {
        scope.recordAttempt { request, evidence ->
            reviewProductCpuBudget(request, observe().copy(modelEvidence = evidence))
        }
    }

    fun cancelUnusedProtectedCpuTask(scope: CoreQaProtectedCpuTask): Boolean = scope.cancelUnused()

    /** A future adapter must supply genuine native-close evidence; this
     * source-level boolean is not that evidence and no runtime caller is admitted. */
    fun completeProtectedCpuTask(scope: CoreQaProtectedCpuTask, releaseConfirmed: Boolean): Boolean =
        scope.complete(releaseConfirmed)

    /** Lifecycle bookkeeping for a future separately authorized adapter. Does
     * not call native code; a recorded ownership attempt cannot release unused. */
    fun recordProductCpuOwnershipAttempt(lease: CoreQaProductHeavyArbiter.Reservation, observe: () -> CoreQaProductCpuObservation) {
        reviewProductCpuBudget(lease.request, observe())
        arbiter.recordAttempt(lease)
    }

    fun releaseUnusedProductCpuTask(lease: CoreQaProductHeavyArbiter.Reservation): Boolean = arbiter.releaseUnused(lease)
    fun finishProductCpuTask(lease: CoreQaProductHeavyArbiter.Reservation, releaseConfirmed: Boolean): Boolean =
        arbiter.finish(lease, releaseConfirmed)

    companion object {
        private const val MIB = 1024L * 1024L
        private val ASR_KINDS = setOf(ModelKind.ASR_STREAMING, ModelKind.ASR_SECOND_PASS, ModelKind.ASR_LARGE)
        private val processArbiter = CoreQaProductHeavyArbiter()

        fun fromPinnedProductCpuManifest(applicationId: String, manifest: InputStream): CoreQaProductCpuAdmission =
            CoreQaProductCpuAdmission(manifest.use {
                require(CoreQaPolicy.isCoreQa(applicationId))
                CoreQaPinnedModelCatalog.readProductInstallSnapshots(it)
            }, processArbiter)

        /** Exact metadata only, isolated test owner; no product caller admitted. */
        internal fun forPinnedProductCpuTest(manifest: InputStream): CoreQaProductCpuAdmission =
            CoreQaProductCpuAdmission(manifest.use { CoreQaPinnedModelCatalog.readProductInstallSnapshots(it) },
                CoreQaProductHeavyArbiter())
    }
}

/** One cooperative task owner across ASR, diarization, summary and validation.
 * Preserve uncertain native release for process life; no reset or force release.
 * This complements (does not replace) the existing engine-specific poison. */
internal class CoreQaProductHeavyArbiter {
    class Reservation internal constructor(
        internal val request: CoreQaProductCpuRequest,
        internal val taskLease: OfflineAiTaskAdmission.Lease,
    ) {
        val executionAllowed: Boolean get() = false
    }

    private val admission = OfflineAiTaskAdmission()
    internal val modelUseRegistry = ModelUseRegistry()
    private var retainedProtection: CoreQaProtectedModelUse? = null
    private var owner: Reservation? = null
    private var attempted = false
    private var poisoned = false

    @Synchronized
    internal fun reserve(request: CoreQaProductCpuRequest): Reservation? {
        if (poisoned || owner != null) return null
        val kind = when (request.task) {
            CoreQaCpuTask.FILE_ASR -> OfflineAiTaskAdmission.Kind.ASR
            CoreQaCpuTask.DIARIZATION -> OfflineAiTaskAdmission.Kind.DIARIZATION
            CoreQaCpuTask.STRUCTURED_SUMMARY -> OfflineAiTaskAdmission.Kind.SUMMARY
            CoreQaCpuTask.MODEL_VALIDATION -> OfflineAiTaskAdmission.Kind.MODEL_VALIDATION
        }
        val task = admission.tryAcquire(kind, request.taskId) ?: return null
        return Reservation(request, task).also { owner = it; attempted = false }
    }

    @Synchronized
    internal fun attachProtection(lease: Reservation, protection: CoreQaProtectedModelUse) {
        check(owner === lease && !attempted && !poisoned && retainedProtection == null)
        retainedProtection = protection
    }

    @Synchronized
    internal fun poisonProtected(lease: Reservation, protection: CoreQaProtectedModelUse?) {
        check(owner === lease)
        if (protection != null) retainedProtection = protection
        poisoned = true
    }

    @Synchronized
    internal fun recordAttempt(lease: Reservation) {
        check(owner === lease && !attempted && !poisoned)
        attempted = true
    }

    @Synchronized
    internal fun releaseUnused(lease: Reservation): Boolean {
        if (owner !== lease || attempted || poisoned) return false
        check(admission.release(lease.taskLease))
        owner = null
        retainedProtection = null
        return true
    }

    @Synchronized
    internal fun finish(lease: Reservation, releaseConfirmed: Boolean): Boolean {
        if (owner !== lease || !attempted || poisoned) return false
        if (!releaseConfirmed) {
            poisoned = true
            return false // keep owner, no second task crosses uncertain release
        }
        check(admission.release(lease.taskLease))
        owner = null
        retainedProtection = null
        attempted = false
        return true
    }
}


/** Holds real model-use and storage ownership, but never exposes a native
 * session/permit. Sticky uncertainty retains the protection in the arbiter. */
internal class CoreQaProtectedCpuTask internal constructor(
    private val arbiter: CoreQaProductHeavyArbiter,
    private val reservation: CoreQaProductHeavyArbiter.Reservation,
    private val protection: CoreQaProtectedModelUse,
) {
    private enum class Phase { RESERVED, ATTEMPTED, RELEASED, POISONED }
    private var phase = Phase.RESERVED
    val executionAllowed: Boolean get() = false
    private var validationAttempt: CoreQaProductValidationAttempt? = null

    /** T-A: mint a one-attempt identity from the still-held protected
     * storage/journal evidence. No execution, IPC or release permission. */
    @Synchronized
    internal fun prepareProductValidationAttempt(): CoreQaProductValidationAttempt {
        check(phase == Phase.RESERVED && reservation.request.task == CoreQaCpuTask.MODEL_VALIDATION)
        check(validationAttempt == null)
        val request = reservation.request
        val prepared = CoreQaProductValidationAttempt(
            attemptId = java.util.UUID.randomUUID().toString(),
            taskId = request.taskId,
            records = protection.requireExactValidationRecords(request.modelIds),
        )
        validationAttempt = prepared
        return prepared
    }

    @Synchronized
    internal fun requireValidationRequest(attempt: CoreQaProductValidationAttempt): CoreQaProductCpuRequest {
        check(phase == Phase.RESERVED && validationAttempt === attempt &&
            reservation.request.task == CoreQaCpuTask.MODEL_VALIDATION)
        return reservation.request
    }

    @Synchronized
    internal fun requirePreparedFileModelBinding(
        expectedRequest: CoreQaProductCpuRequest,
        snapshots: List<ModelDescriptorSnapshot>,
    ) {
        check(phase == Phase.RESERVED && reservation.request == expectedRequest &&
            expectedRequest.task == CoreQaCpuTask.FILE_ASR)
        protection.requireExactReadyModelBinding(snapshots)
    }

    @Synchronized
    internal fun bindProtectedFileModels(applicationId: String, prepared: CoreQaPreparedFileTranscription): List<ActiveModel> {
        check(CoreQaPolicy.allowsProductFileInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        requirePreparedFileModelBinding(prepared.cpuRequest, prepared.modelMetadata.all)
        return protection.bindProtectedFileModels(applicationId, prepared.modelMetadata.all)
    }

    @Synchronized
    internal fun requirePreparedSummaryModelBinding(
        expectedRequest: CoreQaProductCpuRequest,
        snapshot: ModelDescriptorSnapshot,
    ) {
        check(phase == Phase.RESERVED && reservation.request == expectedRequest &&
            expectedRequest.task == CoreQaCpuTask.STRUCTURED_SUMMARY)
        protection.requireExactReadyModelBinding(listOf(snapshot))
    }

    @Synchronized
    internal fun bindProtectedSummaryModel(applicationId: String, prepared: CoreQaPreparedSummaryRuntime): ActiveModel {
        check(CoreQaPolicy.allowsProductSummaryInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        requirePreparedSummaryModelBinding(prepared.cpuRequest, prepared.model)
        return protection.bindProtectedSummaryModel(applicationId, prepared.model)
    }

    @Synchronized
    internal fun bindProtectedDiarizationModels(applicationId: String, expectedRequest: CoreQaProductCpuRequest,
        snapshots: List<ModelDescriptorSnapshot>): List<ActiveModel> {
        check(CoreQaPolicy.allowsProductDiarizationInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        check(phase == Phase.RESERVED && reservation.request == expectedRequest &&
            expectedRequest.task == CoreQaCpuTask.DIARIZATION)
        return protection.bindProtectedDiarizationModels(applicationId, snapshots)
    }

    @Synchronized
    internal fun recordAttempt(review: (CoreQaProductCpuRequest, Map<String, CoreQaRuntimeModelEvidence>) -> Unit) {
        check(phase == Phase.RESERVED)
        review(reservation.request, protection.evidence)
        arbiter.recordAttempt(reservation)
        phase = Phase.ATTEMPTED
    }

    @Synchronized
    internal fun cancelUnused(): Boolean {
        if (phase != Phase.RESERVED) return false
        releaseProtection()
        check(arbiter.releaseUnused(reservation))
        phase = Phase.RELEASED
        return true
    }

    @Synchronized
    internal fun complete(releaseConfirmed: Boolean): Boolean {
        if (phase != Phase.ATTEMPTED) return false
        if (!releaseConfirmed) {
            arbiter.poisonProtected(reservation, protection)
            phase = Phase.POISONED
            return false
        }
        releaseProtection()
        check(arbiter.finish(reservation, releaseConfirmed = true))
        phase = Phase.RELEASED
        return true
    }

    private fun releaseProtection() {
        try {
            protection.close()
        } catch (failure: Throwable) {
            arbiter.poisonProtected(reservation, protection)
            phase = Phase.POISONED
            throw failure
        }
    }
}
