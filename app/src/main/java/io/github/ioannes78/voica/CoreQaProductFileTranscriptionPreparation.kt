package io.github.ioannes78.voica

import android.content.Context
import io.github.ioannes78.voica.audio.PcmSourceResolver
import io.github.ioannes78.voica.database.CanonicalTranscriptionLineage
import io.github.ioannes78.voica.database.NewTranscriptionRequest
import io.github.ioannes78.voica.database.RecordingLibraryRepository
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.transcript.TranscriptionMode
import java.io.InputStream

/** Frozen inputs for the existing file-transcription pipeline and Room version.
 * No model path, native engine, database mutation or execution authorization.
 */
internal data class CoreQaPreparedFileTranscription(
    val input: BoundFileTranscriptionInput,
    val request: NewTranscriptionRequest,
    val cpuRequest: CoreQaProductCpuRequest,
    val autoDiarizationRequest: CoreQaProductCpuRequest?,
    val settings: LocalSpeechSettings,
    val modelMetadata: FileTranscriptionModelMetadata,
) {
    val executionAllowed: Boolean get() = false
}

/**
 * Scoped B product preparation using the existing recording repository,
 * canonical WAV resolver, exact pinned dependency plan and original version
 * serialization. Future independently admitted runtime must keep the input
 * identity and protected model-use leases through completion, and reuse
 * TranscriptionRepository for durable result/version writes.
 */
internal class CoreQaProductFileTranscriptionPreparation private constructor(
    private val inventory: Map<String, ModelDescriptorSnapshot>,
    private val resolver: PcmSourceResolver,
    private val loadLineage: suspend (String, String) -> CanonicalTranscriptionLineage?,
    private val isActive: suspend (String) -> Boolean,
) {
    suspend fun prepareProductFileTranscription(
        recordingId: String,
        taskId: String,
        mode: TranscriptionMode,
        settings: LocalSpeechSettings,
    ): CoreQaPreparedFileTranscription {
        require(taskId.isNotBlank())
        val cpu = buildProductFileAsrRequest(taskId, mode, settings)
        val selected = requireNotNull(cpu.fileAsrSelection)
        val required = cpu.modelIds.associateWith { requireNotNull(inventory[it]) }
        val asr = required.getValue(selected.asrModelId)
        val vad = required.getValue(Stage8ModelIds.VAD)
        val punctuation = required[Stage8ModelIds.PUNCTUATION]
        check(vad.descriptor.kind == ModelKind.VAD)
        check(punctuation == null || punctuation.descriptor.kind == ModelKind.PUNCTUATION)
        check(when (mode) {
            TranscriptionMode.FAST -> asr.descriptor.kind == ModelKind.ASR_STREAMING
            TranscriptionMode.HIGH_QUALITY -> asr.descriptor.kind in setOf(ModelKind.ASR_SECOND_PASS, ModelKind.ASR_LARGE)
        })
        val models = FileTranscriptionModelMetadata(
            vad = vad,
            firstPass = asr.takeIf { mode == TranscriptionMode.FAST },
            punctuation = punctuation,
            secondPass = asr.takeIf { mode == TranscriptionMode.HIGH_QUALITY },
            timelineAlignment = null, // No historical Qwen or other hidden product fallback.
            realtimeAsrChoice = settings.realtimeAsrModel,
            offlineAsrQualityChoice = settings.offlineAsrQuality,
            realtimeSettings = settings.realtime,
            performance = settings.resolvePerformance(),
            senseVoiceSettings = settings.senseVoice,
            funAsrSettings = settings.funAsr,
            qwenSettings = settings.qwen,
            vadSettings = settings.vad,
        )
        check(models.all.map { it.descriptor.modelId }.toSet() == required.keys)
        val input = bindFileTranscriptionInput(recordingId, resolver, loadLineage, isActive)
        val version = FileTranscriptionRequestFactory.build(recordingId, mode, input.lineage, input.totalSampleCount, models)
        // This is only the planned follow-on request. Never acquire it while
        // ASR owns the heavyweight slot, never run it automatically from here.
        val diarization = if (settings.diarization.autoAfterTranscription)
            buildProductDiarizationRequest("$taskId:diarization", settings).also { next ->
                check(next.modelIds.all { it in inventory })
            } else null
        return CoreQaPreparedFileTranscription(input, version, cpu, diarization, settings, models)
    }

    companion object {
        fun fromPinnedProductFileTranscriptionManifest(
            context: Context,
            manifest: InputStream,
            existingRepository: RecordingLibraryRepository,
            existingResolver: RoomAudioSourceResolver,
        ): CoreQaProductFileTranscriptionPreparation {
            val inventory = manifest.use {
                require(CoreQaPolicy.isCoreQa(context.applicationContext.packageName))
                CoreQaPinnedModelCatalog.readProductInstallSnapshots(it)
            }
            return CoreQaProductFileTranscriptionPreparation(inventory, existingResolver,
                existingRepository::loadCanonicalTranscriptionLineage, existingRepository::isRecordingActive)
        }

        /** Exact pinned descriptors, injected audio metadata only in JVM tests. */
        internal fun forPinnedProductFilePreparationTest(
            manifest: InputStream,
            resolver: PcmSourceResolver,
            loadLineage: suspend (String, String) -> CanonicalTranscriptionLineage?,
            isActive: suspend (String) -> Boolean,
        ): CoreQaProductFileTranscriptionPreparation =
            CoreQaProductFileTranscriptionPreparation(manifest.use { CoreQaPinnedModelCatalog.readProductInstallSnapshots(it) },
                resolver, loadLineage, isActive)
    }
}
