package io.github.ioannes78.voica

import io.github.ioannes78.voica.database.CanonicalTranscriptionLineage
import io.github.ioannes78.voica.database.NewTranscriptionRequest
import io.github.ioannes78.voica.database.TranscriptionModeValue
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.sherpa.SherpaRuntime
import io.github.ioannes78.voica.transcript.TranscriptionMode
import java.security.MessageDigest

/** Metadata only: the original persistence contract, with no installed paths or engine. */
internal data class FileTranscriptionModelMetadata(
    val vad: ModelDescriptorSnapshot,
    val firstPass: ModelDescriptorSnapshot?,
    val punctuation: ModelDescriptorSnapshot?,
    val secondPass: ModelDescriptorSnapshot?,
    val timelineAlignment: ModelDescriptorSnapshot?,
    val realtimeAsrChoice: RealtimeAsrModelChoice,
    val offlineAsrQualityChoice: OfflineAsrQualityChoice,
    val realtimeSettings: LocalRealtimeAsrSettings,
    val performance: ResolvedSpeechPerformance,
    val senseVoiceSettings: LocalSenseVoiceSettings,
    val funAsrSettings: LocalFunAsrSettings,
    val qwenSettings: LocalQwenAsrSettings,
    val vadSettings: LocalVadSettings,
) {
    val all: List<ModelDescriptorSnapshot>
        get() = listOfNotNull(vad, firstPass, punctuation, secondPass, timelineAlignment)
            .distinctBy { Triple(it.descriptor.modelId, it.descriptor.version, it.descriptor.revision) }
}

/** The single existing transcription version and config serialization contract.
 * Both regular transcription and the scoped product preparation reuse it.
 */
internal object FileTranscriptionRequestFactory {
    fun build(
        recordingId: String,
        mode: TranscriptionMode,
        lineage: CanonicalTranscriptionLineage,
        totalSampleCount: Long,
        models: FileTranscriptionModelMetadata,
    ): NewTranscriptionRequest {
        val modelList = models.all
        val lineageAsr =
            when (mode) {
                TranscriptionMode.FAST -> checkNotNull(models.firstPass)
                TranscriptionMode.HIGH_QUALITY ->
                    models.timelineAlignment ?: checkNotNull(models.secondPass)
            }
        return NewTranscriptionRequest(
            recordingId = recordingId,
            mode =
                when (mode) {
                    TranscriptionMode.FAST -> TranscriptionModeValue.FAST
                    TranscriptionMode.HIGH_QUALITY -> TranscriptionModeValue.HIGH_QUALITY
                },
            sourceCanonicalAssetId = lineage.canonicalAssetId,
            sourceCanonicalSha256 = lineage.canonicalSha256,
            canonicalProfileId = lineage.canonicalProfileId,
            totalSampleCount = totalSampleCount,
            pipelineVersion = 2,
            runtimeId = SherpaRuntime.RUNTIME_ID,
            runtimeVersion = SherpaRuntime.RUNTIME_VERSION,
            vadModelId = models.vad.descriptor.modelId,
            vadModelVersion = models.vad.descriptor.version,
            firstPassAsrModelId = lineageAsr.descriptor.modelId,
            firstPassAsrModelVersion = lineageAsr.descriptor.version,
            secondPassAsrModelId = models.secondPass?.descriptor?.modelId,
            secondPassAsrModelVersion = models.secondPass?.descriptor?.version,
            punctuationModelId = models.punctuation?.descriptor?.modelId,
            punctuationModelVersion = models.punctuation?.descriptor?.version,
            languageConfig = models.effectiveLanguageConfig(),
            configSnapshot = configSnapshot(mode, models),
            modelManifestDigest = lineageDigest(modelList),
            vadModelRevision = models.vad.descriptor.revision,
            firstPassAsrModelRevision = lineageAsr.descriptor.revision,
            secondPassAsrModelRevision = models.secondPass?.descriptor?.revision,
            punctuationModelRevision = models.punctuation?.descriptor?.revision,
            configSnapshotSchemaVersion = 2,
            requestedConfigSnapshot = requestedConfigSnapshot(mode, models),
            effectiveConfigSnapshot = effectiveConfigSnapshot(mode, models),
        )
    }

    private fun configSnapshot(
        mode: TranscriptionMode,
        models: FileTranscriptionModelMetadata,
    ): String {
        val requested = requestedConfigSnapshot(mode, models)
        val effective = effectiveConfigSnapshot(mode, models)
        return "{\"schemaVersion\":2,\"requested\":$requested,\"effective\":$effective}"
    }

