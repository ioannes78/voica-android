package io.github.ioannes78.voica

import android.content.Context
import io.github.ioannes78.voica.localllm.AndroidLocalLlmResourceProbe
import io.github.ioannes78.voica.localllm.LiteRtLmRuntimeContract
import io.github.ioannes78.voica.localllm.LiteRtLocalLlmRuntime
import io.github.ioannes78.voica.localllm.LocalLlmBackend
import io.github.ioannes78.voica.localllm.LocalLlmBackendPolicy
import io.github.ioannes78.voica.localllm.LocalLlmExecutionController
import io.github.ioannes78.voica.localllm.LocalLlmFailure
import io.github.ioannes78.voica.localllm.LocalLlmFailureCode
import io.github.ioannes78.voica.localllm.LocalLlmFailurePhase
import io.github.ioannes78.voica.localllm.LocalLlmGenerationProgress
import io.github.ioannes78.voica.localllm.LocalLlmGenerationRequest
import io.github.ioannes78.voica.localllm.LocalLlmGenerationResult
import io.github.ioannes78.voica.localllm.LocalLlmModelIdentity
import io.github.ioannes78.voica.localllm.LocalLlmResourceDecision
import io.github.ioannes78.voica.localllm.LocalLlmResourceGate
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeCoordinator
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeException
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeState
import io.github.ioannes78.voica.model.ActiveModel
import io.github.ioannes78.voica.model.ModelDescriptor
import io.github.ioannes78.voica.model.ModelFileDescriptor
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelManager
import io.github.ioannes78.voica.model.ModelUseRegistry
import java.io.File
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow

