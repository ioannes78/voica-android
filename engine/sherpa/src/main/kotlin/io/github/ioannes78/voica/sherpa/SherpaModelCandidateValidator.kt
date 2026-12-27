package io.github.ioannes78.voica.sherpa

import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import io.github.ioannes78.voica.audio.PcmReadResult
import io.github.ioannes78.voica.audio.PcmSource
import io.github.ioannes78.voica.model.CpuCandidateValidationObservation
import io.github.ioannes78.voica.model.CpuCandidateValidationCoverage
import io.github.ioannes78.voica.model.CpuCandidateBackendSelection
import io.github.ioannes78.voica.model.CpuCandidateCloseObservation
import io.github.ioannes78.voica.model.ModelCandidateValidator
import io.github.ioannes78.voica.model.ModelDescriptor
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.SpeakerModelRole
import io.github.ioannes78.voica.transcript.VadEngine
import io.github.ioannes78.voica.transcript.DiarizationConfig
import io.github.ioannes78.voica.transcript.DiarizationWindow
import java.io.File
import java.util.concurrent.CancellationException

enum class SherpaModelValidationStage {
    NATIVE_INIT,
    NATIVE_INFERENCE,
}

class SherpaModelValidationException(
    val stage: SherpaModelValidationStage,
    cause: Throwable,
) : IllegalStateException(
    stage.name + ": " + (cause.message ?: cause::class.java.simpleName),
    cause,
)

class SherpaModelCandidateValidator : ModelCandidateValidator {
    override suspend fun validate(
        descriptor: ModelDescriptor,
        installedDirectory: File,
    ) {
        require(installedDirectory.isDirectory) {
            "model candidate directory is missing"
        }

        when (descriptor.kind) {
            ModelKind.VAD -> validateVad(descriptor, installedDirectory)
            ModelKind.ASR_STREAMING ->
                validateStreamingAsr(descriptor, installedDirectory)
            ModelKind.ASR_SECOND_PASS ->
                validateSecondPassAsr(descriptor, installedDirectory)
            ModelKind.PUNCTUATION ->
                validatePunctuation(descriptor, installedDirectory)
            ModelKind.SPEAKER ->
                validateSpeaker(descriptor, installedDirectory)
            ModelKind.ASR_LARGE ->
                validateLargeOfflineAsr(descriptor, installedDirectory)
            ModelKind.LOCAL_LLM ->
                error("LOCAL_LLM candidates must be validated by the LiteRT-LM validator")
        }
    }

    /** Explicit CPU observation for future independently admitted product validation.
     * The historical validate() contract is unchanged. No release receipt.
     */
    suspend fun observeCpuCandidateValidation(
        descriptor: ModelDescriptor,
        installedDirectory: File,
    ): CpuCandidateValidationObservation {
        require(descriptor.runtimeId == SherpaRuntime.RUNTIME_ID)
        validate(descriptor, installedDirectory)
        val structureOnly = descriptor.kind == ModelKind.SPEAKER &&
            descriptor.speakerRole == SpeakerModelRole.DIARIZATION_SEGMENTATION
        return CpuCandidateValidationObservation(
            descriptors = listOf(descriptor),
            runtimeId = SherpaRuntime.RUNTIME_ID,
            packagedRuntimeVersion = SherpaRuntime.RUNTIME_VERSION,
            coverage = if (structureOnly) CpuCandidateValidationCoverage.STRUCTURE_ONLY
                else CpuCandidateValidationCoverage.BOUNDED_INFERENCE,
            backend = if (structureOnly) CpuCandidateBackendSelection.NOT_OPENED
                else CpuCandidateBackendSelection.EXPLICIT_CPU,
            closeObservation = if (structureOnly) CpuCandidateCloseObservation.NOT_OPENED
                else CpuCandidateCloseObservation.CLOSE_CALLS_RETURNED,
        )
    }

