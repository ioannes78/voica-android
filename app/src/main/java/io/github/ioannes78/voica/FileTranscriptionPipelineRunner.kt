package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ActiveModel
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.transcript.FastTranscriptionPipeline
import io.github.ioannes78.voica.transcript.HighQualityTranscriptionPipeline
import io.github.ioannes78.voica.transcript.ProgressListener
import io.github.ioannes78.voica.transcript.TranscriptSegment
import io.github.ioannes78.voica.transcript.TranscriptionMode

/** Existing file ASR engine adapter. It does not acquire runtime ownership,
 * authorize a product task, choose additional models, or write Room results.
 * The caller owns all leases and result persistence. Only the existing
 * coordinator is wired; CoreQA product execution remains closed.
 */
internal suspend fun runExistingFileTranscriptionPipeline(
    recordingId: String,
    mode: TranscriptionMode,
    input: BoundFileTranscriptionInput,
    models: FileTranscriptionActiveModels,
    engineProvider: Stage8TranscriptionEngineProvider,
    progressListener: ProgressListener,
): FileTranscriptionPipelineResult =
    when (mode) {
        TranscriptionMode.FAST -> {
            val result =
                FastTranscriptionPipeline(
                    pcmSourceResolver = input,
                    vadEngineFactory =
                        engineProvider.vadFactory(
                            models.vad,
                            models.performance.effectiveThreads,
                            models.vadSettings,
                        ),
                    asrEngineFactory =
                        engineProvider.firstPassFactory(
                            checkNotNull(models.firstPass),
                            models.performance.effectiveThreads,
                            models.realtimeSettings,
                        ),
                    punctuationEngineFactory =
                        engineProvider.punctuationFactory(
                            checkNotNull(models.punctuation),
                            models.performance.effectiveThreads,
                        ),
                ).transcribe(
                    recordingId = recordingId,
                    progressListener = progressListener,
                )
            FileTranscriptionPipelineResult(
                segments = result.transcriptSegments,
                warning = null,
            )
        }

        TranscriptionMode.HIGH_QUALITY -> {
            val secondPass =
                models.secondPass
                    ?: error("offline mode is missing offline ASR")
            val result =
                HighQualityTranscriptionPipeline(
                    pcmSourceResolver = input,
                    vadEngineFactory =
                        engineProvider.vadFactory(
                            models.vad,
                            models.performance.effectiveThreads,
                            models.vadSettings,
                        ),
                    secondPassAsrEngineFactory =
                        engineProvider.secondPassFactory(
                            model = secondPass,
                            numThreads = models.performance.effectiveThreads,
                            senseVoiceSettings = models.senseVoiceSettings,
                            funAsrSettings = models.funAsrSettings,
                            qwenSettings = models.qwenSettings,
                        ),
                    punctuationEngineFactory =
                        models.punctuation?.let { punctuation ->
                            engineProvider.punctuationFactory(
                                punctuation,
                                models.performance.effectiveThreads,
                            )
                        },
                    timelineAlignmentAsrEngineFactory =
                        models.timelineAlignment?.let { alignmentModel ->
                            engineProvider.firstPassFactory(
                                alignmentModel,
                                models.performance.effectiveThreads,
                                LocalRealtimeAsrSettings(),
                            )
                        },
                ).transcribe(
                    recordingId = recordingId,
                    progressListener = progressListener,
                )
            FileTranscriptionPipelineResult(
                segments = result.transcriptSegments,
                warning =
                    result.secondPassFallbackError
                        ?: result.punctuationFallbackError
                        ?: result.timelineAlignmentFallbackError,
            )
        }
    }

/** Project the exact retained ready/builtin models into the historical runner.
 * No active-model resolution, fallback, or lease acquisition occurs here. */
internal fun bindExistingFilePipelineModels(
    metadata: FileTranscriptionModelMetadata,
    bound: List<ActiveModel>,
): FileTranscriptionActiveModels {
    val expected = metadata.all
    val byId = bound.associateBy { it.descriptor.modelId }
    check(byId.size == bound.size && byId.keys == expected.map { it.descriptor.modelId }.toSet())
    fun resolve(snapshot: ModelDescriptorSnapshot?): ActiveModel? = snapshot?.let {
        byId.getValue(it.descriptor.modelId).also { active ->
            check(ModelDescriptorSnapshot(active.descriptor, active.manifestDigest) == it)
        }
    }
    return FileTranscriptionActiveModels(
        checkNotNull(resolve(metadata.vad)), resolve(metadata.firstPass), resolve(metadata.punctuation),
        resolve(metadata.secondPass), resolve(metadata.timelineAlignment), metadata.realtimeAsrChoice,
        metadata.offlineAsrQualityChoice, metadata.realtimeSettings, metadata.performance, metadata.senseVoiceSettings,
        metadata.funAsrSettings, metadata.qwenSettings, metadata.vadSettings,
    ).also { check(it.metadata() == metadata) }
}

internal data class FileTranscriptionPipelineResult(
    val segments: List<TranscriptSegment>,
    val warning: String?,
)

internal data class FileTranscriptionActiveModels(
    val vad: ActiveModel,
    val firstPass: ActiveModel?,
    val punctuation: ActiveModel?,
    val secondPass: ActiveModel?,
    val timelineAlignment: ActiveModel?,
    val realtimeAsrChoice: RealtimeAsrModelChoice,
    val offlineAsrQualityChoice: OfflineAsrQualityChoice,
    val realtimeSettings: LocalRealtimeAsrSettings,
    val performance: ResolvedSpeechPerformance,
    val senseVoiceSettings: LocalSenseVoiceSettings,
    val funAsrSettings: LocalFunAsrSettings,
    val qwenSettings: LocalQwenAsrSettings,
    val vadSettings: LocalVadSettings,
) {
    fun metadata(): FileTranscriptionModelMetadata {
        fun ActiveModel.snapshot() = ModelDescriptorSnapshot(descriptor, manifestDigest)
        return FileTranscriptionModelMetadata(vad.snapshot(), firstPass?.snapshot(), punctuation?.snapshot(),
            secondPass?.snapshot(), timelineAlignment?.snapshot(), realtimeAsrChoice, offlineAsrQualityChoice,
            realtimeSettings, performance, senseVoiceSettings, funAsrSettings, qwenSettings, vadSettings)
    }

    val primaryAsrModelId: String?
        get() = secondPass?.descriptor?.modelId ?: firstPass?.descriptor?.modelId

    val all: List<ActiveModel>
        get() =
            listOfNotNull(vad, firstPass, punctuation, secondPass, timelineAlignment)
                .distinctBy {
                    Triple(
                        it.descriptor.modelId,
                        it.descriptor.version,
                        it.descriptor.revision,
                    )
                }
}
