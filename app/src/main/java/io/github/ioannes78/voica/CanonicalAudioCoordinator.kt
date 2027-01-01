package io.github.ioannes78.voica

import io.github.ioannes78.voica.audio.AudioPipelineException
import io.github.ioannes78.voica.audio.CanonicalAudioStage
import io.github.ioannes78.voica.audio.CanonicalConversionTiming
import io.github.ioannes78.voica.audio.CanonicalPcmProfile
import io.github.ioannes78.voica.audio.CompressedAudioDecoder
import io.github.ioannes78.voica.audio.CompressedAudioToCanonicalWavConverter
import io.github.ioannes78.voica.audio.PcmWavToCanonicalWavConverter
import io.github.ioannes78.voica.audio.RawOpusToCanonicalWavConverter
import io.github.ioannes78.voica.audio.RawOpusValidationResult
import io.github.ioannes78.voica.audio.RawOpusValidator
import io.github.ioannes78.voica.audio.WavParseResult
import io.github.ioannes78.voica.audio.WavPcmParser
import io.github.ioannes78.voica.database.AudioAssetRole
import io.github.ioannes78.voica.database.AudioDerivationState
import io.github.ioannes78.voica.database.AudioIntegrityState
import io.github.ioannes78.voica.database.AudioValidationState
import io.github.ioannes78.voica.database.CanonicalConversionSource
import io.github.ioannes78.voica.database.CanonicalWavRegistration
import io.github.ioannes78.voica.database.RecordingAsset
import io.github.ioannes78.voica.database.RecordingLibraryRepository
import io.github.ioannes78.voica.media.AndroidMediaDecoder
import io.github.ioannes78.voica.opus.NativeOpusBackend
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface CanonicalGenerationOutcome {
    data object Ready : CanonicalGenerationOutcome
    data object AlreadyReady : CanonicalGenerationOutcome
    data object NoSource : CanonicalGenerationOutcome
    data class Failed(
        val code: String,
        val recoverable: Boolean,
        val detail: String?,
    ) : CanonicalGenerationOutcome
}

