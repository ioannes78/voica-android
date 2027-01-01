package io.github.ioannes78.voica

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ioannes78.voica.audio.PcmReadResult
import io.github.ioannes78.voica.audio.PcmSource
import io.github.ioannes78.voica.audio.PcmSourceResolver
import io.github.ioannes78.voica.database.AudioAssetEntity
import io.github.ioannes78.voica.database.AudioAssetRole
import io.github.ioannes78.voica.database.AudioDerivationEntity
import io.github.ioannes78.voica.database.AudioDerivationState
import io.github.ioannes78.voica.database.AudioIntegrityState
import io.github.ioannes78.voica.database.AudioValidationState
import io.github.ioannes78.voica.audio.CanonicalPcmProfile
import io.github.ioannes78.voica.database.CanonicalTranscriptionLineage
import io.github.ioannes78.voica.database.RecordingEntity
import io.github.ioannes78.voica.database.RecordingSourceType
import io.github.ioannes78.voica.database.TranscriptionRepository
import io.github.ioannes78.voica.database.TranscriptionStateValue
import io.github.ioannes78.voica.database.VoicaDatabase
import io.github.ioannes78.voica.model.ActiveModel
import io.github.ioannes78.voica.model.ModelAvailability
import io.github.ioannes78.voica.model.ModelCatalog
import io.github.ioannes78.voica.model.ModelCapabilities
import io.github.ioannes78.voica.model.ModelDescriptor
import io.github.ioannes78.voica.model.ModelFileDescriptor
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelManager
import io.github.ioannes78.voica.model.ModelOperationStatus
import io.github.ioannes78.voica.model.ModelPackageFormat
import io.github.ioannes78.voica.model.ModelSourceType
import io.github.ioannes78.voica.model.ModelUseRegistry
import io.github.ioannes78.voica.model.RedistributionPolicy
import io.github.ioannes78.voica.transcript.AsrCapabilities
import io.github.ioannes78.voica.transcript.AsrHypothesis
import io.github.ioannes78.voica.transcript.PunctuationCapability
import io.github.ioannes78.voica.transcript.PunctuationEngine
import io.github.ioannes78.voica.transcript.PunctuationEngineFactory
import io.github.ioannes78.voica.transcript.ProgressListener
import io.github.ioannes78.voica.transcript.RelativeTimedToken
import io.github.ioannes78.voica.transcript.SecondPassAsrEngine
import io.github.ioannes78.voica.transcript.SecondPassAsrEngineFactory
import io.github.ioannes78.voica.transcript.SpeechSegment
import io.github.ioannes78.voica.transcript.StreamingAsrEngine
import io.github.ioannes78.voica.transcript.StreamingAsrEngineFactory
import io.github.ioannes78.voica.transcript.StreamingAsrSession
import io.github.ioannes78.voica.transcript.TranscriptionMode
import io.github.ioannes78.voica.transcript.TranscriptionPhase
import io.github.ioannes78.voica.transcript.TranscriptionProgress
import io.github.ioannes78.voica.transcript.VadEngine
import io.github.ioannes78.voica.transcript.VadEngineFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TranscriptionCoordinatorTest {
    private lateinit var database: VoicaDatabase
    private lateinit var repository: TranscriptionRepository
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            database =
                Room.inMemoryDatabaseBuilder(
                    context,
                    VoicaDatabase::class.java,
                )
                    .allowMainThreadQueries()
                    .build()
            repository = TranscriptionRepository(database)
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            database.recordingDao().insertRecordingIgnore(
                RecordingEntity(
                    id = RECORDING_ID,
                    sourceType = RecordingSourceType.DEVICE_DOWNLOAD,
                    sourceRemoteIdentity = "remote-test",
                    sourceDeviceAddress = "AA:BB",
                    originalFilename = "note.wav",
                    displayName = "Note",
                    recordedAtLocalIso = null,
                    deviceReportedDurationMs = 50,
                    downloadedAtMs = 1L,
                    createdAtMs = 1L,
                    updatedAtMs = 1L,
                ),
            )
            database.recordingDao().insertAssetIgnore(AudioAssetEntity(
                assetId = "canonical-1", recordingId = RECORDING_ID,
                role = AudioAssetRole.CANONICAL_WAV, relativePath = "canonical/test.wav",
                container = "WAV", codec = "PCM", sampleFormat = "PCM16_LE",
                sampleRateHz = 16000, channelCount = 1, sizeBytes = 44L + TOTAL_SAMPLES * 2L,
                sha256 = "a".repeat(64), integrityState = AudioIntegrityState.VERIFIED,
                formatValidationState = AudioValidationState.VALID, createdAtMs = 1L, verifiedAtMs = 1L,
            ))
            database.recordingDao().upsertDerivation(AudioDerivationEntity(
                recordingId = RECORDING_ID, profileId = CanonicalPcmProfile.PROFILE_ID,
                sourceSha256 = "b".repeat(64), sourceAssetId = "device-1",
                outputAssetId = "canonical-1", pipelineVersion = 1, state = AudioDerivationState.READY,
                startedAtMs = 1L, updatedAtMs = 1L, completedAtMs = 1L, errorCode = null, errorDetail = null,
            ))

        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
    }

    @Test
    fun legacyFastPathCanNoLongerSelectLargeTransducer() = runBlocking {
        val vad = active(descriptor(Stage8ModelIds.VAD, ModelKind.VAD))
        val manager = FakeModelManager(mapOf(Stage8ModelIds.VAD to vad))
        val coordinator =
            coordinator(
                modelManager = manager,
                settings =
                    LocalSpeechSettings(
                        realtimeAsrModel = RealtimeAsrModelChoice.CHINESE_LARGE_TRANSDUCER,
                    ),
            )

        assertTrue(coordinator.start(RECORDING_ID, TranscriptionMode.FAST))
        val failed = coordinator.state.filterIsInstance<TranscriptionRunState.Failed>().first()

        assertEquals(
            listOf(
                Stage13ARealtimeModelIds.SMALL_BILINGUAL,
                Stage8ModelIds.PUNCTUATION,
            ).sorted(),
            failed.missingModelIds,
        )
    }

    @Test
    fun defaultOfflineTranscriptionUsesSenseVoice() = runBlocking {
        val descriptors =
            listOf(
                descriptor(Stage8ModelIds.VAD, ModelKind.VAD),
                descriptor(Stage8ModelIds.PUNCTUATION, ModelKind.PUNCTUATION),
                descriptor(Stage13AOfflineModelIds.SENSEVOICE, ModelKind.ASR_SECOND_PASS),
            )
        val registry = ModelUseRegistry()
        val coordinator =
            coordinator(
                modelManager = FakeModelManager(descriptors.associate { it.modelId to active(it) }),
                registry = registry,
            )

        assertTrue(coordinator.start(RECORDING_ID, TranscriptionMode.HIGH_QUALITY))
        val completed = coordinator.state.filterIsInstance<TranscriptionRunState.Completed>().first()
        val persisted = checkNotNull(repository.find(completed.transcriptionId))

        assertEquals(TranscriptionStateValue.COMPLETED, persisted.state)
        assertEquals(Stage13AOfflineModelIds.SENSEVOICE, persisted.secondPassAsrModelId)
        assertEquals("测试。", completed.segments.single().finalText)
        descriptors.forEach { model ->
            assertFalse(registry.isInUse(model.modelId, model.version, model.revision))
        }
    }

    @Test
    fun highQualityOfflineChoiceUsesFunAsrNano() = runBlocking {
        val descriptors =
            listOf(
                descriptor(Stage8ModelIds.VAD, ModelKind.VAD),
                descriptor(Stage13AOfflineModelIds.FUNASR_NANO, ModelKind.ASR_LARGE),
            )
        val coordinator =
            coordinator(
                modelManager = FakeModelManager(descriptors.associate { it.modelId to active(it) }),
                settings =
                    LocalSpeechSettings(
                        offlineAsrQuality = OfflineAsrQualityChoice.HIGH_QUALITY,
                    ),
            )

        assertTrue(coordinator.start(RECORDING_ID, TranscriptionMode.HIGH_QUALITY))
        val completed = coordinator.state.filterIsInstance<TranscriptionRunState.Completed>().first()
        val persisted = checkNotNull(repository.find(completed.transcriptionId))

        assertEquals(Stage13AOfflineModelIds.FUNASR_NANO, persisted.secondPassAsrModelId)
        assertEquals("测试。", completed.segments.single().finalText)
    }

    @Test
    fun changedCanonicalIdentityCannotPersistCompletedVersion() = runBlocking {
        val descriptors = listOf(
            descriptor(Stage8ModelIds.VAD, ModelKind.VAD),
            descriptor(Stage8ModelIds.PUNCTUATION, ModelKind.PUNCTUATION),
            descriptor(Stage13AOfflineModelIds.SENSEVOICE, ModelKind.ASR_SECOND_PASS),
        )
        var canonicalSha = "a".repeat(64)
        var sourceOpens = 0
        val coordinator = TranscriptionCoordinator(
            scope = scope,
            pcmSourceResolver = object : PcmSourceResolver {
                override suspend fun resolvePcmSource(recordingId: String): PcmSource {
                    sourceOpens++
                    // First open is preparation, later open belongs to pipeline.
                    if (sourceOpens > 1) canonicalSha = "b".repeat(64)
                    return FakePcmSource(ShortArray(TOTAL_SAMPLES))
                }
            },
            transcriptionRepository = repository,
            loadCanonicalLineage = { recordingId, profileId ->
                CanonicalTranscriptionLineage(recordingId, "canonical-1", canonicalSha, profileId, 1)
            },
            modelManager = FakeModelManager(descriptors.associate { it.modelId to active(it) }),
            modelUseRegistry = ModelUseRegistry(),
            engineProvider = FakeEngineProvider,
        )
        assertTrue(coordinator.start(RECORDING_ID, TranscriptionMode.HIGH_QUALITY))
        val failed = coordinator.state.filterIsInstance<TranscriptionRunState.Failed>().first()
        assertTrue(failed.message.contains("canonical audio lineage changed"))
        val versions = repository.observeVersions(RECORDING_ID).first()
        assertEquals(1, versions.size)
        assertEquals(TranscriptionStateValue.FAILED_RECOVERABLE, versions.single().state)
        assertEquals("a".repeat(64), versions.single().sourceCanonicalSha256)
        assertTrue(repository.loadSegments(versions.single().id).isEmpty())
    }

    private fun coordinator(
        modelManager: ModelManager,
        registry: ModelUseRegistry = ModelUseRegistry(),
        settings: LocalSpeechSettings = LocalSpeechSettings(),
    ) =
        TranscriptionCoordinator(
            scope = scope,
            pcmSourceResolver = FakePcmSourceResolver(),
            transcriptionRepository = repository,
            loadCanonicalLineage = { recordingId, profileId ->
                CanonicalTranscriptionLineage(
                    recordingId = recordingId,
                    canonicalAssetId = "canonical-1",
                    canonicalSha256 = "a".repeat(64),
                    canonicalProfileId = profileId,
                    canonicalPipelineVersion = 1,
                )
            },
            modelManager = modelManager,
            modelUseRegistry = registry,
            engineProvider = FakeEngineProvider,
            localSpeechSettings = { settings },
        )

    private class FakePcmSourceResolver : PcmSourceResolver {
        override suspend fun resolvePcmSource(recordingId: String): PcmSource =
            FakePcmSource(ShortArray(TOTAL_SAMPLES))
    }

    private class FakePcmSource(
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
            return PcmReadResult(start, count)
        }

        override fun close() = Unit
    }

    private object FakeEngineProvider : Stage8TranscriptionEngineProvider {
        override fun vadFactory(
            model: ActiveModel,
            numThreads: Int,
            vadSettings: LocalVadSettings,
        ) = VadEngineFactory { FakeVadEngine(model.descriptor) }

        override fun firstPassFactory(
            model: ActiveModel,
            numThreads: Int,
            realtimeSettings: LocalRealtimeAsrSettings,
        ) = StreamingAsrEngineFactory { FakeStreamingEngine(model.descriptor) }

        override fun punctuationFactory(
            model: ActiveModel,
            numThreads: Int,
        ) = PunctuationEngineFactory { FakePunctuationEngine(model.descriptor) }

        override fun secondPassFactory(
            model: ActiveModel,
            numThreads: Int,
            senseVoiceSettings: LocalSenseVoiceSettings,
            funAsrSettings: LocalFunAsrSettings,
            qwenSettings: LocalQwenAsrSettings,
        ) =
            SecondPassAsrEngineFactory {
                FakeOfflineEngine(
                    model = model.descriptor,
                    punctuationCapability =
                        if (model.descriptor.kind == ModelKind.ASR_LARGE) {
                            PunctuationCapability.RELIABLE
                        } else {
                            PunctuationCapability.NONE
                        },
                )
            }
    }

    private class FakeVadEngine(
        override val model: ModelDescriptor,
    ) : VadEngine {
        override suspend fun analyze(
            source: PcmSource,
            progressListener: ProgressListener?,
        ): List<SpeechSegment> {
            progressListener?.onProgress(
                TranscriptionProgress(
                    phase = TranscriptionPhase.VAD,
                    processedUnits = source.totalSampleCount,
                    totalUnits = source.totalSampleCount,
                ),
            )
            return listOf(SpeechSegment(0L, source.totalSampleCount))
        }

        override fun close() = Unit
    }

    private class FakeOfflineEngine(
        override val model: ModelDescriptor,
        private val punctuationCapability: PunctuationCapability,
    ) : SecondPassAsrEngine {
        override val capabilities =
            AsrCapabilities(
                supportsStreaming = false,
                supportsPartial = false,
                supportsTokenTiming = true,
                supportsLanguageDetection = false,
                supportsConfidence = false,
                supportsInverseTextNormalization = true,
                punctuationCapability = punctuationCapability,
                supportsSecondPass = true,
            )

        override suspend fun transcribe(
            samples: ShortArray,
            sampleRateHz: Int,
        ) =
            AsrHypothesis(
                text = if (punctuationCapability == PunctuationCapability.RELIABLE) "测试。" else "测试",
                tokens =
                    listOf(
                        RelativeTimedToken(
                            text = "测试",
                            startSampleOffset = 0L,
                            endSampleOffsetExclusive = samples.size.toLong(),
                        ),
                    ),
                punctuationCapability = punctuationCapability,
                isFinal = true,
            )

        override fun close() = Unit
    }

    private class FakeStreamingEngine(
        override val model: ModelDescriptor,
    ) : StreamingAsrEngine {
        override val capabilities =
            AsrCapabilities(
                supportsStreaming = true,
                supportsPartial = true,
                supportsTokenTiming = true,
                supportsLanguageDetection = false,
                supportsConfidence = false,
                supportsInverseTextNormalization = false,
                punctuationCapability = PunctuationCapability.NONE,
                supportsSecondPass = false,
            )

        override suspend fun openSession(): StreamingAsrSession =
            object : StreamingAsrSession {
                override suspend fun acceptSamples(
                    samples: ShortArray,
                    offset: Int,
                    count: Int,
                ) = Unit

                override suspend fun decode() =
                    AsrHypothesis(
                        text = "",
                        punctuationCapability = PunctuationCapability.NONE,
                        isFinal = false,
                    )

                override suspend fun finishInput() =
                    AsrHypothesis(
                        text = "测试",
                        tokens = listOf(RelativeTimedToken("测试", 0L)),
                        punctuationCapability = PunctuationCapability.NONE,
                        isFinal = true,
                    )

                override suspend fun reset() = Unit

                override fun close() = Unit
            }

        override fun close() = Unit
    }

    private class FakePunctuationEngine(
        override val model: ModelDescriptor,
    ) : PunctuationEngine {
        override suspend fun addPunctuation(text: String): String = text + "。"

        override fun close() = Unit
    }

    private class FakeModelManager(
        private val active: Map<String, ActiveModel>,
    ) : ModelManager {
        override val operations: StateFlow<Map<String, ModelOperationStatus>> =
            MutableStateFlow(emptyMap())

        override suspend fun catalog(): ModelCatalog =
            ModelCatalog(
                catalogVersion = 1,
                manifestVersion = 1,
                channel = "test",
                publishedAt = null,
                manifestDigest = DIGEST,
                models = active.values.map { it.descriptor },
            )

        override suspend fun availability(modelId: String): ModelAvailability? = null

        override suspend fun activeModel(modelId: String): ActiveModel? = active[modelId]

        override suspend fun checkForUpdates(force: Boolean): ModelCatalog = catalog()

        override suspend fun install(modelId: String, version: String, revision: Long) =
            error("not used")

        override suspend fun cancelInstall(modelId: String) = Unit

        override suspend fun confirmInstalledVersion(
            modelId: String,
            version: String,
            revision: Long,
        ) = error("not used")

        override suspend fun removeDownloadedVersion(
            modelId: String,
            version: String,
            revision: Long,
        ) = error("not used")

        override suspend fun rollback(modelId: String) = error("not used")
    }

    companion object {
        private const val RECORDING_ID = "rec-1"
        private const val TOTAL_SAMPLES = 800
        private val DIGEST = "d".repeat(64)

        private fun active(descriptor: ModelDescriptor) =
            ActiveModel(
                descriptor = descriptor,
                manifestDigest = DIGEST,
                installedDirectory = null,
            )

        private fun descriptor(
            modelId: String,
            kind: ModelKind,
        ) =
            ModelDescriptor(
                modelId = modelId,
                kind = kind,
                displayName = modelId,
                version = "v1",
                revision = 1,
                runtimeId = "sherpa-onnx",
                runtimeVersionMin = null,
                runtimeVersionMax = null,
                languages = setOf("zh", "en"),
                capabilities =
                    ModelCapabilities(
                        supportsStreaming = kind == ModelKind.ASR_STREAMING,
                        supportsPartial = kind == ModelKind.ASR_STREAMING,
                        supportsTokenTiming =
                            kind == ModelKind.ASR_STREAMING ||
                                kind == ModelKind.ASR_SECOND_PASS ||
                                kind == ModelKind.ASR_LARGE,
                        supportsInverseTextNormalization = kind == ModelKind.ASR_SECOND_PASS,
                        supportsSecondPass =
                            kind == ModelKind.ASR_SECOND_PASS ||
                                kind == ModelKind.ASR_LARGE,
                    ),
                sourceType = ModelSourceType.BUILTIN,
                builtinAssetPath = "models/fake.bin",
                packageFormat = ModelPackageFormat.SINGLE_FILE,
                downloadUrl = null,
                downloadSizeBytes = null,
                installedSizeBytes = 1L,
                packageSha256 = null,
                files =
                    listOf(
                        ModelFileDescriptor(
                            relativePath = "fake.bin",
                            sizeBytes = 1L,
                            sha256 = "b".repeat(64),
                        ),
                    ),
                abis = setOf("arm64-v8a"),
                minSdk = 26,
                appVersionMin = 20,
                appVersionMax = null,
                licenseId = "test",
                licenseUrl = "https://example.com/license",
                sourceUrl = "https://example.com/source",
                homepage = "https://example.com",
                attribution = "test",
                redistributionPolicy = RedistributionPolicy.UPSTREAM_ONLY,
                releaseChannel = "test",
                autoUpdateEligible = false,
            )
    }
}