    /**
     * Pyannote has no standalone native Kotlin session. Exercise the actual
     * existing Stage 9 segmentation + embedding engine together, CPU only.
     * The caller must retain both exact model-use leases and independent
     * resource/runtime authorization; no user audio or real execution here.
     */
    suspend fun observeCpuDiarizationBundleValidation(
        segmentation: ModelDescriptor,
        segmentationDirectory: File,
        embedding: ModelDescriptor,
        embeddingDirectory: File,
    ): CpuCandidateValidationObservation {
        require(segmentation.modelId != embedding.modelId)
        require(segmentation.runtimeId == SherpaRuntime.RUNTIME_ID && embedding.runtimeId == SherpaRuntime.RUNTIME_ID)
        require(segmentation.kind == ModelKind.SPEAKER &&
            segmentation.speakerRole == SpeakerModelRole.DIARIZATION_SEGMENTATION)
        require(embedding.kind == ModelKind.SPEAKER && embedding.speakerRole == SpeakerModelRole.EMBEDDING)
        // Resolve both paths before any native initialization.
        requireSingleOnnx(segmentation, segmentationDirectory)
        requireSingleOnnx(embedding, embeddingDirectory)
        val engine = validationInit {
            SherpaOfflineDiarizationEngine(segmentation, segmentationDirectory, embedding, embeddingDirectory,
                SherpaDiarizationSettings(numThreads = 1))
        }
        try {
            val samples = ShortArray(160_000) { index -> if ((index / 80) % 2 == 0) 1_024 else -1_024 }
            val result = validationInferenceSuspend {
                engine.diarize(DiarizationWindow(startSampleIndex = 0L, samples = samples), DiarizationConfig(), null)
            }
            check(result.turns.all { it.startSampleIndex >= 0L &&
                it.endSampleIndexExclusive <= samples.size.toLong() &&
                it.endSampleIndexExclusive > it.startSampleIndex })
        } finally {
            engine.close()
        }
        // A successful return is a joint bounded smoke observation, not a
        // segmentation quality or isolated process-release guarantee.
        return CpuCandidateValidationObservation(
            listOf(segmentation, embedding), SherpaRuntime.RUNTIME_ID, SherpaRuntime.RUNTIME_VERSION,
            CpuCandidateValidationCoverage.DIARIZATION_BUNDLE_INFERENCE,
            CpuCandidateBackendSelection.EXPLICIT_CPU, CpuCandidateCloseObservation.CLOSE_CALLS_RETURNED)
    }

    private fun validateSpeaker(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        when (descriptor.speakerRole) {
            SpeakerModelRole.EMBEDDING ->
                validateSpeakerEmbedding(descriptor, directory)
            SpeakerModelRole.DIARIZATION_SEGMENTATION ->
                validateSpeakerSegmentationStructure(descriptor, directory)
            null ->
                error("speaker model candidate must declare speakerRole")
        }
    }

    private fun validateSpeakerSegmentationStructure(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        val modelFile = requireSingleOnnx(descriptor, directory)
        check(modelFile.length() > 0L) {
            "speaker segmentation ONNX file is empty"
        }
        // sherpa-onnx does not expose a standalone Kotlin segmentation session.
        // Native segmentation validation is therefore completed by the
        // Stage 9 pyannote + embedding bundle smoke test.
    }

    private fun validateSpeakerEmbedding(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        val modelFile = requireSingleOnnx(descriptor, directory)
        val extractor =
            validationInit {
                SpeakerEmbeddingExtractor(
                    assetManager = null,
                    config =
                        SpeakerEmbeddingExtractorConfig(
                            model = modelFile.absolutePath,
                            numThreads = SherpaRuntime.DEFAULT_NUM_THREADS,
                            debug = false,
                            provider = SherpaRuntime.PROVIDER_CPU,
                        ),
                )
            }
        try {
            check(extractor.dim() > 0) {
                "speaker embedding dimension must be positive"
            }
            val stream = extractor.createStream()
            try {
                validationInference {
                    stream.acceptWaveform(
                        SMOKE_SPEAKER_FLOAT_SAMPLES,
                        16_000,
                    )
                    stream.inputFinished()
                    check(extractor.isReady(stream)) {
                        "speaker embedding model is not ready for smoke audio"
                    }
                }
                val embedding = validationInference { extractor.compute(stream) }
                check(embedding.size == extractor.dim()) {
                    "speaker embedding output dimension mismatch"
                }
                check(embedding.all { it.isFinite() }) {
                    "speaker embedding contains non-finite values"
                }
                check(embedding.any { it != 0F }) {
                    "speaker embedding must not be all zero"
                }
            } finally {
                stream.release()
            }
        } finally {
            extractor.release()
        }
    }

    private fun requireSingleOnnx(
        descriptor: ModelDescriptor,
        directory: File,
    ): File {
        val relativePath =
            descriptor.files
                .map { it.relativePath }
                .singleOrNull { it.endsWith(".onnx", ignoreCase = true) }
                ?: error("candidate must contain exactly one ONNX model file")
        val root = directory.canonicalFile
        val file = File(root, relativePath).canonicalFile
        require(file.path.startsWith(root.path + File.separator)) {
            "model file escapes candidate directory"
        }
        require(file.isFile) {
            "model file is missing: $relativePath"
        }
        return file
    }

    private suspend fun validateVad(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        val modelFile = requireSingleOnnx(descriptor, directory)
        val location = SherpaVadModelLocation.File(modelFile.canonicalPath)
        val engine: VadEngine =
            validationInit {
                if (descriptor.modelId == SHERPA_TEN_VAD_CANDIDATE_MODEL_ID) {
                    SherpaTenVadEngine(
                        model = descriptor,
                        modelLocation = location,
                    )
                } else {
                    SherpaSileroVadEngine(
                        model = descriptor,
                        modelLocation = location,
                    )
                }
            }
        try {
            SmokePcmSource(SMOKE_PCM_SAMPLES).use { source ->
                validationInferenceSuspend { engine.analyze(source) }
            }
        } finally {
            engine.close()
        }
    }

