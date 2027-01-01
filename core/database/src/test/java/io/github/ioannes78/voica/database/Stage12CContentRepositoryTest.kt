package io.github.ioannes78.voica.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class Stage12CContentRepositoryTest {
    private lateinit var database: VoicaDatabase
    private lateinit var repository: Stage12CContentRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room.inMemoryDatabaseBuilder(
                context,
                VoicaDatabase::class.java,
            ).allowMainThreadQueries().build()
        repository =
            Stage12CContentRepository(
                database = database,
                nowMs = { 10_000L },
                idFactory = { java.util.UUID.randomUUID().toString() },
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun transcriptionDeleteIsBlockedWhileAiSummaryReferencesVersion() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedSummary()

        val blocked = repository.deleteTranscriptionVersion(TRANSCRIPTION_ID)
        assertTrue(blocked is ContentVersionDeleteResult.ReferencedByAiSummaries)
        assertEquals(
            1,
            (blocked as ContentVersionDeleteResult.ReferencedByAiSummaries).count,
        )
        assertEquals(
            TRANSCRIPTION_ID,
            database.transcriptionDao().findTranscription(TRANSCRIPTION_ID)?.id,
        )
        assertEquals(
            SUMMARY_ID,
            database.aiSummaryDao().findSummary(SUMMARY_ID)?.id,
        )

        repository.createAiSummaryRevision(
            summaryId = SUMMARY_ID,
            revisionPayloadJson = """{"schemaVersion":1,"title":"人工稿"}""",
        )
        val revision =
            database.stage12cContentDao()
                .findLatestAiSummaryRevision(SUMMARY_ID)
        assertTrue(revision != null)

        val summaryDelete = repository.deleteAiSummaryVersion(SUMMARY_ID)
        assertTrue(summaryDelete is ContentVersionDeleteResult.Deleted)
        assertNull(database.aiSummaryDao().findSummary(SUMMARY_ID))
        assertNull(
            revision?.id?.let {
                database.stage12cContentDao().findAiSummaryRevision(it)
            },
        )
        assertEquals(
            TRANSCRIPTION_ID,
            database.transcriptionDao().findTranscription(TRANSCRIPTION_ID)?.id,
        )

        val transcriptionDelete =
            repository.deleteTranscriptionVersion(TRANSCRIPTION_ID)
        assertTrue(transcriptionDelete is ContentVersionDeleteResult.Deleted)
        assertNull(
            database.transcriptionDao().findTranscription(TRANSCRIPTION_ID),
        )
    }

    @Test
    fun currentVersionSelectionPersistsAndFallsBackAfterDelete() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedTranscription(
            id = SECOND_TRANSCRIPTION_ID,
            createdAtMs = 6L,
            completedAtMs = 7L,
        )

        repository.setCurrentTranscriptionVersion(
            recordingId = RECORDING_ID,
            transcriptionId = TRANSCRIPTION_ID,
        )
        assertEquals(
            TRANSCRIPTION_ID,
            repository.resolveCurrentTranscriptionId(RECORDING_ID),
        )

        val deleted = repository.deleteTranscriptionVersion(TRANSCRIPTION_ID)
        assertTrue(deleted is ContentVersionDeleteResult.Deleted)
        assertEquals(
            SECOND_TRANSCRIPTION_ID,
            repository.resolveCurrentTranscriptionId(RECORDING_ID),
        )
    }

    @Test
    fun currentSummarySelectionPersistsAndFallsBackAfterDelete() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedSummary()
        insertCompletedSummary(
            id = SECOND_SUMMARY_ID,
            createdAtMs = 8L,
            completedAtMs = 9L,
        )

        repository.setCurrentAiSummaryVersion(
            recordingId = RECORDING_ID,
            summaryId = SUMMARY_ID,
        )
        assertEquals(
            SUMMARY_ID,
            repository.resolveCurrentAiSummaryId(RECORDING_ID),
        )

        val deleted = repository.deleteAiSummaryVersion(SUMMARY_ID)
        assertTrue(deleted is ContentVersionDeleteResult.Deleted)
        assertEquals(
            SECOND_SUMMARY_ID,
            repository.resolveCurrentAiSummaryId(RECORDING_ID),
        )
    }

    @Test
    fun currentContentReadUsesSelectedVersionsAndDoesNotExposeInactiveRecording() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedTranscription(SECOND_TRANSCRIPTION_ID, 6L, 7L)
        insertCompletedSummary()
        insertCompletedSummary(SECOND_SUMMARY_ID, 8L, 9L)
        repository.setCurrentTranscriptionVersion(RECORDING_ID, TRANSCRIPTION_ID)
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SUMMARY_ID)
        val transcriptRevision = repository.createTranscriptionRevision(
            transcriptionId = TRANSCRIPTION_ID,
            paragraphs = listOf(TranscriptionRevisionParagraphDraft(
                text = "人工修订转写",
                sourceAnchorRefsJson = "[]",
                anchorStartSampleIndex = 100L,
                anchorEndSampleIndexExclusive = 200L,
                timingQuality = TranscriptRevisionTimingQualityValue.ANCHORED,
                isUserModified = true,
            )),
        )
        val revision = repository.createAiSummaryRevision(
            summaryId = SUMMARY_ID,
            revisionPayloadJson = """{"schemaVersion":1,"title":"人工稿"}""",
        )
        val snapshot = checkNotNull(repository.loadRecordingCurrentContent(RECORDING_ID))
        assertEquals(TRANSCRIPTION_ID, snapshot.transcription?.transcriptionId)
        assertEquals(transcriptRevision, snapshot.transcription?.revisionId)
        assertEquals("人工修订转写", snapshot.paragraphs.single().text)
        assertEquals(100L, snapshot.paragraphs.single().anchorStartSampleIndex)
        assertEquals(SUMMARY_ID, snapshot.summary?.summaryId)
        assertEquals(revision, snapshot.summary?.revisionId)
        assertEquals("""{"schemaVersion":1,"title":"人工稿"}""", snapshot.summaryRevisionPayload)
        assertEquals(TRANSCRIPTION_ID, snapshot.summarySourceTranscriptionId)
        assertEquals(TRANSCRIPTION_ID, repository.resolveCurrentTranscriptionId(RECORDING_ID))
        assertEquals(SUMMARY_ID, repository.resolveCurrentAiSummaryId(RECORDING_ID))
        assertNull(repository.loadRecordingCurrentContent("missing-recording"))
        database.recordingDao().updateState(RECORDING_ID, RecordingState.DELETING, 11L)
        assertNull(repository.loadRecordingCurrentContent(RECORDING_ID))
    }

    @Test
    fun recordingHistorySelectionUsesExistingIndexAndRejectsStaleOrInactiveRequests() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedTranscription(SECOND_TRANSCRIPTION_ID, 6L, 7L)
        insertCompletedSummary()
        insertCompletedSummary(SECOND_SUMMARY_ID, 8L, 9L)
        repository.setCurrentTranscriptionVersion(RECORDING_ID, TRANSCRIPTION_ID)
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SUMMARY_ID)
        val initial = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertEquals(listOf(SECOND_TRANSCRIPTION_ID, TRANSCRIPTION_ID), initial.transcriptions.map { it.id })
        assertEquals(listOf(SECOND_SUMMARY_ID, SUMMARY_ID), initial.summaries.map { it.id })
        assertEquals(TRANSCRIPTION_ID, initial.currentTranscription?.transcriptionId)
        assertEquals(SUMMARY_ID, initial.currentSummary?.summaryId)
        assertTrue(!repository.adoptRecordingContentVersion(initial, RecordingContentVersionKind.TRANSCRIPTION, "unknown"))
        assertTrue(repository.adoptRecordingContentVersion(initial, RecordingContentVersionKind.TRANSCRIPTION, SECOND_TRANSCRIPTION_ID))
        assertTrue(!repository.adoptRecordingContentVersion(initial, RecordingContentVersionKind.SUMMARY, SECOND_SUMMARY_ID))
        val updated = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertEquals(SECOND_TRANSCRIPTION_ID, updated.currentTranscription?.transcriptionId)
        assertEquals(SUMMARY_ID, updated.currentSummary?.summaryId)
        assertTrue(repository.adoptRecordingContentVersion(updated, RecordingContentVersionKind.SUMMARY, SECOND_SUMMARY_ID))
        val final = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertEquals(SECOND_SUMMARY_ID, final.currentSummary?.summaryId)
        // findRecordingDocuments intentionally returns only RECORDING metadata.
        // Check both the actual summary index and the FTS results from the selected version.
        assertEquals(setOf(SECOND_SUMMARY_ID), database.searchDao().findIndexedAiSummaryIds().toSet())
        val indexedSummaries = UnifiedSearchRepository(database).search(
            "summary", setOf(SearchDocumentTypeValue.SUMMARY_TITLE_OVERVIEW, SearchDocumentTypeValue.SUMMARY_ITEM),
        ).filter { it.recordingId == RECORDING_ID }.mapNotNull { it.aiSummaryId }.toSet()
        assertEquals(setOf(SECOND_SUMMARY_ID), indexedSummaries)
        assertEquals(2, final.transcriptions.size)
        assertEquals(2, final.summaries.size)
        database.recordingDao().updateState(RECORDING_ID, RecordingState.DELETING, 11L)
        assertNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertTrue(!repository.adoptRecordingContentVersion(final, RecordingContentVersionKind.SUMMARY, SUMMARY_ID))
    }

    @Test
    fun historicalDeletionRetainsCurrentSelectionAndReferencedTranscripts() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedTranscription(SECOND_TRANSCRIPTION_ID, 6L, 7L)
        insertCompletedSummary()
        insertCompletedSummary(SECOND_SUMMARY_ID, 8L, 9L)
        repository.setCurrentTranscriptionVersion(RECORDING_ID, SECOND_TRANSCRIPTION_ID)
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SECOND_SUMMARY_ID)
        val initial = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(initial, RecordingContentVersionKind.TRANSCRIPTION, TRANSCRIPTION_ID))
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(initial, RecordingContentVersionKind.TRANSCRIPTION, SECOND_TRANSCRIPTION_ID))
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(initial, RecordingContentVersionKind.SUMMARY, SECOND_SUMMARY_ID))
        // A new revision of a non-current target does not change the current selection.
        // It must still invalidate the old permanent-delete confirmation.
        val revision = repository.createAiSummaryRevision(SUMMARY_ID, """{"schemaVersion":1,"title":"new revision"}""")
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(initial, RecordingContentVersionKind.SUMMARY, SUMMARY_ID))
        assertTrue(repository.loadAiSummaryRevision(revision) != null)
        val afterEdit = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertEquals(initial.currentSummary, afterEdit.currentSummary)
        assertEquals(revision, afterEdit.summaryRevisionStamps.getValue(SUMMARY_ID).currentRevisionId)
        assertTrue(repository.deleteHistoricalRecordingContentVersion(afterEdit, RecordingContentVersionKind.SUMMARY, SUMMARY_ID))
        assertNull(database.aiSummaryDao().findSummary(SUMMARY_ID))
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(initial, RecordingContentVersionKind.TRANSCRIPTION, TRANSCRIPTION_ID))
        val refreshed = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(refreshed, RecordingContentVersionKind.TRANSCRIPTION, TRANSCRIPTION_ID))
        assertEquals(setOf(SECOND_SUMMARY_ID), database.searchDao().findIndexedAiSummaryIds().toSet())
        repository.setCurrentTranscriptionVersion(RECORDING_ID, TRANSCRIPTION_ID)
        val current = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(refreshed, RecordingContentVersionKind.TRANSCRIPTION, SECOND_TRANSCRIPTION_ID))
        assertTrue(repository.deleteHistoricalRecordingContentVersion(current, RecordingContentVersionKind.TRANSCRIPTION, SECOND_TRANSCRIPTION_ID))
        assertNull(database.transcriptionDao().findTranscription(SECOND_TRANSCRIPTION_ID))
        val final = checkNotNull(repository.loadRecordingContentHistory(RECORDING_ID))
        assertEquals(TRANSCRIPTION_ID, final.currentTranscription?.transcriptionId)
        assertEquals(SECOND_SUMMARY_ID, final.currentSummary?.summaryId)
        assertEquals(1, final.transcriptions.size)
        assertEquals(1, final.summaries.size)
        database.recordingDao().updateState(RECORDING_ID, RecordingState.DELETING, 11L)
        assertTrue(!repository.deleteHistoricalRecordingContentVersion(final, RecordingContentVersionKind.SUMMARY, SECOND_SUMMARY_ID))
    }

    @Test
    fun currentContentEditsKeepOriginalsAndReindexOnlyCurrentRevision() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedSummary()
        repository.setCurrentTranscriptionVersion(RECORDING_ID, TRANSCRIPTION_ID)
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SUMMARY_ID)
        database.transcriptionDao().insertSegment(TranscriptSegmentEntity(
            id = "edit-segment", transcriptionId = TRANSCRIPTION_ID, segmentIndex = 0,
            startSampleIndex = 100L, endSampleIndexExclusive = 200L,
            firstPassRawText = "oldtokenfixture", secondPassRawText = null, finalText = "oldtokenfixture",
            detectedLanguage = null, confidence = null,
        ))
        val before = checkNotNull(repository.loadRecordingCurrentContent(RECORDING_ID))
        assertTrue(repository.editRecordingCurrentContent(before,
            RecordingContentEdit(RecordingContentEditKind.TRANSCRIPT_PARAGRAPH, "edit-segment", "newtokenfixture")))
        assertTrue(!repository.editRecordingCurrentContent(before,
            RecordingContentEdit(RecordingContentEditKind.TRANSCRIPT_PARAGRAPH, "edit-segment", "stale")))
        val revised = checkNotNull(repository.loadRecordingCurrentContent(RECORDING_ID))
        assertEquals("newtokenfixture", revised.paragraphs.single().text)
        assertEquals(TranscriptRevisionTimingQualityValue.ANCHORED, revised.paragraphs.single().timingQuality)
        assertEquals(100L, revised.paragraphs.single().anchorStartSampleIndex)
        assertEquals("oldtokenfixture", database.transcriptionDao().loadSegments(TRANSCRIPTION_ID).single().finalText)
        assertTrue(repository.searchRecordingCurrentContent("newtokenfixture").any { it.recordingId == RECORDING_ID })
        assertTrue(repository.searchRecordingCurrentContent("oldtokenfixture").isEmpty())

        val originalRevision = repository.createAiSummaryRevision(SUMMARY_ID,
            """{"schemaVersion":1,"title":"summarytitle","overview":"oldoverviewfixture","sections":[{"id":"s","type":"CUSTOM","label":"Section","items":[{"id":"item","text":"olditemfixture","provenance":"AI_ORIGINAL","sourceItemId":"original-item","sourceEvidenceRefs":["S00001"]}]}]}""")
        val summaryBefore = checkNotNull(repository.loadRecordingCurrentContent(RECORDING_ID))
        assertTrue(repository.editRecordingCurrentContent(summaryBefore,
            RecordingContentEdit(RecordingContentEditKind.SUMMARY_ITEM, "item", "newitemfixture")))
        val summaryAfter = checkNotNull(repository.loadRecordingCurrentContent(RECORDING_ID))
        val item = checkNotNull(summaryAfter.editableSummaryDocument()).sections.single().items.single()
        assertEquals("newitemfixture", item.text)
        assertEquals("USER_EDITED", item.provenance.name)
        assertEquals(listOf("S00001"), item.sourceEvidenceRefs)
        assertTrue(repository.loadAiSummaryRevision(originalRevision) != null)
        assertTrue(repository.searchRecordingCurrentContent("newitemfixture").any { it.recordingId == RECORDING_ID })
        assertTrue(repository.searchRecordingCurrentContent("olditemfixture").isEmpty())
        assertTrue(!repository.editRecordingCurrentContent(summaryBefore,
            RecordingContentEdit(RecordingContentEditKind.SUMMARY_OVERVIEW, null, "stale")))

        repository.createAiSummaryRevision(SUMMARY_ID, """{"schemaVersion":1,"title":"broken"}""")
        val broken = checkNotNull(repository.loadRecordingCurrentContent(RECORDING_ID))
        assertNull(broken.editableSummaryDocument())
        assertTrue(!repository.editRecordingCurrentContent(broken,
            RecordingContentEdit(RecordingContentEditKind.SUMMARY_TITLE, null, "not allowed")))
        assertTrue(repository.searchRecordingCurrentContent("summary").none {
            it.kind != SearchDocumentTypeValue.RECORDING
        })
        database.recordingDao().updateState(RECORDING_ID, RecordingState.DELETING, 11L)
        assertTrue(!repository.editRecordingCurrentContent(broken,
            RecordingContentEdit(RecordingContentEditKind.SUMMARY_TITLE, null, "not allowed")))
        assertTrue(repository.searchRecordingCurrentContent("newtokenfixture").isEmpty())
    }

    @Test
    fun currentSummarySegmentSeekRequiresExactSourceAssetAndCurrentSummary() = runBlocking {
        insertRecording()
        insertCompletedTranscription()
        insertCompletedSummary()
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SUMMARY_ID)
        database.recordingDao().insertAssetIgnore(AudioAssetEntity(
            assetId = "canonical", recordingId = RECORDING_ID, role = AudioAssetRole.CANONICAL_WAV,
            relativePath = "fixture.wav", container = "WAV", codec = "PCM", sampleFormat = "PCM_S16LE",
            sampleRateHz = 16_000, channelCount = 1, sizeBytes = 32_044L,
            sha256 = "a".repeat(64), integrityState = AudioIntegrityState.VERIFIED,
            formatValidationState = AudioValidationState.VALID, createdAtMs = 1L, verifiedAtMs = 2L,
        ))
        database.transcriptionDao().insertSegment(TranscriptSegmentEntity(
            id = "segment", transcriptionId = TRANSCRIPTION_ID, segmentIndex = 0,
            startSampleIndex = 100L, endSampleIndexExclusive = 200L,
            firstPassRawText = "source", secondPassRawText = null, finalText = "source",
            detectedLanguage = null, confidence = null,
        ))
        val evidence = AiSummaryEvidenceEntity(
            id = "evidence", aiSummaryId = SUMMARY_ID, summaryItemId = "item", sourceRef = "S00001",
            sourceKind = "TRANSCRIPT_SEGMENT", sourceId = "segment", startSampleIndex = 100L,
            endSampleIndexExclusive = 200L, speakerId = null, assignmentQuality = null,
        )
        database.aiSummaryDao().insertEvidence(listOf(evidence,
            evidence.copy(id = "bad-evidence", sourceRef = "S00002", startSampleIndex = 101L),
            evidence.copy(id = "span-evidence", sourceRef = "S00003", sourceKind = "SPEAKER_SPAN")))
        assertEquals(CurrentCanonicalSegmentSeek("canonical", 16_000L, 100L),
            repository.resolveCurrentSummarySegmentSeek(RECORDING_ID, SUMMARY_ID, "evidence"))
        assertEquals(CurrentCanonicalSegmentSeek("canonical", 16_000L, 100L),
            repository.resolveCurrentTranscriptSegmentSeek(RECORDING_ID, TRANSCRIPTION_ID, "segment"))
        assertNull(repository.resolveCurrentTranscriptSegmentSeek(RECORDING_ID, TRANSCRIPTION_ID, "other"))
        val revisionId = repository.createTranscriptionRevision(
            transcriptionId = TRANSCRIPTION_ID,
            paragraphs = listOf(TranscriptionRevisionParagraphDraft(
                text = "人工修订", sourceAnchorRefsJson = "[\"SEGMENT:segment\"]",
                anchorStartSampleIndex = 100L, anchorEndSampleIndexExclusive = 200L,
                timingQuality = TranscriptRevisionTimingQualityValue.ANCHORED,
                isUserModified = true,
            )),
        )
        assertEquals(revisionId, repository.resolveEffectiveTranscription(RECORDING_ID)?.revisionId)
        assertNull(repository.resolveCurrentTranscriptSegmentSeek(RECORDING_ID, TRANSCRIPTION_ID, "segment"))
        repository.setCurrentTranscriptionRevision(TRANSCRIPTION_ID, null)
        assertEquals(CurrentCanonicalSegmentSeek("canonical", 16_000L, 100L),
            repository.resolveCurrentTranscriptSegmentSeek(RECORDING_ID, TRANSCRIPTION_ID, "segment"))
        assertNull(repository.resolveCurrentSummarySegmentSeek(RECORDING_ID, SUMMARY_ID, "bad-evidence"))
        assertNull(repository.resolveCurrentSummarySegmentSeek(RECORDING_ID, SUMMARY_ID, "span-evidence"))
        assertNull(repository.resolveCurrentSummarySegmentSeek("missing", SUMMARY_ID, "evidence"))
        insertCompletedSummary(SECOND_SUMMARY_ID, 8L, 9L)
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SECOND_SUMMARY_ID)
        assertNull(repository.resolveCurrentSummarySegmentSeek(RECORDING_ID, SUMMARY_ID, "evidence"))
        repository.setCurrentAiSummaryVersion(RECORDING_ID, SUMMARY_ID)
        database.recordingDao().updateState(RECORDING_ID, RecordingState.DELETING, 11L)
        assertNull(repository.resolveCurrentSummarySegmentSeek(RECORDING_ID, SUMMARY_ID, "evidence"))
    }

    private suspend fun insertRecording() {
        database.recordingDao().insertRecordingIgnore(
            RecordingEntity(
                id = RECORDING_ID,
                sourceType = RecordingSourceType.LOCAL_IMPORT,
                sourceRemoteIdentity = null,
                sourceDeviceAddress = null,
                originalFilename = "sample.wav",
                displayName = "sample",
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

    private suspend fun insertCompletedTranscription(
        id: String = TRANSCRIPTION_ID,
        createdAtMs: Long = 2L,
        completedAtMs: Long = 3L,
    ) {
        database.transcriptionDao().insertTranscription(
            TranscriptionEntity(
                id = id,
                recordingId = RECORDING_ID,
                mode = TranscriptionModeValue.FAST,
                state = TranscriptionStateValue.COMPLETED,
                sourceCanonicalAssetId = "canonical",
                sourceCanonicalSha256 =
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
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
                modelManifestDigest =
                    "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                createdAtMs = createdAtMs,
                startedAtMs = createdAtMs,
                updatedAtMs = completedAtMs,
                completedAtMs = completedAtMs,
                errorCode = null,
                errorMessage = null,
            ),
        )
    }

    private suspend fun insertCompletedSummary(
        id: String = SUMMARY_ID,
        createdAtMs: Long = 4L,
        completedAtMs: Long = 5L,
    ) {
        database.aiSummaryDao().insertSummary(
            AiSummaryEntity(
                id = id,
                recordingId = RECORDING_ID,
                transcriptionId = TRANSCRIPTION_ID,
                inputMode = AiSummaryInputModeValue.TRANSCRIPT_TEXT,
                mode = AiSummaryModeValue.SMART,
                model = "model",
                promptVersion = 1,
                resultSchemaVersion = 1,
                contentType = "MEETING",
                classificationConfidence = 0.9,
                structuredPayloadJson = """{"schemaVersion":1}""",
                displayText = "summary",
                status = AiSummaryStateValue.COMPLETED,
                createdAtMs = createdAtMs,
                startedAtMs = createdAtMs,
                updatedAtMs = completedAtMs,
                completedAtMs = completedAtMs,
                errorCode = null,
                sanitizedErrorMessage = null,
                alignmentIdSnapshot = null,
                sourceLineageSnapshot =
                    """{"transcriptionId":"$TRANSCRIPTION_ID"}""",
            ),
        )
    }

    private companion object {
        const val RECORDING_ID = "recording-stage12c"
        const val TRANSCRIPTION_ID = "transcription-stage12c"
        const val SECOND_TRANSCRIPTION_ID = "transcription-stage12c-2"
        const val SUMMARY_ID = "summary-stage12c"
        const val SECOND_SUMMARY_ID = "summary-stage12c-2"
    }
}