    private fun requestedConfigSnapshot(
        mode: TranscriptionMode,
        models: FileTranscriptionModelMetadata,
    ): String =
        buildString {
            append("{\"schemaVersion\":2,\"mode\":")
            appendJsonString(mode.name)
            append(",\"language\":")
            appendJsonString(models.effectiveLanguageConfig())
            append(",\"realtimeAsrModel\":")
            appendJsonString(models.realtimeAsrChoice.name)
            append(",\"offlineAsrQuality\":")
            appendJsonString(models.offlineAsrQualityChoice.name)
            append(",\"realtimeDecoder\":")
            appendRealtimeRequestedSnapshot(models.realtimeSettings)
            append(",\"performanceProfile\":")
            appendJsonString(models.performance.profile.name)
            append(",\"requestedThreads\":")
            val requestedThreads = models.performance.requestedThreads
            if (requestedThreads == null) append("null") else append(requestedThreads)
            if (
                mode == TranscriptionMode.HIGH_QUALITY &&
                models.offlineAsrQualityChoice == OfflineAsrQualityChoice.BALANCED
            ) {
                append(",\"senseVoice\":")
                appendSenseVoiceSnapshot(models.senseVoiceSettings)
            }
            if (
                mode == TranscriptionMode.HIGH_QUALITY &&
                models.secondPass?.descriptor?.modelId == Stage13AOfflineModelIds.FUNASR_NANO
            ) {
                append(",\"funAsrNano\":")
                appendFunAsrNanoSnapshot(models.funAsrSettings)
            }
            if (
                mode == TranscriptionMode.HIGH_QUALITY &&
                models.secondPass?.descriptor?.modelId == Stage13AOfflineModelIds.QWEN3_ASR
            ) {
                append(",\"qwen\":")
                appendQwenSnapshot(models.qwenSettings)
            }
            append(",\"vad\":")
            appendVadSnapshot(models.vadSettings)
            append('}')
        }

    private fun effectiveConfigSnapshot(
        mode: TranscriptionMode,
        models: FileTranscriptionModelMetadata,
    ): String =
        buildString {
            append("{\"schemaVersion\":2,\"mode\":")
            appendJsonString(mode.name)
            append(",\"language\":")
            appendJsonString(models.effectiveLanguageConfig())
            append(",\"pipeline\":")
            appendJsonString(
                if (mode == TranscriptionMode.HIGH_QUALITY) {
                    "OFFLINE_DIRECT"
                } else {
                    "STREAMING_FIRST_PASS"
                },
            )
            append(",\"realtimeAsrModelId\":")
            val realtimeModel = models.firstPass
            if (realtimeModel == null) {
                append("null")
            } else {
                appendJsonString(realtimeModel.descriptor.modelId)
            }
            append(",\"realtimeAsrFallbackUsed\":false")
            append(",\"realtimeDecoder\":")
            if (realtimeModel == null) {
                append("null")
            } else {
                appendRealtimeEffectiveSnapshot(
                    models.realtimeSettings.resolveFor(
                        realtimeModel.descriptor.capabilities.supportedParameters,
                    ),
                )
            }
            append(",\"offlineAsrModelId\":")
            val offlineAsrModelId = models.secondPass?.descriptor?.modelId
            if (offlineAsrModelId == null) append("null") else appendJsonString(offlineAsrModelId)
            append(",\"offlineAsrQuality\":")
            appendJsonString(models.offlineAsrQualityChoice.name)
            append(",\"timelineAlignmentModelId\":")
            val timelineAlignmentModelId = models.timelineAlignment?.descriptor?.modelId
            if (timelineAlignmentModelId == null) {
                append("null")
            } else {
                appendJsonString(timelineAlignmentModelId)
            }
            append(",\"punctuationModelId\":")
            val punctuationModelId = models.punctuation?.descriptor?.modelId
            if (punctuationModelId == null) {
                append("null")
            } else {
                appendJsonString(punctuationModelId)
            }
            append(",\"performanceProfile\":")
            appendJsonString(models.performance.profile.name)
            append(",\"effectiveThreads\":")
            append(models.performance.effectiveThreads)
            append(",\"logicalProcessors\":")
            append(models.performance.logicalProcessors)
            if (offlineAsrModelId == Stage13AOfflineModelIds.SENSEVOICE) {
                append(",\"senseVoice\":")
                appendSenseVoiceSnapshot(models.senseVoiceSettings)
            }
            if (offlineAsrModelId == Stage13AOfflineModelIds.FUNASR_NANO) {
                append(",\"funAsrNano\":")
                appendFunAsrNanoSnapshot(models.funAsrSettings)
            }
            if (offlineAsrModelId == Stage13AOfflineModelIds.QWEN3_ASR) {
                append(",\"qwen\":")
                appendQwenSnapshot(models.qwenSettings)
            }
            append(",\"vad\":")
            appendVadSnapshot(models.vadSettings)
            append(",\"vadWindowSizeSamples\":512")
            append(",\"runtime\":{\"id\":")
            appendJsonString(SherpaRuntime.RUNTIME_ID)
            append(",\"version\":")
            appendJsonString(SherpaRuntime.RUNTIME_VERSION)
            append(",\"provider\":")
            appendJsonString(SherpaRuntime.PROVIDER_CPU)
            append("},\"models\":[")
            models.all.forEachIndexed { index, model ->
                if (index > 0) append(',')
                append("{\"id\":")
                appendJsonString(model.descriptor.modelId)
                append(",\"kind\":")
                appendJsonString(model.descriptor.kind.name)
                append(",\"version\":")
                appendJsonString(model.descriptor.version)
                append(",\"revision\":").append(model.descriptor.revision)
                append(",\"runtimeId\":")
                appendJsonString(model.descriptor.runtimeId)
                append(",\"runtimeModelType\":")
                val runtimeModelType = model.descriptor.runtimeModelType
                if (runtimeModelType == null) append("null") else appendJsonString(runtimeModelType)
                append(",\"quantization\":")
                val quantization = model.descriptor.quantization
                if (quantization == null) append("null") else appendJsonString(quantization)
                append(",\"manifestDigest\":")
                appendJsonString(model.manifestDigest)
                append('}')
            }
            append("]}")
        }

