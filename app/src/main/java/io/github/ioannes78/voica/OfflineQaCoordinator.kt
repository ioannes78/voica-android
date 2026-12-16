package io.github.ioannes78.voica

import android.content.Context
import io.github.ioannes78.voica.ai.*
import io.github.ioannes78.voica.database.OfflineQaEvidenceResolver
import io.github.ioannes78.voica.database.OfflineQaSourceException
import io.github.ioannes78.voica.localllm.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface OfflineQaOutcome {
    data class Answer(val result: OfflineQaResult) : OfflineQaOutcome
    data class Failed(val code: OfflineQaFailureCode) : OfflineQaOutcome
}

/** Caller-owned suspend task. No UI, persistence, native owner or cloud transport. */
internal class OfflineQaCoordinator(
    private val admission: OfflineAiTaskAdmission,
    private val requireCurrent: suspend (OfflineQaSourceIdentity) -> OfflineQaSnapshot,
    private val verifyModel: suspend () -> LocalLlmModelIdentity,
    private val generate: suspend (String, LocalLlmRuntimeConfig) -> LocalLlmGenerationResult,
    private val runtimeState: () -> LocalLlmRuntimeState,
    private val criticalTaskReason: () -> String?,
    private val retrieval: OfflineQaRetrieval = OfflineQaRetrieval(),
    private val packer: OfflineQaContextPacker = OfflineQaContextPacker(),
    private val executionAllowed: () -> Boolean = { true },
) {
    suspend fun ask(
        request: OfflineQaRequest,
        history: List<OfflineQaHistoryTurn> = emptyList(),
    ): OfflineQaOutcome {
        if (!executionAllowed()) return OfflineQaOutcome.Failed(OfflineQaFailureCode.RESOURCE_BLOCKED)
        val lease = admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, request.source.recordingId)
            ?: return OfflineQaOutcome.Failed(OfflineQaFailureCode.RUNTIME_BUSY)
        try {
            currentCoroutineContext().ensureActive()
            checkAdmission()
            val snapshot = requireCurrent(request.source)
            if (snapshot.source != request.source || history.any { it.result.context.request.source != request.source }) {
                return OfflineQaOutcome.Failed(OfflineQaFailureCode.SOURCE_CHANGED)
            }
            val (context, packed) = withContext(Dispatchers.Default) {
                val retrieved = retrieval.retrieve(request, snapshot, history)
                currentCoroutineContext().ensureActive()
                retrieved to packer.pack(snapshot, retrieved, history)
            }
            val result = when (packed) {
                OfflineQaPackingResult.NoCandidates ->
                    OfflineQaResult(context, OfflineQaStatus.INSUFFICIENT_EVIDENCE, emptyList())
                OfflineQaPackingResult.BudgetExceeded ->
                    return OfflineQaOutcome.Failed(OfflineQaFailureCode.INPUT_TOO_LARGE)
                is OfflineQaPackingResult.Ready -> {
                    val model = verifyModel()
                    Stage172OfflineSummaryModelContract.requireMatches(model)
                    requireCurrentIdentity(request.source)
                    currentCoroutineContext().ensureActive()
                    checkAdmission()
                    generateValidated(packed, model)
                }
            }
            requireCurrentIdentity(request.source)
            currentCoroutineContext().ensureActive()
            checkAdmission()
            return OfflineQaOutcome.Answer(result)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: OfflineQaSourceException) {
            return OfflineQaOutcome.Failed(error.code)
        } catch (error: OfflineQaOutputException) {
            return OfflineQaOutcome.Failed(
                if (error.code == OfflineQaOutputError.INVALID_EVIDENCE || error.code == OfflineQaOutputError.NUMERIC_MISMATCH)
                    OfflineQaFailureCode.INVALID_EVIDENCE else OfflineQaFailureCode.INVALID_OUTPUT,
            )
        } catch (error: OfflineSummaryCoordinatorException) {
            return OfflineQaOutcome.Failed(OfflineQaFailureCode.MODEL_NOT_READY)
        } catch (error: LocalLlmRuntimeException) {
            val code = if (runtimeState() == LocalLlmRuntimeState.POISONED) OfflineQaFailureCode.RUNTIME_POISONED else when (error.failure.code) {
                LocalLlmFailureCode.BUSY -> OfflineQaFailureCode.RUNTIME_BUSY
                LocalLlmFailureCode.MODEL_NOT_INSTALLED -> OfflineQaFailureCode.MODEL_NOT_INSTALLED
                LocalLlmFailureCode.MODEL_CORRUPT, LocalLlmFailureCode.MODEL_INCOMPATIBLE -> OfflineQaFailureCode.MODEL_NOT_READY
                LocalLlmFailureCode.INSUFFICIENT_MEMORY, LocalLlmFailureCode.THERMAL_BLOCKED,
                LocalLlmFailureCode.BACKEND_UNSUPPORTED -> OfflineQaFailureCode.RESOURCE_BLOCKED
                LocalLlmFailureCode.CANCELLED -> OfflineQaFailureCode.CANCELLED
                else -> OfflineQaFailureCode.GENERATION_FAILED
            }
            return OfflineQaOutcome.Failed(code)
        } catch (error: AdmissionFailure) {
            return OfflineQaOutcome.Failed(error.code)
        } catch (_: Exception) {
            return OfflineQaOutcome.Failed(OfflineQaFailureCode.GENERATION_FAILED)
        } finally {
            admission.release(lease)
        }
    }

    private suspend fun generateValidated(
        packed: OfflineQaPackingResult.Ready,
        model: LocalLlmModelIdentity,
    ): OfflineQaResult {
        val config = LocalLlmRuntimeConfig(
            backendPolicy = LocalLlmBackendPolicy.AUTO,
            maxNumTokens = OfflineQaPromptContract.RUNTIME_MAX_TOKENS,
            maxOutputTokens = OfflineQaPromptContract.MAX_OUTPUT_TOKENS,
            speculativeDecoding = false,
            responseJsonSchema = packed.responseJsonSchema,
        )
        // A generation-layer exception is never a decoder repair signal.
        // Returning successfully plus the existing IDLE/model/backend checks is
        // the business-layer release prerequisite; the native owner remains
        // exclusively controlled by the frozen runtime.
        suspend fun generateChecked(prompt: String): LocalLlmGenerationResult {
            currentCoroutineContext().ensureActive()
            checkAdmission()
            val generated = try {
                generate(prompt, config)
            } catch (_: OfflineQaOutputException) {
                // A codec-shaped error crossing the generator boundary does
                // not establish successful inference or native release.
                currentCoroutineContext().ensureActive()
                val code = when (runtimeState()) {
                    LocalLlmRuntimeState.POISONED -> OfflineQaFailureCode.RUNTIME_POISONED
                    LocalLlmRuntimeState.IDLE -> OfflineQaFailureCode.GENERATION_FAILED
                    else -> OfflineQaFailureCode.RUNTIME_BUSY
                }
                throw AdmissionFailure(code)
            }
            currentCoroutineContext().ensureActive()
            checkAdmission()
            if (generated.modelIdentity != model ||
                generated.backendResolution.resolvedBackend != LocalLlmBackend.CPU ||
                generated.backendResolution.fallbackAttempted
            ) throw AdmissionFailure(OfflineQaFailureCode.MODEL_NOT_READY)
            return generated
        }

        val first = generateChecked(packed.prompt)
        return try {
            OfflineQaResponseCodec.decode(first.text, packed.context)
        } catch (error: OfflineQaOutputException) {
            if (!OfflineQaRepairPolicy.mayRepair(error.code, 0, runtimeState() == LocalLlmRuntimeState.IDLE)) throw error
            val repair = OfflineQaRepairPolicy.INSTRUCTION + "\n" + packed.prompt
            val estimator = ConservativeOfflineSummaryTokenEstimator
            val estimate = estimator.estimateTokens(repair).toLong() +
                estimator.estimateTokens(packed.responseJsonSchema).toLong()
            // Do not shrink the evidence or change the allowlist during a repair.
            if (estimate > OfflineQaPromptContract.MAX_ESTIMATED_INPUT) throw error
            requireCurrentIdentity(packed.context.request.source)
            currentCoroutineContext().ensureActive()
            checkAdmission()
            if (verifyModel() != model) throw AdmissionFailure(OfflineQaFailureCode.MODEL_NOT_READY)
            // The repair generation and its decode are outside the first
            // decoder's catch scope. A second failure is terminal.
            val repaired = generateChecked(repair)
            OfflineQaResponseCodec.decode(repaired.text, packed.context)
        }
    }

    private suspend fun requireCurrentIdentity(expected: OfflineQaSourceIdentity) {
        if (requireCurrent(expected).source != expected) throw OfflineQaSourceException(OfflineQaFailureCode.SOURCE_CHANGED)
    }

    private fun checkAdmission() {
        checkRuntimeIdle()
        if (criticalTaskReason() != null) throw AdmissionFailure(OfflineQaFailureCode.RESOURCE_BLOCKED)
    }

    private fun checkRuntimeIdle() {
        when (runtimeState()) {
            LocalLlmRuntimeState.IDLE -> Unit
            LocalLlmRuntimeState.POISONED -> throw AdmissionFailure(OfflineQaFailureCode.RUNTIME_POISONED)
            else -> throw AdmissionFailure(OfflineQaFailureCode.RUNTIME_BUSY)
        }
    }

    private class AdmissionFailure(val code: OfflineQaFailureCode) : IllegalStateException()
}

internal fun createOfflineQaCoordinator(
    context: Context,
    container: AppContainer,
    resolver: OfflineQaEvidenceResolver,
): OfflineQaCoordinator {
    val runtime = container.localLlmRuntime(context)
    return OfflineQaCoordinator(
        admission = container.offlineAiTaskAdmission,
        requireCurrent = resolver::requireCurrent,
        verifyModel = {
            val active = container.modelManager.activeModel(Stage172OfflineSummaryModelContract.MODEL_ID)
                ?: throw OfflineQaSourceException(OfflineQaFailureCode.MODEL_NOT_INSTALLED)
            resolveManagedLocalLlmModel(active, LocalLlmBackendPolicy.AUTO).identity
        },
        generate = { prompt, config -> runtime.generate(prompt, config) },
        runtimeState = { runtime.state.value },
        criticalTaskReason = { container.offlineSummaryCriticalTaskReason() },
        executionAllowed = { CoreQaPolicy.allowsOfflineQa(context.applicationContext.packageName) },
    )
}
