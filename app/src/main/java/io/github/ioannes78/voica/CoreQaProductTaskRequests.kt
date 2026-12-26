package io.github.ioannes78.voica

import io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig
import io.github.ioannes78.voica.transcript.TranscriptionMode

/** No recording text, audio path, model handle, or execution permission. */
internal data class CoreQaFileAsrSelection(
    val mode: TranscriptionMode,
    val asrModelId: String,
    val senseVoiceItn: Boolean,
) {
    fun requiredModelIds(): List<String> = buildList {
        add(Stage8ModelIds.VAD)
        when (mode) {
            TranscriptionMode.FAST -> require(asrModelId in Stage13ARealtimeModelIds.ALL)
            TranscriptionMode.HIGH_QUALITY -> require(asrModelId in Stage13AOfflineModelIds.ALL)
        }
        add(asrModelId)
        if (fileAsrNeedsExternalPunctuation(mode,
                asrModelId.takeIf { mode == TranscriptionMode.HIGH_QUALITY }, senseVoiceItn)) {
            add(Stage8ModelIds.PUNCTUATION)
        }
    }
}

/** Reuse the production file ASR settings/model-selection rule, never a new
 * preference store or silent fallback. Historical nonproduct IDs remain excluded. */
internal fun buildProductFileAsrRequest(
    taskId: String,
    mode: TranscriptionMode,
    settings: LocalSpeechSettings,
): CoreQaProductCpuRequest {
    val selected = when (mode) {
        TranscriptionMode.FAST -> settings.realtimeAsrModel.preferredModelIds().single()
        TranscriptionMode.HIGH_QUALITY -> settings.offlineAsrQuality.preferredModelIds().single()
    }
    val plan = CoreQaFileAsrSelection(mode, selected, settings.senseVoice.useInverseTextNormalization)
    return CoreQaProductCpuRequest(CoreQaCpuTask.FILE_ASR, taskId, plan.requiredModelIds(),
        fileAsrSelection = plan)
}

/** Existing diarization model lineage; no speaker engine opened here. */
internal fun buildProductDiarizationRequest(taskId: String, settings: LocalSpeechSettings): CoreQaProductCpuRequest {
    val speaker = settings.speakerEmbeddingModel.modelId()
    require(speaker in Stage13ASpeakerEmbeddingModelIds.ALL)
    return CoreQaProductCpuRequest(CoreQaCpuTask.DIARIZATION, taskId,
        listOf(Stage8ModelIds.VAD, Stage9ModelIds.SEGMENTATION, speaker))
}

/** Existing effective Direct/Long config supplied by the frozen runner.
 * No new template/schema generation or modification, and no QA operation. */
internal fun buildProductSummaryRequest(taskId: String, effectiveConfig: LocalLlmRuntimeConfig): CoreQaProductCpuRequest =
    CoreQaProductCpuRequest(CoreQaCpuTask.STRUCTURED_SUMMARY, taskId,
        listOf(STAGE17_GEMMA_4_E2B_CANDIDATE_ID), effectiveSummaryConfig = effectiveConfig)
