package io.github.ioannes78.voica

import io.github.ioannes78.voica.localllm.LocalLlmBackendPolicy
import io.github.ioannes78.voica.localllm.LocalLlmModelIdentity
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot

/** Only the two existing frozen structured-output schema families.
 * DIRECT/FINAL use final output; MAP/REDUCE use intermediate output.
 */
internal enum class CoreQaSummaryOutputShape { FINAL, INTERMEDIATE }

internal data class CoreQaPreparedSummaryRuntime(
    val shape: CoreQaSummaryOutputShape,
    val allowedSourceRefs: Set<String>,
    val allowedEvidenceRefs: Set<String>,
    val model: ModelDescriptorSnapshot,
    val identity: LocalLlmModelIdentity,
    val cpuRequest: CoreQaProductCpuRequest,
) {
    val executionAllowed: Boolean get() = false
}

/** Construct from the existing pinned manifest and frozen summary preset.
 * No prompt text, transcript, native handle, database write or authority.
 */
internal fun buildCoreQaPreparedSummaryRuntime(
    inventory: Map<String, ModelDescriptorSnapshot>,
    taskId: String,
    shape: CoreQaSummaryOutputShape,
    allowedEvidenceRefs: Set<String>,
    allowedSourceRefs: Set<String>,
): CoreQaPreparedSummaryRuntime {
    require(taskId.isNotBlank())
    val evidence = allowedEvidenceRefs.toSet()
    val source = allowedSourceRefs.toSet()
    val requested = when (shape) {
        CoreQaSummaryOutputShape.FINAL -> {
            require(source.isEmpty())
            OfflineSummaryLocalLlmPreset.configFor(evidence)
        }
        CoreQaSummaryOutputShape.INTERMEDIATE ->
            OfflineSummaryLocalLlmPreset.configForIntermediate(source, evidence)
    }
    val effective = effectiveFrozenSummaryCpuConfig(requested)
    val model = inventory.getValue(Stage172OfflineSummaryModelContract.MODEL_ID)
    val identity = resolveManagedLocalLlmIdentity(model.descriptor, LocalLlmBackendPolicy.CPU)
    Stage172OfflineSummaryModelContract.requireMatches(identity)
    return CoreQaPreparedSummaryRuntime(shape, source, evidence, model, identity,
        buildProductSummaryRequest(taskId, effective))
}