    private fun FileTranscriptionModelMetadata.effectiveLanguageConfig(): String =
        if (secondPass?.descriptor?.modelId == Stage13AOfflineModelIds.SENSEVOICE) {
            senseVoiceSettings.language.runtimeValue.ifBlank { "auto" }
        } else {
            "auto"
        }

    private fun StringBuilder.appendSenseVoiceSnapshot(settings: LocalSenseVoiceSettings) {
        append("{\"language\":")
        appendJsonString(settings.language.runtimeValue.ifBlank { "auto" })
        append(",\"useInverseTextNormalization\":")
            .append(settings.useInverseTextNormalization)
        append('}')
    }

    private fun StringBuilder.appendRealtimeRequestedSnapshot(
        settings: LocalRealtimeAsrSettings,
    ) {
        append("{\"decodingMethod\":")
        appendJsonString(settings.decodingMethod.runtimeValue)
        append(",\"maxActivePaths\":").append(settings.maxActivePaths)
        append('}')
    }

    private fun StringBuilder.appendRealtimeEffectiveSnapshot(
        settings: ResolvedRealtimeAsrSettings,
    ) {
        append("{\"decodingMethod\":")
        appendJsonString(settings.decodingMethod.runtimeValue)
        append(",\"maxActivePaths\":").append(settings.maxActivePaths)
        append('}')
    }

    private fun StringBuilder.appendFunAsrNanoSnapshot(settings: LocalFunAsrSettings) {
        append("{\"maxNewTokens\":512")
        append(",\"temperature\":1.0E-6")
        append(",\"topP\":0.8")
        append(",\"seed\":42")
        append(",\"language\":\"auto\"")
        append(",\"useInverseTextNormalization\":")
            .append(settings.useInverseTextNormalization)
        append(",\"hotwords\":")
        appendJsonString(settings.hotwords)
        append('}')
    }

    private fun StringBuilder.appendQwenSnapshot(settings: LocalQwenAsrSettings) {
        append("{\"maxTotalLen\":").append(settings.maxTotalLen)
        append(",\"maxNewTokens\":").append(settings.maxNewTokens)
        append(",\"temperature\":").append(settings.temperature)
        append(",\"topP\":").append(settings.topP)
        append(",\"seed\":").append(settings.seed)
        append(",\"hotwords\":")
        appendJsonString(settings.hotwords)
        append('}')
    }

    private fun StringBuilder.appendVadSnapshot(settings: LocalVadSettings) {
        append("{\"threshold\":").append(settings.threshold)
        append(",\"minSilenceDurationSeconds\":").append(settings.minSilenceDurationSeconds)
        append(",\"minSpeechDurationSeconds\":").append(settings.minSpeechDurationSeconds)
        append(",\"maxSpeechDurationSeconds\":").append(settings.maxSpeechDurationSeconds)
        append('}')
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> {
                    if (char.code < 0x20) {
                        append("\\u")
                        append(char.code.toString(16).padStart(4, '0'))
                    } else {
                        append(char)
                    }
                }
            }
        }
        append('"')
    }

    private fun lineageDigest(models: List<ModelDescriptorSnapshot>): String {
        val canonical =
            models.sortedBy { it.descriptor.modelId }
                .joinToString("\n") { model ->
                    model.descriptor.modelId + "|" +
                        model.descriptor.version + "|" +
                        model.descriptor.revision + "|" +
                        model.manifestDigest
                }
        val digest =
            MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }
}