/** Application-facing Local LLM boundary shared by all future Stage 17 product features. */
class AppLocalLlmRuntime internal constructor(
    context: Context,
    private val modelManager: ModelManager,
    private val modelUseRegistry: ModelUseRegistry,
    private val coordinator: LocalLlmRuntimeCoordinator =
        LocalLlmRuntimeCoordinator(LiteRtLocalLlmRuntime()),
    private val resourceGate: LocalLlmResourceGate = LocalLlmResourceGate(),
    private val resourceProbe: AndroidLocalLlmResourceProbe =
        AndroidLocalLlmResourceProbe(context.applicationContext),
) {
    private val applicationContext = context.applicationContext
    private val applicationId = applicationContext.packageName
    private val executionController = LocalLlmExecutionController(coordinator)

    val state: StateFlow<LocalLlmRuntimeState> = coordinator.state
    val generationProgress: StateFlow<LocalLlmGenerationProgress> = coordinator.generationProgress

    suspend fun generate(
        prompt: String,
        config: LocalLlmRuntimeConfig = LocalLlmRuntimeConfig(),
        resourceDecisionOverride: LocalLlmResourceDecision? = null,
    ): LocalLlmGenerationResult {
        if (!CoreQaPolicy.allowsLocalLlmExecution(applicationId)) {
            throw modelFailure(
                code = LocalLlmFailureCode.BACKEND_UNSUPPORTED,
                message = CoreQaPolicy.EXECUTION_DENIED,
                policy = config.backendPolicy,
            )
        }
        require(prompt.isNotBlank()) { "prompt must not be blank" }

        // Stage 17.2 R4 final safety containment.
        //
        // R4-C real-device QA validated explicit/unconstrained GPU generation across foreground,
        // Home/background, natural screen-off, manual lock, locked-state cancellation, repeated
        // lock/unlock, subsequent inference, and process restart. R4-15 then reproduced an app
        // process restart when the formal Stage 17.2 structured-summary path restored AUTO/GPU
        // constrained JSON generation. That evidence does not justify extending the generic GPU
        // lifecycle result to constrained structured output. Keep diagnostics and unconstrained AUTO
        // GPU-first, but force the current AUTO + responseJsonSchema product path to CPU until
        // structured-output GPU is independently repaired and re-qualified.
        val effectiveConfig = applyStage172R4StructuredSummarySafety(config)

        val active =
            modelManager.activeModel(STAGE17_GEMMA_4_E2B_CANDIDATE_ID)
                ?: throw modelFailure(
                    code = LocalLlmFailureCode.MODEL_NOT_INSTALLED,
                    message = "Gemma 4 E2B is not installed and active",
                    policy = effectiveConfig.backendPolicy,
                )
        val resolved = resolveManagedLocalLlmModel(active, effectiveConfig.backendPolicy)
        val lease =
            modelUseRegistry.acquire(
                modelId = active.descriptor.modelId,
                version = active.descriptor.version,
                revision = active.descriptor.revision,
            )
        try {
            return generateResolved(prompt, effectiveConfig, resolved, resourceDecisionOverride)
        } finally {
            lease.close()
        }
    }

    /** Candidate C adapter to the same execution controller, not an alternate
     * runtime or a new Direct/Long contract. No caller is wired in this build.
     * A generation return/IDLE state is not independently qualified release
     * evidence, so this candidate cannot return a product summary result. */
    internal suspend fun generateProtectedProductSummary(
        prompt: String,
        config: LocalLlmRuntimeConfig,
        prepared: CoreQaPreparedSummaryRuntime,
        admission: CoreQaProductCpuAdmission,
        observe: () -> CoreQaProductCpuObservation,
    ): LocalLlmGenerationResult = withContext(Dispatchers.IO) {
        check(CoreQaPolicy.allowsProductSummaryInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
        require(prompt.isNotBlank())
        val effective = effectiveFrozenSummaryCpuConfig(config)
        check(effective == prepared.cpuRequest.effectiveSummaryConfig)
        val coroutine = currentCoroutineContext()
        val retained = checkNotNull(admission.reservePreparedSummaryRuntime(
            prepared, applicationContext.noBackupFilesDir, { asset -> applicationContext.assets.open(asset) },
            { coroutine.ensureActive() }, observe,
        )) { "CPU owner unavailable" }
        var attempted = false
        try {
            val active = retained.bindProtectedSummaryModel(applicationId, prepared)
            val resolved = resolveManagedLocalLlmModel(active, LocalLlmBackendPolicy.CPU)
            check(resolved.identity == prepared.identity)
            Stage172OfflineSummaryModelContract.requireMatches(resolved.identity)
            coroutine.ensureActive()
            check(CoreQaPolicy.allowsProductSummaryInference(applicationId)) { CoreQaPolicy.EXECUTION_DENIED }
            admission.recordProtectedCpuOwnershipAttempt(retained, observe)
            attempted = true
            val generated = generateResolved(prompt, effective, resolved, null)
            check(generated.modelIdentity == prepared.identity &&
                generated.backendResolution.resolvedBackend == LocalLlmBackend.CPU &&
                !generated.backendResolution.fallbackAttempted)
            error("CoreQA product native release is unqualified")
        } finally {
            if (attempted) admission.completeProtectedCpuTask(retained, releaseConfirmed = false)
            else admission.cancelUnusedProtectedCpuTask(retained)
        }
    }

    private suspend fun generateResolved(
        prompt: String,
        effectiveConfig: LocalLlmRuntimeConfig,
        resolved: ResolvedManagedLocalLlmModel,
        resourceDecisionOverride: LocalLlmResourceDecision?,
    ): LocalLlmGenerationResult {
        val request = LocalLlmGenerationRequest(
            prompt = prompt,
            modelIdentity = resolved.identity,
            config = effectiveConfig,
        )
        val decision = resourceDecisionOverride ?: resourceGate.evaluate(resourceProbe.snapshot())
        return executionController.generate(
            modelPath = resolved.modelFile.absolutePath,
            request = request,
            resourceDecision = decision,
        )
    }

    private fun modelFailure(
        code: LocalLlmFailureCode,
        message: String,
        policy: LocalLlmBackendPolicy,
    ): LocalLlmRuntimeException =
        LocalLlmRuntimeException(
            LocalLlmFailure(
                code = code,
                phase = LocalLlmFailurePhase.MODEL_RESOLUTION,
                message = message,
                requestedPolicy = policy,
            ),
        )
}

/**
 * R4 final product boundary after R4-15 real-device failure.
 *
 * Only AUTO requests using native JSON Schema constrained decoding are contained. Explicit GPU/CPU
 * diagnostics and unconstrained AUTO remain untouched, preserving the GPU lifecycle capability that
 * R4-C actually proved.
 */
internal fun applyStage172R4StructuredSummarySafety(
    config: LocalLlmRuntimeConfig,
): LocalLlmRuntimeConfig =
    if (
        config.backendPolicy == LocalLlmBackendPolicy.AUTO &&
        config.responseJsonSchema != null
    ) {
        config.copy(backendPolicy = LocalLlmBackendPolicy.CPU)
    } else {
        config
    }

internal data class ResolvedManagedLocalLlmModel(
    val identity: LocalLlmModelIdentity,
    val modelFile: File,
)

/** Identity projection used both by managed resolution and pinned CPU preparation.
 * No path, model bytes or runtime session is opened here. */
internal fun resolveManagedLocalLlmIdentity(
    descriptor: ModelDescriptor,
    policy: LocalLlmBackendPolicy,
): LocalLlmModelIdentity {
    if (descriptor.kind != ModelKind.LOCAL_LLM ||
        descriptor.runtimeId != LiteRtLmRuntimeContract.RUNTIME_ID
    ) {
        throw managedModelFailure(LocalLlmFailureCode.MODEL_INCOMPATIBLE,
            "active model is not a LiteRT-LM LOCAL_LLM", policy)
    }
    val fileDescriptor = descriptor.files.singleOrNull {
        it.relativePath.endsWith(LiteRtLmRuntimeContract.MODEL_EXTENSION, ignoreCase = true)
    } ?: throw managedModelFailure(LocalLlmFailureCode.MODEL_CORRUPT,
        "managed Local LLM must contain exactly one .litertlm artifact", policy)
    return managedLocalLlmIdentity(descriptor, fileDescriptor)
}

private fun managedModelFailure(
    code: LocalLlmFailureCode, message: String, policy: LocalLlmBackendPolicy,
): LocalLlmRuntimeException = LocalLlmRuntimeException(
    LocalLlmFailure(code = code, phase = LocalLlmFailurePhase.MODEL_RESOLUTION,
        message = message, requestedPolicy = policy),
)

private fun managedLocalLlmIdentity(
    descriptor: ModelDescriptor,
    fileDescriptor: ModelFileDescriptor,
): LocalLlmModelIdentity =
    LocalLlmModelIdentity(
        modelId = descriptor.modelId,
        modelFamily = descriptor.displayName,
        artifact = fileDescriptor.relativePath,
        revision = descriptor.version + ":r" + descriptor.revision,
        sha256 = fileDescriptor.sha256,
        runtimeId = descriptor.runtimeId,
        runtimeVersion = LiteRtLmRuntimeContract.RUNTIME_VERSION,
    )

internal fun resolveManagedLocalLlmModel(
    active: ActiveModel,
    policy: LocalLlmBackendPolicy,
): ResolvedManagedLocalLlmModel {
    val descriptor = active.descriptor
    fun fail(
        code: LocalLlmFailureCode,
        message: String,
    ): Nothing =
        throw LocalLlmRuntimeException(
            LocalLlmFailure(
                code = code,
                phase = LocalLlmFailurePhase.MODEL_RESOLUTION,
                message = message,
                requestedPolicy = policy,
            ),
        )

    if (descriptor.kind != ModelKind.LOCAL_LLM ||
        descriptor.runtimeId != LiteRtLmRuntimeContract.RUNTIME_ID
    ) {
        fail(LocalLlmFailureCode.MODEL_INCOMPATIBLE, "active model is not a LiteRT-LM LOCAL_LLM")
    }
    val installedDirectory =
        active.installedDirectory
            ?: fail(LocalLlmFailureCode.MODEL_NOT_INSTALLED, "managed Local LLM has no installed directory")
    val fileDescriptor =
        descriptor.files.singleOrNull {
            it.relativePath.endsWith(LiteRtLmRuntimeContract.MODEL_EXTENSION, ignoreCase = true)
        } ?: fail(
            LocalLlmFailureCode.MODEL_CORRUPT,
            "managed Local LLM must contain exactly one .litertlm artifact",
        )
    val root = installedDirectory.canonicalFile
    val modelFile = File(root, fileDescriptor.relativePath).canonicalFile
    if (!modelFile.path.startsWith(root.path + File.separator) ||
        !modelFile.isFile ||
        modelFile.length() != fileDescriptor.sizeBytes
    ) {
        fail(LocalLlmFailureCode.MODEL_CORRUPT, "managed Local LLM artifact is missing or has invalid size")
    }

    return ResolvedManagedLocalLlmModel(
        identity = managedLocalLlmIdentity(descriptor, fileDescriptor),
        modelFile = modelFile,
    )
}

/**
 * One application/container-scoped runtime per process without adding another native Engine owner.
 * The WeakHashMap is keyed by the existing AppContainer, so Activity recreation reuses the same
 * coordinator while a replaced application/container cannot leak forever.
 */
private object AppLocalLlmRuntimeRegistry {
    private val byContainer = WeakHashMap<AppContainer, AppLocalLlmRuntime>()

    @Synchronized
    fun get(
        container: AppContainer,
        context: Context,
    ): AppLocalLlmRuntime {
        check(CoreQaPolicy.allowsLocalLlmExecution(context.applicationContext.packageName)) {
            CoreQaPolicy.EXECUTION_DENIED
        }
        return byContainer.getOrPut(container) {
            AppLocalLlmRuntime(
                context = context.applicationContext,
                modelManager = container.modelManager,
                modelUseRegistry = container.modelUseRegistry,
            )
        }
    }
}

internal fun AppContainer.localLlmRuntime(context: Context): AppLocalLlmRuntime =
    AppLocalLlmRuntimeRegistry.get(this, context)
