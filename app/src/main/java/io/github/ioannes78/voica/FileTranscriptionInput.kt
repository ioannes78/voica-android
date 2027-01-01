package io.github.ioannes78.voica

import io.github.ioannes78.voica.audio.CanonicalPcmProfile
import io.github.ioannes78.voica.audio.PcmSource
import io.github.ioannes78.voica.audio.PcmSourceResolver
import io.github.ioannes78.voica.database.CanonicalTranscriptionLineage
import java.util.concurrent.CancellationException

/**
 * Freeze one existing recording/canonical asset identity and sample count.
 * Recheck around each source open; the actual Room resolver still performs
 * path, size, SHA and WAV verification. No bytes/prompt/model retained.
 * Cooperative recheck, not an OS lock against noncooperating writers.
 */
internal class BoundFileTranscriptionInput internal constructor(
    val lineage: CanonicalTranscriptionLineage,
    val totalSampleCount: Long,
    private val sourceResolver: PcmSourceResolver,
    private val loadCanonicalLineage: suspend (String, String) -> CanonicalTranscriptionLineage?,
    private val isRecordingActive: suspend (String) -> Boolean,
) : PcmSourceResolver {
    suspend fun requireCurrent() {
        if (!isRecordingActive(lineage.recordingId)) throw CancellationException("recording is being deleted")
        check(loadCanonicalLineage(lineage.recordingId, lineage.canonicalProfileId) == lineage) {
            "canonical audio lineage changed; prepare a new transcription"
        }
    }

    override suspend fun resolvePcmSource(recordingId: String): PcmSource? {
        check(recordingId == lineage.recordingId)
        requireCurrent()
        val source = sourceResolver.resolvePcmSource(recordingId) ?: return null
        try {
            check(source.sampleRateHz == CanonicalPcmProfile.SAMPLE_RATE_HZ &&
                source.channelCount == CanonicalPcmProfile.CHANNEL_COUNT &&
                source.totalSampleCount == totalSampleCount)
            requireCurrent()
            return source
        } catch (failure: Throwable) {
            try { source.close() } catch (closeFailure: Throwable) { failure.addSuppressed(closeFailure) }
            throw failure
        }
    }
}

internal suspend fun bindFileTranscriptionInput(
    recordingId: String,
    sourceResolver: PcmSourceResolver,
    loadCanonicalLineage: suspend (String, String) -> CanonicalTranscriptionLineage?,
    isRecordingActive: suspend (String) -> Boolean,
): BoundFileTranscriptionInput {
    require(recordingId.isNotBlank())
    if (!isRecordingActive(recordingId)) throw CancellationException("recording is being deleted")
    val lineage = loadCanonicalLineage(recordingId, CanonicalPcmProfile.PROFILE_ID)
        ?: error("verified canonical PCM is not ready")
    check(lineage.recordingId == recordingId && lineage.canonicalProfileId == CanonicalPcmProfile.PROFILE_ID)
    val count = sourceResolver.resolvePcmSource(recordingId)?.use { source ->
        check(source.sampleRateHz == CanonicalPcmProfile.SAMPLE_RATE_HZ &&
            source.channelCount == CanonicalPcmProfile.CHANNEL_COUNT && source.totalSampleCount >= 0L)
        source.totalSampleCount
    } ?: error("canonical PCM source is unavailable")
    return BoundFileTranscriptionInput(lineage, count, sourceResolver, loadCanonicalLineage, isRecordingActive)
        .also { it.requireCurrent() }
}