class CanonicalAudioCoordinator(
    private val repository: RecordingLibraryRepository,
    private val recordingsRoot: File,
    private val applicationScope: CoroutineScope,
    private val mediaDecoder: CompressedAudioDecoder = AndroidMediaDecoder(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val sourceAllowed: (CanonicalConversionSource) -> Boolean = { true },
) {
    private val serial = Mutex()
    private val canonicalDir = File(recordingsRoot, CANONICAL_DIRECTORY)
    private val activeTokens = ConcurrentHashMap<String, AtomicBoolean>()
    private val activeGenerationJobs = ConcurrentHashMap<String, Job>()
    private val automaticLock = Any()
    private val automaticJobs = mutableMapOf<String, Job>()
    private val automaticRerun = mutableSetOf<String>()
    private val progressRuntime = CanonicalGenerationProgressRuntime(nowMs)
    private val performanceRuntime = CanonicalPerformanceRuntime()
    val progress = progressRuntime.progress
    val performance = performanceRuntime.latest

    fun requestAutomatic(recordingId: String) {
        synchronized(automaticLock) {
            if (automaticJobs[recordingId]?.isActive == true) {
                automaticRerun += recordingId
                return
            }

            lateinit var job: Job
            job = applicationScope.launch(start = CoroutineStart.LAZY) {
                try {
                    var rerun: Boolean
                    do {
                        synchronized(automaticLock) {
                            automaticRerun.remove(recordingId)
                        }
                        generate(recordingId)
                        rerun = synchronized(automaticLock) {
                            automaticRerun.remove(recordingId)
                        }
                    } while (rerun)
                } finally {
                    synchronized(automaticLock) {
                        if (automaticJobs[recordingId] === job) {
                            automaticJobs.remove(recordingId)
                        }
                    }
                }
            }
            automaticJobs[recordingId] = job
            job.start()
        }
    }

    fun cancel(recordingId: String) {
        progressRuntime.cancelling(recordingId)
        activeTokens[recordingId]?.set(true)
        synchronized(automaticLock) {
            automaticRerun.remove(recordingId)
            automaticJobs.remove(recordingId)?.cancel(
                CancellationException("canonical generation cancelled"),
            )
        }
        activeGenerationJobs[recordingId]?.cancel(
            CancellationException("canonical generation cancelled"),
        )
    }

    suspend fun cancelAndAwait(recordingId: String) {
        progressRuntime.cancelling(recordingId)
        val caller = currentCoroutineContext()[Job]
        activeTokens[recordingId]?.set(true)
        val jobs = linkedSetOf<Job>()
        synchronized(automaticLock) {
            automaticRerun.remove(recordingId)
            automaticJobs.remove(recordingId)?.let(jobs::add)
        }
        activeGenerationJobs[recordingId]?.let(jobs::add)

        jobs
            .filter { it !== caller }
            .forEach { it.cancel(CancellationException("recording deletion")) }
        jobs
            .filter { it !== caller }
            .forEach { runCatching { it.join() } }
    }

    suspend fun generate(recordingId: String): CanonicalGenerationOutcome =
        serial.withLock {
            val token = AtomicBoolean(false)
            val job = currentCoroutineContext()[Job]
            activeTokens[recordingId] = token
            if (job != null) {
                activeGenerationJobs[recordingId] = job
            }
            try {
                generateLocked(recordingId, token)
            } finally {
                progressRuntime.finish(recordingId)
                activeTokens.remove(recordingId, token)
                if (job != null) {
                    activeGenerationJobs.remove(recordingId, job)
                }
            }
        }

    suspend fun cleanupTransientFiles(): Long =
        serial.withLock {
            withContext(ioDispatcher) {
                canonicalDir.mkdirs()
                var reclaimed = 0L
                canonicalDir.listFiles()
                    .orEmpty()
                    .filter { it.isFile && it.name.endsWith(".part") }
                    .forEach { file ->
                        val bytes = file.length()
                        if (file.delete()) reclaimed += bytes
                    }
                reclaimed
            }
        }

    suspend fun reconcileOnStartup() {
        val interrupted = repository.loadInterruptedCanonicalDerivations(PROFILE_ID)
        cleanupTransientFiles()

        interrupted.forEach { derivation ->
            val target =
                targetFile(
                    recordingId = derivation.recordingId,
                    sourceSha256 = derivation.sourceSha256,
                    pipelineVersion = derivation.pipelineVersion,
                )
            val recovered = withContext(ioDispatcher) { inspectCanonicalFile(target) }
            if (recovered != null) {
                repository.commitCanonicalWav(
                    CanonicalWavRegistration(
                        recordingId = derivation.recordingId,
                        sourceAssetId = derivation.sourceAssetId,
                        sourceSha256 = derivation.sourceSha256,
                        profileId = derivation.profileId,
                        pipelineVersion = derivation.pipelineVersion,
                        relativePath = relativePath(target),
                        sizeBytes = target.length(),
                        sha256 = recovered.sha256,
                        sampleRateHz = CanonicalPcmProfile.SAMPLE_RATE_HZ,
                        channelCount = CanonicalPcmProfile.CHANNEL_COUNT,
                        verifiedAtMs = nowMs(),
                    ),
                )
            }
        }

        repository.reconcileInterruptedCanonicalDerivations(PROFILE_ID)
    }

    private suspend fun generateLocked(
        recordingId: String,
        cancellationToken: AtomicBoolean,
    ): CanonicalGenerationOutcome {
        val source =
            repository.loadCanonicalConversionSource(
                recordingId = recordingId,
                profileId = PROFILE_ID,
            ) ?: return CanonicalGenerationOutcome.NoSource
        // Scoped CoreQA admission before any source reads, conversion, or native decoder.
        if (!sourceAllowed(source)) return CanonicalGenerationOutcome.NoSource
        val generationStartedNanos = System.nanoTime()

        val existingCanonical = source.existingCanonical
        if (
            source.derivationState == AudioDerivationState.READY &&
            existingCanonical != null &&
            withContext(ioDispatcher) { isCanonicalAssetValid(existingCanonical) }
        ) {
            return CanonicalGenerationOutcome.AlreadyReady
        }

        existingCanonical?.let { existing ->
            val valid = withContext(ioDispatcher) { isCanonicalAssetValid(existing) }
            if (!valid) {
                repository.markAssetIntegrity(
                    assetId = existing.assetId,
                    integrityState = AudioIntegrityState.CORRUPTED,
                    validationState = AudioValidationState.CORRUPTED,
                )
            }
        }

        val sourceFile =
            runCatching {
                managedFile(source.sourceRelativePath)
            }.getOrElse { error ->
                return fail(
                    source = source,
                    code = "RAW_FILE_MISSING",
                    recoverable = false,
                    detail = error.message,
                )
            }

        if (!sourceFile.isFile) {
            repository.markAssetIntegrity(
                assetId = source.sourceAssetId,
                integrityState = AudioIntegrityState.MISSING,
                validationState = AudioValidationState.CORRUPTED,
            )
            return fail(
                source = source,
                code = "RAW_FILE_MISSING",
                recoverable = false,
                detail = source.sourceRelativePath,
            )
        }
        if (sourceFile.length() != source.sourceSizeBytes) {
            repository.markAssetIntegrity(
                assetId = source.sourceAssetId,
                integrityState = AudioIntegrityState.CORRUPTED,
                validationState = AudioValidationState.CORRUPTED,
            )
            return fail(
                source = source,
                code = "RAW_SIZE_MISMATCH",
                recoverable = false,
                detail = "expected=${source.sourceSizeBytes} actual=${sourceFile.length()}",
            )
        }

        progressRuntime.begin(
            recordingId = source.recordingId,
            totalDurationUs = sourceDurationUs(source),
        )

        val sourceVerificationStarted = System.nanoTime()
        val verifiedSourceSha = withContext(ioDispatcher) { sha256(sourceFile) }
        val timingContext =
            GenerationTimingContext(
                generationStartedNanos = generationStartedNanos,
                sourceVerificationNanos = System.nanoTime() - sourceVerificationStarted,
            )
        if (!verifiedSourceSha.equals(source.sourceSha256, ignoreCase = true)) {
            repository.markAssetIntegrity(
                assetId = source.sourceAssetId,
                integrityState = AudioIntegrityState.CORRUPTED,
                validationState = AudioValidationState.CORRUPTED,
            )
            return fail(
                source = source,
                code = "RAW_SHA_MISMATCH",
                recoverable = false,
                detail = "source SHA-256 no longer matches Room",
            )
        }

        repository.updateCanonicalDerivation(
            recordingId = source.recordingId,
            sourceAssetId = source.sourceAssetId,
            sourceSha256 = source.sourceSha256,
            profileId = PROFILE_ID,
            pipelineVersion = PIPELINE_VERSION,
            state = AudioDerivationState.PREPARING,
        )

        val callerJob = currentCoroutineContext()[Job]
        return try {
            when (source.sourceRole) {
                AudioAssetRole.DEVICE_OPUS ->
                    generateFromOpus(
                        source,
                        sourceFile,
                        callerJob,
                        cancellationToken,
                        timingContext,
                    )

                AudioAssetRole.DEVICE_WAV ->
                    generateFromWav(
                        source,
                        sourceFile,
                        callerJob,
                        cancellationToken,
                        timingContext,
                    )

                AudioAssetRole.IMPORTED_ORIGINAL ->
                    generateFromImportedOriginal(
                        source,
                        sourceFile,
                        callerJob,
                        cancellationToken,
                        timingContext,
                    )

                else ->
                    fail(
                        source = source,
                        code = "UNSUPPORTED_CONTAINER",
                        recoverable = false,
                        detail = "unsupported source role=${source.sourceRole}",
                    )
            }
        } catch (error: CancellationException) {
            withContext(NonCancellable) {
                terminalFailure(
                    source = source,
                    state = AudioDerivationState.CANCELLED,
                    code = "USER_CANCELLED",
                    detail = "conversion cancelled",
                )
            }
            throw error
        } catch (error: AudioPipelineException) {
            val cancelled = error.code == "USER_CANCELLED"
            withContext(NonCancellable) {
                terminalFailure(
                    source = source,
                    state =
                        when {
                            cancelled -> AudioDerivationState.CANCELLED
                            error.recoverable -> AudioDerivationState.FAILED_RECOVERABLE
                            else -> AudioDerivationState.FAILED_PERMANENT
                        },
                    code = error.code,
                    detail = error.message,
                )
            }
            CanonicalGenerationOutcome.Failed(
                code = error.code,
                recoverable = error.recoverable,
                detail = error.message,
            )
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                terminalFailure(
                    source = source,
                    state = AudioDerivationState.FAILED_RECOVERABLE,
                    code = "LOCAL_WRITE_FAILED",
                    detail = error.message ?: error::class.java.simpleName,
                )
            }
            CanonicalGenerationOutcome.Failed(
                code = "LOCAL_WRITE_FAILED",
                recoverable = true,
                detail = error.message,
            )
        }
    }

    private suspend fun generateFromOpus(
        source: CanonicalConversionSource,
        sourceFile: File,
        callerJob: Job?,
        cancellationToken: AtomicBoolean,
        timingContext: GenerationTimingContext,
    ): CanonicalGenerationOutcome {
        val backend = NativeOpusBackend()
        val validation = withContext(ioDispatcher) { RawOpusValidator(backend).validate(sourceFile) }
        val valid = validation as? RawOpusValidationResult.Valid
        if (valid == null) {
            repository.updateSourceValidation(
                assetId = source.sourceAssetId,
                validationState = AudioValidationState.UNSUPPORTED,
                container = "DEVICE_RAW_CANDIDATE",
                codec = "OPUS",
            )
            val unsupported = validation as RawOpusValidationResult.UnsupportedFraming
            throw AudioPipelineException(
                code = "UNSUPPORTED_FRAMING",
                recoverable = false,
                message = unsupported.detail,
            )
        }

        repository.updateSourceValidation(
            assetId = source.sourceAssetId,
            validationState = AudioValidationState.VALID,
            container = "RAW_OPUS",
            codec = "OPUS",
            channelCount = valid.value.channelCount,
        )
        progressRuntime.stage(
            recordingId = source.recordingId,
            phase = CanonicalGenerationPhase.PREPARING,
            totalDurationUs = valid.value.decodedDurationUs,
        )

        ensureCapacity(valid.value.decodedDurationUs)
        val target = targetFile(source.recordingId, source.sourceSha256, PIPELINE_VERSION)
        val result =
            withContext(ioDispatcher) {
                RawOpusToCanonicalWavConverter(
                    inspector = backend,
                    decoderFactory = backend,
                ).convert(
                    sourceFile = sourceFile,
                    targetFile = target,
                    expectedSourceSha256 = source.sourceSha256,
                    verifiedSourceSha256 = source.sourceSha256,
                    prevalidated = valid.value,
                    isCancelled = {
                        cancellationToken.get() || callerJob?.isActive == false
                    },
                    onStage = { stage -> persistStageBlocking(source, stage) },
                    onProgress = { work ->
                        progressRuntime.work(source.recordingId, work)
                    },
                )
            }

        return commitResult(
            source = source,
            target = target,
            sizeBytes = result.wav.sizeBytes,
            sha256 = result.wav.sha256,
            conversionTiming = result.timing,
            timingContext = timingContext,
            sourceDurationUs = valid.value.decodedDurationUs,
        )
    }

    private suspend fun generateFromImportedOriginal(
        source: CanonicalConversionSource,
        sourceFile: File,
        callerJob: Job?,
        cancellationToken: AtomicBoolean,
        timingContext: GenerationTimingContext,
    ): CanonicalGenerationOutcome =
        when (source.sourceContainer) {
            "WAV" ->
                generateFromWav(
                    source,
                    sourceFile,
                    callerJob,
                    cancellationToken,
                    timingContext,
                )

            "RAW_OPUS" ->
                generateFromOpus(
                    source,
                    sourceFile,
                    callerJob,
                    cancellationToken,
                    timingContext,
                )

            "MP3", "MP4", "AAC_ADTS", "FLAC", "OGG_OPUS" ->
                generateFromCompressedMedia(
                    source,
                    sourceFile,
                    callerJob,
                    cancellationToken,
                    timingContext,
                )

            else ->
                fail(
                    source = source,
                    code = "UNSUPPORTED_CONTAINER",
                    recoverable = false,
                    detail = "unsupported imported container=" + source.sourceContainer,
                )
        }

    private suspend fun generateFromCompressedMedia(
        source: CanonicalConversionSource,
        sourceFile: File,
        callerJob: Job?,
        cancellationToken: AtomicBoolean,
        timingContext: GenerationTimingContext,
    ): CanonicalGenerationOutcome {
        val durationUs = sourceDurationUs(source) ?: 0L
        ensureCapacity(durationUs)

        val target =
            targetFile(
                source.recordingId,
                source.sourceSha256,
                PIPELINE_VERSION,
            )
        val result =
            withContext(ioDispatcher) {
                CompressedAudioToCanonicalWavConverter(mediaDecoder)
                    .convert(
                        sourceFile = sourceFile,
                        targetFile = target,
                        expectedSourceSha256 = source.sourceSha256,
                        verifiedSourceSha256 = source.sourceSha256,
                        knownDurationUs = durationUs.takeIf { it > 0L },
                        isCancelled = {
                            cancellationToken.get() || callerJob?.isActive == false
                        },
                        onStage = { stage -> persistStageBlocking(source, stage) },
                        onProgress = { work ->
                            progressRuntime.work(source.recordingId, work)
                        },
                    )
            }

        return commitResult(
            source = source,
            target = target,
            sizeBytes = result.wav.sizeBytes,
            sha256 = result.wav.sha256,
            conversionTiming = result.timing,
            timingContext = timingContext,
            sourceDurationUs = durationUs.takeIf { it > 0L } ?: result.wav.durationUs,
        )
    }

    private suspend fun generateFromWav(
        source: CanonicalConversionSource,
        sourceFile: File,
        callerJob: Job?,
        cancellationToken: AtomicBoolean,
        timingContext: GenerationTimingContext,
    ): CanonicalGenerationOutcome {
        val parsed = withContext(ioDispatcher) { WavPcmParser.parse(sourceFile) }
        val info = (parsed as? WavParseResult.Valid)?.info
        if (info == null) {
            repository.updateSourceValidation(
                assetId = source.sourceAssetId,
                validationState = AudioValidationState.INVALID,
                container = "WAV",
                codec = null,
            )
            throw AudioPipelineException(
                code = "WAV_HEADER_FAILED",
                recoverable = false,
                message = (parsed as? WavParseResult.Invalid)?.reason ?: "invalid WAV",
            )
        }
        if (!info.isPcm || info.bitsPerSample != 16) {
            repository.updateSourceValidation(
                assetId = source.sourceAssetId,
                validationState = AudioValidationState.UNSUPPORTED,
                container = "WAV",
                codec = null,
                sampleRateHz = info.sampleRateHz,
                channelCount = info.channelCount,
            )
            throw AudioPipelineException(
                code = "UNSUPPORTED_WAV_PCM",
                recoverable = false,
                message = "WAV is not PCM16",
            )
        }

        repository.updateSourceValidation(
            assetId = source.sourceAssetId,
            validationState = AudioValidationState.VALID,
            container = "WAV",
            codec = "PCM",
            sampleRateHz = info.sampleRateHz,
            channelCount = info.channelCount,
        )
        progressRuntime.stage(
            recordingId = source.recordingId,
            phase = CanonicalGenerationPhase.PREPARING,
            totalDurationUs = info.durationUs,
        )

        if (info.isCanonical) {
            persistStage(source, CanonicalAudioStage.VERIFYING)
            progressRuntime.stage(
                recordingId = source.recordingId,
                phase = CanonicalGenerationPhase.COMMITTING,
                totalDurationUs = info.durationUs,
                cancellable = false,
            )
            val roomCommitStarted = System.nanoTime()
            repository.updateCanonicalDerivation(
                recordingId = source.recordingId,
                sourceAssetId = source.sourceAssetId,
                sourceSha256 = source.sourceSha256,
                profileId = PROFILE_ID,
                pipelineVersion = PIPELINE_VERSION,
                state = AudioDerivationState.COMMITTING,
            )
            repository.commitCanonicalWav(
                CanonicalWavRegistration(
                    recordingId = source.recordingId,
                    sourceAssetId = source.sourceAssetId,
                    sourceSha256 = source.sourceSha256,
                    profileId = PROFILE_ID,
                    pipelineVersion = PIPELINE_VERSION,
                    relativePath = source.sourceRelativePath,
                    sizeBytes = source.sourceSizeBytes,
                    sha256 = source.sourceSha256,
                    sampleRateHz = CanonicalPcmProfile.SAMPLE_RATE_HZ,
                    channelCount = CanonicalPcmProfile.CHANNEL_COUNT,
                    verifiedAtMs = nowMs(),
                ),
            )
            val roomCommitNanos = System.nanoTime() - roomCommitStarted
            cleanupPreviousCanonical(source, source.sourceRelativePath)
            publishPerformance(
                source = source,
                timingContext = timingContext,
                conversionTiming = null,
                roomCommitNanos = roomCommitNanos,
                durationUs = info.durationUs,
            )
            return CanonicalGenerationOutcome.Ready
        }

        ensureCapacity(info.durationUs)
        val target = targetFile(source.recordingId, source.sourceSha256, PIPELINE_VERSION)
        val result =
            withContext(ioDispatcher) {
                PcmWavToCanonicalWavConverter().convert(
                    sourceFile = sourceFile,
                    targetFile = target,
                    expectedSourceSha256 = source.sourceSha256,
                    verifiedSourceSha256 = source.sourceSha256,
                    isCancelled = {
                        cancellationToken.get() || callerJob?.isActive == false
                    },
                    onStage = { stage -> persistStageBlocking(source, stage) },
                    onProgress = { work ->
                        progressRuntime.work(source.recordingId, work)
                    },
                )
            }

        return commitResult(
            source = source,
            target = target,
            sizeBytes = result.wav.sizeBytes,
            sha256 = result.wav.sha256,
            conversionTiming = result.timing,
            timingContext = timingContext,
            sourceDurationUs = info.durationUs,
        )
    }

    private suspend fun commitResult(
        source: CanonicalConversionSource,
        target: File,
        sizeBytes: Long,
        sha256: String,
        conversionTiming: CanonicalConversionTiming,
        timingContext: GenerationTimingContext,
        sourceDurationUs: Long,
    ): CanonicalGenerationOutcome {
        val parsed = withContext(ioDispatcher) { WavPcmParser.parse(target) }
        val info = (parsed as? WavParseResult.Valid)?.info
        if (info == null || !info.isCanonical) {
            throw AudioPipelineException(
                code = "DERIVED_FILE_CORRUPTED",
                recoverable = true,
                message = "generated WAV failed canonical verification",
            )
        }

        progressRuntime.stage(
            recordingId = source.recordingId,
            phase = CanonicalGenerationPhase.COMMITTING,
            totalDurationUs = info.durationUs,
            cancellable = false,
        )
        val roomCommitStarted = System.nanoTime()
        repository.updateCanonicalDerivation(
            recordingId = source.recordingId,
            sourceAssetId = source.sourceAssetId,
            sourceSha256 = source.sourceSha256,
            profileId = PROFILE_ID,
            pipelineVersion = PIPELINE_VERSION,
            state = AudioDerivationState.COMMITTING,
        )
        val relative = relativePath(target)
        repository.commitCanonicalWav(
            CanonicalWavRegistration(
                recordingId = source.recordingId,
                sourceAssetId = source.sourceAssetId,
                sourceSha256 = source.sourceSha256,
                profileId = PROFILE_ID,
                pipelineVersion = PIPELINE_VERSION,
                relativePath = relative,
                sizeBytes = sizeBytes,
                sha256 = sha256,
                sampleRateHz = CanonicalPcmProfile.SAMPLE_RATE_HZ,
                channelCount = CanonicalPcmProfile.CHANNEL_COUNT,
                verifiedAtMs = nowMs(),
            ),
        )
        val roomCommitNanos = System.nanoTime() - roomCommitStarted
        cleanupPreviousCanonical(source, relative)
        publishPerformance(
            source = source,
            timingContext = timingContext,
            conversionTiming = conversionTiming,
            roomCommitNanos = roomCommitNanos,
            durationUs = sourceDurationUs.takeIf { it > 0L } ?: info.durationUs,
        )
        return CanonicalGenerationOutcome.Ready
    }

    private suspend fun fail(
        source: CanonicalConversionSource,
        code: String,
        recoverable: Boolean,
        detail: String?,
    ): CanonicalGenerationOutcome {
        terminalFailure(
            source = source,
            state =
                if (recoverable) {
                    AudioDerivationState.FAILED_RECOVERABLE
                } else {
                    AudioDerivationState.FAILED_PERMANENT
                },
            code = code,
            detail = detail,
        )
        return CanonicalGenerationOutcome.Failed(code, recoverable, detail)
    }

    private suspend fun terminalFailure(
        source: CanonicalConversionSource,
        state: String,
        code: String,
        detail: String?,
    ) {
        repository.updateCanonicalDerivation(
            recordingId = source.recordingId,
            sourceAssetId = source.sourceAssetId,
            sourceSha256 = source.sourceSha256,
            profileId = PROFILE_ID,
            pipelineVersion = PIPELINE_VERSION,
            state = state,
            errorCode = code,
            errorDetail = detail,
        )
    }

    private fun persistStageBlocking(
        source: CanonicalConversionSource,
        stage: CanonicalAudioStage,
    ) {
        runBlocking {
            persistStage(source, stage)
        }
    }

    private suspend fun persistStage(
        source: CanonicalConversionSource,
        stage: CanonicalAudioStage,
    ) {
        progressRuntime.stage(
            recordingId = source.recordingId,
            phase =
                when (stage) {
                    CanonicalAudioStage.DECODING -> CanonicalGenerationPhase.DECODING
                    CanonicalAudioStage.NORMALIZING -> CanonicalGenerationPhase.NORMALIZING
                    CanonicalAudioStage.WRITING -> CanonicalGenerationPhase.WRITING
                    CanonicalAudioStage.VERIFYING -> CanonicalGenerationPhase.VERIFYING
                },
            cancellable = stage != CanonicalAudioStage.VERIFYING,
        )
        repository.updateCanonicalDerivation(
            recordingId = source.recordingId,
            sourceAssetId = source.sourceAssetId,
            sourceSha256 = source.sourceSha256,
            profileId = PROFILE_ID,
            pipelineVersion = PIPELINE_VERSION,
            state =
                when (stage) {
                    CanonicalAudioStage.DECODING -> AudioDerivationState.DECODING
                    CanonicalAudioStage.NORMALIZING -> AudioDerivationState.NORMALIZING
                    CanonicalAudioStage.WRITING -> AudioDerivationState.WRITING
                    CanonicalAudioStage.VERIFYING -> AudioDerivationState.VERIFYING
                },
        )
    }

    private fun publishPerformance(
        source: CanonicalConversionSource,
        timingContext: GenerationTimingContext,
        conversionTiming: CanonicalConversionTiming?,
        roomCommitNanos: Long,
        durationUs: Long,
    ) {
        performanceRuntime.publish(
            CanonicalPerformanceSnapshot(
                recordingId = source.recordingId,
                sourceRole = source.sourceRole,
                sourceContainer = source.sourceContainer,
                sourceBytes = source.sourceSizeBytes,
                sourceDurationUs = durationUs.takeIf { it > 0L },
                sourceVerificationNanos = timingContext.sourceVerificationNanos,
                conversion = conversionTiming,
                roomCommitNanos = roomCommitNanos,
                totalWallNanos = System.nanoTime() - timingContext.generationStartedNanos,
                completedAtMs = nowMs(),
            ),
        )
    }

    private fun sourceDurationUs(source: CanonicalConversionSource): Long? =
        (source.mediaDurationMs ?: source.deviceReportedDurationMs)
            ?.coerceAtLeast(0L)
            ?.times(1_000L)
            ?.takeIf { it > 0L }

    private fun ensureCapacity(durationUs: Long) {
        val outputBytes =
            (
                durationUs.coerceAtLeast(0L) *
                    CanonicalPcmProfile.BYTES_PER_SECOND /
                    1_000_000L
            ).coerceAtLeast(MINIMUM_OUTPUT_ESTIMATE_BYTES) + WAV_HEADER_BYTES
        val margin = maxOf(MINIMUM_STORAGE_MARGIN_BYTES, outputBytes / 10L)
        val required = outputBytes + margin
        val available = canonicalDir.parentFile?.usableSpace ?: recordingsRoot.usableSpace
        if (available < required) {
            throw AudioPipelineException(
                code = "INSUFFICIENT_STORAGE",
                recoverable = true,
                message = "required=$required available=$available",
            )
        }
    }

    private fun targetFile(
        recordingId: String,
        sourceSha256: String,
        pipelineVersion: Int,
    ): File {
        canonicalDir.mkdirs()
        return File(
            canonicalDir,
            "$recordingId-${sourceSha256.take(SHA_PATH_PREFIX)}-v$pipelineVersion.wav",
        )
    }

    private fun managedFile(relativePath: String): File {
        val root = recordingsRoot.canonicalFile
        val candidate = File(recordingsRoot, relativePath).canonicalFile
        require(
            candidate.path == root.path ||
                candidate.path.startsWith(root.path + File.separator),
        ) {
            "asset escapes recordings root"
        }
        return candidate
    }

    private fun relativePath(file: File): String {
        val root = recordingsRoot.canonicalFile.toPath()
        val candidate = file.canonicalFile.toPath()
        require(candidate.startsWith(root)) { "asset escapes recordings root" }
        return root.relativize(candidate)
            .toString()
            .replace(File.separatorChar, '/')
    }

    private fun cleanupPreviousCanonical(
        source: CanonicalConversionSource,
        newRelativePath: String,
    ) {
        val previous = source.existingCanonical ?: return
        if (
            previous.relativePath == newRelativePath ||
            !previous.relativePath.startsWith("$CANONICAL_DIRECTORY/")
        ) {
            return
        }
        runCatching { managedFile(previous.relativePath).delete() }
    }

    private fun isCanonicalAssetValid(asset: RecordingAsset): Boolean {
        val file = runCatching { managedFile(asset.relativePath) }.getOrNull() ?: return false
        if (!file.isFile || file.length() != asset.sizeBytes) return false
        if (!sha256(file).equals(asset.sha256, ignoreCase = true)) return false
        val parsed = WavPcmParser.parse(file)
        return parsed is WavParseResult.Valid && parsed.info.isCanonical
    }

    private data class CanonicalInspection(
        val sha256: String,
    )

    private data class GenerationTimingContext(
        val generationStartedNanos: Long,
        val sourceVerificationNanos: Long,
    )

    private fun inspectCanonicalFile(file: File): CanonicalInspection? {
        if (!file.isFile) return null
        val parsed = WavPcmParser.parse(file)
        if (parsed !is WavParseResult.Valid || !parsed.info.isCanonical) return null
        return CanonicalInspection(sha256 = sha256(file))
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(HASH_BUFFER_BYTES).use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }

    companion object {
        const val PROFILE_ID = CanonicalPcmProfile.PROFILE_ID
        const val PIPELINE_VERSION = 1

        private const val CANONICAL_DIRECTORY = "canonical"
        private const val SHA_PATH_PREFIX = 12
        private const val HASH_BUFFER_BYTES = 64 * 1024
        private const val WAV_HEADER_BYTES = 44L
        private const val MINIMUM_OUTPUT_ESTIMATE_BYTES = 1L * 1024L * 1024L
        private const val MINIMUM_STORAGE_MARGIN_BYTES = 8L * 1024L * 1024L
    }
}