    private suspend fun validateStreamingAsr(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        val engine =
            validationInit {
                createSherpaStreamingAsrEngine(
                    model = descriptor,
                    modelDirectory = directory,
                )
            }
        try {
            val session = validationInitSuspend { engine.openSession() }
            try {
                validationInferenceSuspend {
                    session.acceptSamples(
                        samples = SMOKE_PCM_SAMPLES,
                        offset = 0,
                        count = SMOKE_PCM_SAMPLES.size,
                    )
                    session.decode()
                }
                val final = validationInferenceSuspend { session.finishInput() }
                check(final.isFinal) {
                    "streaming ASR smoke test did not produce a final result"
                }
            } finally {
                session.close()
            }
        } finally {
            engine.close()
        }
    }

    private suspend fun validateLargeOfflineAsr(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        if (requiresFunAsrCtcBundle(descriptor)) {
            validationInit {
                validateFunAsrCtcBundle(descriptor, directory)
            }
        }

        val engine =
            validationInit {
                createSherpaLargeOfflineAsrEngine(
                    model = descriptor,
                    modelDirectory = directory,
                )
            }
        try {
            val result =
                validationInferenceSuspend {
                    engine.transcribe(
                        samples = SMOKE_PCM_SAMPLES,
                        sampleRateHz = 16_000,
                    )
                }
            check(result.isFinal) {
                "large offline ASR smoke test did not produce a final result"
            }
        } finally {
            engine.close()
        }
    }

    private suspend fun validateSecondPassAsr(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        val engine =
            validationInit {
                SherpaSenseVoiceEngine(
                    model = descriptor,
                    modelDirectory = directory,
                )
            }
        try {
            val result =
                validationInferenceSuspend {
                    engine.transcribe(
                        samples = SMOKE_PCM_SAMPLES,
                        sampleRateHz = 16_000,
                    )
                }
            check(result.isFinal) {
                "second-pass ASR smoke test did not produce a final result"
            }
        } finally {
            engine.close()
        }
    }

    private suspend fun validatePunctuation(
        descriptor: ModelDescriptor,
        directory: File,
    ) {
        val engine =
            validationInit {
                SherpaCtTransformerPunctuationEngine(
                    model = descriptor,
                    modelDirectory = directory,
                )
            }
        try {
            validationInferenceSuspend { engine.addPunctuation("今天我们开会") }
        } finally {
            engine.close()
        }
    }

    private inline fun <T> validationInit(block: () -> T): T =
        validationStage(SherpaModelValidationStage.NATIVE_INIT, block)

    private inline fun <T> validationInference(block: () -> T): T =
        validationStage(SherpaModelValidationStage.NATIVE_INFERENCE, block)

    private suspend inline fun <T> validationInitSuspend(
        crossinline block: suspend () -> T,
    ): T =
        validationStageSuspend(SherpaModelValidationStage.NATIVE_INIT, block)

    private suspend inline fun <T> validationInferenceSuspend(
        crossinline block: suspend () -> T,
    ): T =
        validationStageSuspend(SherpaModelValidationStage.NATIVE_INFERENCE, block)

    private inline fun <T> validationStage(
        stage: SherpaModelValidationStage,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            throw oom
        } catch (error: SherpaModelValidationException) {
            throw error
        } catch (error: Throwable) {
            throw SherpaModelValidationException(stage, error)
        }

    private suspend inline fun <T> validationStageSuspend(
        stage: SherpaModelValidationStage,
        crossinline block: suspend () -> T,
    ): T =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (oom: OutOfMemoryError) {
            throw oom
        } catch (error: SherpaModelValidationException) {
            throw error
        } catch (error: Throwable) {
            throw SherpaModelValidationException(stage, error)
        }

    private class SmokePcmSource(
        private val samples: ShortArray,
    ) : PcmSource {
        override val sampleRateHz = 16_000
        override val channelCount = 1
        override val totalSampleCount = samples.size.toLong()
        private var cursor = 0

        override suspend fun read(
            target: ShortArray,
            targetOffset: Int,
            maxSamples: Int,
        ): PcmReadResult? {
            if (cursor >= samples.size) return null
            val count = minOf(maxSamples, samples.size - cursor)
            samples.copyInto(
                destination = target,
                destinationOffset = targetOffset,
                startIndex = cursor,
                endIndex = cursor + count,
            )
            val start = cursor.toLong()
            cursor += count
            return PcmReadResult(
                startSampleIndex = start,
                sampleCount = count,
            )
        }

        override fun close() = Unit
    }

    private companion object {
        val SMOKE_PCM_SAMPLES =
            ShortArray(32_000) { index ->
                val period = 160
                val phase = index % period
                if (phase < period / 2) 1_024 else -1_024
            }
        val SMOKE_SPEAKER_FLOAT_SAMPLES =
            FloatArray(48_000) { index ->
                if ((index / 80) % 2 == 0) 0.02F else -0.02F
            }
    }
}
