package io.github.ioannes78.voica

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.ioannes78.voica.ai.AiContentType
import io.github.ioannes78.voica.ai.AiEpistemicStatus
import io.github.ioannes78.voica.ai.AiSummaryItem
import io.github.ioannes78.voica.ai.AiSummaryResult
import io.github.ioannes78.voica.ai.AiSummarySection
import io.github.ioannes78.voica.ai.AiSummarySectionType
import io.github.ioannes78.voica.ai.OfflineSummaryIntermediate
import io.github.ioannes78.voica.ai.OfflineSummaryIntermediateCodec
import io.github.ioannes78.voica.ai.OfflineSummaryIntermediateItem
import io.github.ioannes78.voica.ai.OfflineSummaryIntermediateItemType
import io.github.ioannes78.voica.ai.OfflineSummaryFailureCode
import io.github.ioannes78.voica.ai.OfflineSummaryChunkPlanner
import io.github.ioannes78.voica.ai.StructuredTranscriptInput
import io.github.ioannes78.voica.ai.SummaryResultCodec
import io.github.ioannes78.voica.ai.TranscriptEvidenceSourceKind
import io.github.ioannes78.voica.database.AudioAssetEntity
import io.github.ioannes78.voica.database.AudioAssetRole
import io.github.ioannes78.voica.database.AudioDerivationEntity
import io.github.ioannes78.voica.database.AudioDerivationState
import io.github.ioannes78.voica.database.AudioIntegrityState
import io.github.ioannes78.voica.database.AudioValidationState
import io.github.ioannes78.voica.database.OfflineSummaryLongPersistenceException
import io.github.ioannes78.voica.database.OfflineSummaryLongPersistenceErrorCode
import io.github.ioannes78.voica.database.OfflineSummaryNodeStateValue
import io.github.ioannes78.voica.database.StructuredTranscriptInputBuilder
import io.github.ioannes78.voica.database.TranscriptSegmentEntity
import io.github.ioannes78.voica.database.AiSummaryStateValue
import io.github.ioannes78.voica.database.OfflineSummaryEvidencePersistenceDraft
import io.github.ioannes78.voica.database.OfflineSummaryLongPersistenceRepository
import io.github.ioannes78.voica.database.OfflineSummaryPersistenceRepository
import io.github.ioannes78.voica.database.OfflineSummaryTaskStateValue
import io.github.ioannes78.voica.database.RecordingEntity
import io.github.ioannes78.voica.database.RecordingSourceType
import io.github.ioannes78.voica.database.RecordingState
import io.github.ioannes78.voica.database.Stage12CContentRepository
import io.github.ioannes78.voica.database.TranscriptionEntity
import io.github.ioannes78.voica.database.TranscriptionModeValue
import io.github.ioannes78.voica.database.TranscriptionStateValue
import io.github.ioannes78.voica.database.VoicaDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stage 17.3 P6 regression: Long execution must terminate on the exact same summary/evidence data
 * surface as Direct execution. Existing history, current/candidate, search/export and playback
 * consumers must not need a Long-specific result type or evidence coordinate path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OfflineSummaryLongCompatibilityRegressionTest {
    private lateinit var database: VoicaDatabase
    private lateinit var directPersistence: OfflineSummaryPersistenceRepository
    private lateinit var longPersistence: OfflineSummaryLongPersistenceRepository
    private lateinit var longStore: RoomOfflineSummaryLongStateStore
    private lateinit var contentRepository: Stage12CContentRepository
    private var now = 50_000L
    private var idCounter = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room.inMemoryDatabaseBuilder(context, VoicaDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        directPersistence =
            OfflineSummaryPersistenceRepository(
                database = database,
                nowMs = { now++ },
                idFactory = { "stage173-compat-${++idCounter}" },
            )
        longPersistence =
            OfflineSummaryLongPersistenceRepository(
                database = database,
                nowMs = { now++ },
            )
        longStore = RoomOfflineSummaryLongStateStore(longPersistence, directPersistence)
        contentRepository = Stage12CContentRepository(database, nowMs = { now++ })
        runBlocking {
            insertRecording()
            insertCompletedTranscription()
            insertBoundSource()
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun longCompletionPreservesSummaryEvidenceHistoryAndCurrentCandidateContracts() = runBlocking {
        val firstId = completeLongSummary("第一次长文本总结")
        val firstDecision = contentRepository.onAiSummaryCompleted(RECORDING_ID, firstId)

        assertTrue(firstDecision.adopted)
        assertEquals(firstId, firstDecision.currentId)
        assertEquals(firstId, contentRepository.resolveCurrentAiSummaryId(RECORDING_ID))
        assertLongResultSurface(firstId, "第一次长文本总结")

        val secondId = completeLongSummary("第二次长文本总结")
        val secondDecision = contentRepository.onAiSummaryCompleted(RECORDING_ID, secondId)

        assertFalse(secondDecision.adopted)
        assertEquals(firstId, secondDecision.currentId)
        assertEquals(secondId, secondDecision.candidateId)
        assertEquals(firstId, contentRepository.resolveCurrentAiSummaryId(RECORDING_ID))
        assertEquals(secondId, contentRepository.resolveAiSummaryCandidateId(RECORDING_ID))
        assertLongResultSurface(secondId, "第二次长文本总结")

        val history = database.aiSummaryDao().observeForRecording(RECORDING_ID).first()
        assertTrue(history.any { it.id == firstId && it.status == AiSummaryStateValue.COMPLETED })
        assertTrue(history.any { it.id == secondId && it.status == AiSummaryStateValue.COMPLETED })
        assertEquals(2, history.count { it.id == firstId || it.id == secondId })
    }

    private suspend fun completeLongSummary(title: String): String {
        val input = input()
        val summary =
            directPersistence.create(
                input = input,
                modelIdentitySnapshot = Stage172OfflineSummaryModelContract.persistedIdentitySnapshot,
            )
        directPersistence.markPreparing(summary.id)
        val plan = OfflineSummaryChunkPlanner().plan(input)
        longStore.create(
            summaryId = summary.id,
            input = input,
            plan = plan,
            directPromptEstimatedTokens = 3_200,
        )
        longStore.markTaskPhase(summary.id, OfflineSummaryTaskStateValue.MAPPING, 0)
        val mapNode = checkNotNull(longStore.snapshot(summary.id)).nodes.single()
        longStore.markNodeRunning(mapNode.id)
        longStore.checkpointIntermediate(summary.id, mapNode.id, input,
            OfflineSummaryIntermediateCodec.encode(OfflineSummaryIntermediate(
                schemaVersion = 1, synopsis = "确认测试安排和发布计划。",
                items = listOf(OfflineSummaryIntermediateItem(
                    id = "i1", type = OfflineSummaryIntermediateItemType.KEY_POINT,
                    text = "周四前完成测试。", sourceRefs = listOf("U00001"), evidenceRefs = listOf("S00001"),
                    epistemicStatus = AiEpistemicStatus.TRANSCRIPT_STATED,
                )),
            )))
        assertEquals(OfflineSummaryNodeStateValue.VALIDATED,
            longStore.snapshot(summary.id)?.nodes?.single()?.status)
        longStore.markTaskPhase(summary.id, OfflineSummaryTaskStateValue.VALIDATING, 1)

        val warning =
            longStore.complete(
                summaryId = summary.id,
                input = input,
                result = result(title),
                evidence = listOf(evidenceDraft()),
            )

        assertNull(warning)
        val longSnapshot = longPersistence.snapshot(summary.id)
        assertNotNull(longSnapshot)
        assertEquals(OfflineSummaryTaskStateValue.COMPLETED, longSnapshot?.task?.status)
        assertTrue(longSnapshot?.nodes?.isEmpty() == true)
        return summary.id
    }

    private suspend fun assertLongResultSurface(summaryId: String, expectedTitle: String) {
        val completed = checkNotNull(directPersistence.find(summaryId))
        assertEquals(AiSummaryStateValue.COMPLETED, completed.status)
        assertEquals(AiContentType.MEETING.name, completed.contentType)
        assertTrue(completed.displayText?.contains(expectedTitle) == true)
        assertTrue(completed.displayText?.contains("周四前完成测试") == true)
        assertNotNull(completed.completedAtMs)
        assertNull(completed.errorCode)

        val decoded =
            SummaryResultCodec.decode(
                raw = checkNotNull(completed.structuredPayloadJson),
                allowedEvidenceRefs = setOf("S00001"),
            )
        assertEquals(expectedTitle, decoded.title)
        assertEquals("周四前完成测试。", decoded.sections.single().items.single().text)

        val evidence = database.aiSummaryDao().loadEvidence(summaryId)
        assertEquals(1, evidence.size)
        assertEquals("item-1", evidence.single().summaryItemId)
        assertEquals("S00001", evidence.single().sourceRef)
        assertEquals(TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT.name, evidence.single().sourceKind)
        assertEquals(0L, evidence.single().startSampleIndex)
        assertEquals(16_000L, evidence.single().endSampleIndexExclusive)
    }

    private suspend fun input(): StructuredTranscriptInput =
        StructuredTranscriptInputBuilder(database).buildSnapshot(TRANSCRIPTION_ID, null)

    @Test
    fun changedSourceDeniesCheckpointAndFinalWithoutDurableResult() = runBlocking {
        val input = input()
        val summary = directPersistence.create(input, Stage172OfflineSummaryModelContract.persistedIdentitySnapshot)
        directPersistence.markPreparing(summary.id)
        longStore.create(summary.id, input, OfflineSummaryChunkPlanner().plan(input), 3200)
        longStore.markTaskPhase(summary.id, OfflineSummaryTaskStateValue.MAPPING, 0)
        val node = checkNotNull(longStore.snapshot(summary.id)).nodes.first()
        longStore.markNodeRunning(node.id)
        longStore.requireRunningSource(summary.id, node.id, input)
        val dao = database.recordingDao()
        val asset = checkNotNull(dao.findAsset(RECORDING_ID, AudioAssetRole.CANONICAL_WAV))
        dao.upsertAsset(asset.copy(sha256 = SHA_B))

        val checkpointFailure = runCatching {
            longStore.checkpointIntermediate(summary.id, node.id, input, "{}")
        }.exceptionOrNull()
        assertEquals(OfflineSummaryLongPersistenceErrorCode.IDENTITY_MISMATCH,
            (checkpointFailure as? OfflineSummaryLongPersistenceException)?.code)
        val failedNode = checkNotNull(longStore.snapshot(summary.id)).nodes.first()
        assertEquals(OfflineSummaryNodeStateValue.RUNNING, failedNode.status)
        assertNull(failedNode.validatedPayloadJson)
        longStore.markTaskPhase(summary.id, OfflineSummaryTaskStateValue.VALIDATING, 1)
        val finalFailure = runCatching {
            longStore.complete(summary.id, input, result("不得发布"), listOf(evidenceDraft()))
        }.exceptionOrNull()
        assertEquals(OfflineSummaryLongPersistenceErrorCode.IDENTITY_MISMATCH,
            (finalFailure as? OfflineSummaryLongPersistenceException)?.code)
        assertEquals(AiSummaryStateValue.VALIDATING, directPersistence.find(summary.id)?.status)
        assertTrue(database.aiSummaryDao().loadEvidence(summary.id).isEmpty())
        assertTrue(longStore.fail(summary.id, OfflineSummaryFailureCode.INPUT_NOT_AVAILABLE, "source changed"))
        val beforeResume = longStore.snapshot(summary.id)
        val resumeFailure = runCatching { longStore.prepareResume(summary.id, input) }.exceptionOrNull()
        assertEquals(OfflineSummaryLongPersistenceErrorCode.IDENTITY_MISMATCH,
            (resumeFailure as? OfflineSummaryLongPersistenceException)?.code)
        assertEquals(beforeResume, longStore.snapshot(summary.id))
    }

    private suspend fun insertBoundSource() {
        database.transcriptionDao().insertSegment(
            TranscriptSegmentEntity(SEGMENT_ID, TRANSCRIPTION_ID, 0, 0L, 16_000L,
                "周四前完成测试", null, "周四前完成测试，周五发布第一版。", "zh", null),
        )
        val dao = database.recordingDao()
        dao.insertAssetIgnore(
            AudioAssetEntity(
                assetId = CANONICAL_ASSET_ID, recordingId = RECORDING_ID,
                role = AudioAssetRole.CANONICAL_WAV, relativePath = "canonical/summary.wav",
                container = "WAV", codec = "PCM", sampleFormat = "PCM16_LE",
                sampleRateHz = 16_000, channelCount = 1, sizeBytes = 32_044,
                sha256 = SHA_A, integrityState = AudioIntegrityState.VERIFIED,
                formatValidationState = AudioValidationState.VALID,
                createdAtMs = 1_000, verifiedAtMs = 1_000,
            ),
        )
        dao.upsertDerivation(
            AudioDerivationEntity(
                recordingId = RECORDING_ID, profileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
                sourceSha256 = SHA_B, sourceAssetId = "fixture-source",
                outputAssetId = CANONICAL_ASSET_ID, pipelineVersion = 1,
                state = AudioDerivationState.READY, startedAtMs = 1_000, updatedAtMs = 1_001,
                completedAtMs = 1_001, errorCode = null, errorDetail = null,
            ),
        )
    }

    private fun result(title: String): AiSummaryResult =
        AiSummaryResult(
            schemaVersion = 1,
            contentType = AiContentType.MEETING,
            classificationConfidence = 0.91,
            title = title,
            overview = "确认测试与发布安排。",
            sections =
                listOf(
                    AiSummarySection(
                        id = "section-1",
                        type = AiSummarySectionType.ACTION_ITEM,
                        label = "行动项",
                        items =
                            listOf(
                                AiSummaryItem(
                                    id = "item-1",
                                    text = "周四前完成测试。",
                                    evidenceRefs = listOf("S00001"),
                                    epistemicStatus = AiEpistemicStatus.TRANSCRIPT_STATED,
                                ),
                            ),
                    ),
                ),
        )

    private fun evidenceDraft(): OfflineSummaryEvidencePersistenceDraft =
        OfflineSummaryEvidencePersistenceDraft(
            summaryItemId = "item-1",
            sourceRef = "S00001",
            sourceKind = TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT,
            sourceId = SEGMENT_ID,
            startSampleIndex = 0L,
            endSampleIndexExclusive = 16_000L,
            speakerId = null,
            assignmentQuality = null,
        )

    private suspend fun insertRecording() {
        database.recordingDao().insertRecordingIgnore(
            RecordingEntity(
                id = RECORDING_ID,
                sourceType = RecordingSourceType.LOCAL_IMPORT,
                sourceRemoteIdentity = null,
                sourceDeviceAddress = null,
                originalFilename = "stage173-compat.wav",
                displayName = "stage173-compat",
                recordedAtLocalIso = null,
                deviceReportedDurationMs = 1_000L,
                mediaDurationMs = 1_000L,
                downloadedAtMs = null,
                createdAtMs = 1L,
                updatedAtMs = 1L,
                state = RecordingState.ACTIVE,
            ),
        )
    }

    private suspend fun insertCompletedTranscription() {
        database.transcriptionDao().insertTranscription(
            TranscriptionEntity(
                id = TRANSCRIPTION_ID,
                recordingId = RECORDING_ID,
                mode = TranscriptionModeValue.HIGH_QUALITY,
                state = TranscriptionStateValue.COMPLETED,
                sourceCanonicalAssetId = CANONICAL_ASSET_ID,
                sourceCanonicalSha256 = SHA_A,
                canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
                totalSampleCount = 16_000L,
                pipelineVersion = 1,
                runtimeId = "sherpa-onnx",
                runtimeVersion = "1.13.8",
                vadModelId = "vad",
                vadModelVersion = "1",
                firstPassAsrModelId = "asr",
                firstPassAsrModelVersion = "1",
                secondPassAsrModelId = null,
                secondPassAsrModelVersion = null,
                punctuationModelId = "punctuation",
                punctuationModelVersion = "1",
                languageConfig = "auto",
                configSnapshot = "{}",
                modelManifestDigest = SHA_B,
                createdAtMs = 10L,
                startedAtMs = 10L,
                updatedAtMs = 20L,
                completedAtMs = 20L,
                errorCode = null,
                errorMessage = null,
            ),
        )
    }

    private companion object {
        const val RECORDING_ID = "stage173-compat-recording"
        const val TRANSCRIPTION_ID = "stage173-compat-transcription"
        const val REVISION_ID = "stage173-compat-revision"
        const val ALIGNMENT_ID = "stage173-compat-alignment"
        const val CANONICAL_ASSET_ID = "stage173-compat-canonical"
        const val SEGMENT_ID = "stage173-compat-segment"
        const val SHA_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val SHA_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val SHA_C = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
    }
}
