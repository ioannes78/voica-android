package io.github.ioannes78.voica.model

/** Coverage of the existing runtime validation operation, not model quality. */
enum class CpuCandidateValidationCoverage {
    STRUCTURE_ONLY,
    CONVERSATION_INITIALIZATION,
    BOUNDED_INFERENCE,
    DIARIZATION_BUNDLE_INFERENCE,
}

enum class CpuCandidateBackendSelection { NOT_OPENED, EXPLICIT_CPU, ORT_DEFAULT_CPU }
enum class CpuCandidateCloseObservation { NOT_OPENED, CLOSE_CALLS_RETURNED }

/**
 * Engine-reported observation, not an authorization, verified installed
 * snapshot, native ownership receipt, or device/process termination proof.
 * In particular, a normal close return cannot prove that all native threads,
 * allocations or isolated service ownership have been released.
 */
data class CpuCandidateValidationObservation(
    val descriptors: List<ModelDescriptor>,
    val runtimeId: String,
    val packagedRuntimeVersion: String,
    val coverage: CpuCandidateValidationCoverage,
    val backend: CpuCandidateBackendSelection,
    val closeObservation: CpuCandidateCloseObservation,
) {
    init {
        require(descriptors.isNotEmpty() && descriptors.map { it.modelId }.distinct().size == descriptors.size)
        require(runtimeId.isNotBlank() && packagedRuntimeVersion.isNotBlank())
        require(descriptors.all { it.runtimeId == runtimeId })
        if (coverage == CpuCandidateValidationCoverage.DIARIZATION_BUNDLE_INFERENCE) {
            require(descriptors.size == 2 &&
                descriptors[0].kind == ModelKind.SPEAKER &&
                descriptors[0].speakerRole == SpeakerModelRole.DIARIZATION_SEGMENTATION &&
                descriptors[1].kind == ModelKind.SPEAKER &&
                descriptors[1].speakerRole == SpeakerModelRole.EMBEDDING)
        } else require(descriptors.size == 1)
        if (coverage == CpuCandidateValidationCoverage.STRUCTURE_ONLY) {
            require(backend == CpuCandidateBackendSelection.NOT_OPENED &&
                closeObservation == CpuCandidateCloseObservation.NOT_OPENED)
        } else {
            require(backend != CpuCandidateBackendSelection.NOT_OPENED &&
                closeObservation == CpuCandidateCloseObservation.CLOSE_CALLS_RETURNED)
        }
    }

    /** A separate authoritative release receipt and user grants are mandatory. */
    val confirmsNativeRelease: Boolean get() = false
    val authorizesConfirmation: Boolean get() = false
}
