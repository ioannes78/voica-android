package io.github.ioannes78.voica.database

import androidx.room.withTransaction
import io.github.ioannes78.voica.ai.AiSummaryRevisionCodec
import io.github.ioannes78.voica.ai.AiSummaryRevisionDocument
import io.github.ioannes78.voica.ai.AiSummaryRevisionEditor
import io.github.ioannes78.voica.ai.SummaryResultCodec
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

data class TranscriptionRevisionParagraphDraft(
    val text: String,
    val sourceAnchorRefsJson: String,
    val anchorStartSampleIndex: Long?,
    val anchorEndSampleIndexExclusive: Long?,
    val speakerId: String? = null,
    val speakerDisplayMode: String = TranscriptRevisionSpeakerDisplayModeValue.INHERIT,
    val timingQuality: String,
    val isUserModified: Boolean,
)

data class EffectiveTranscriptParagraph(
    val stableId: String,
    val text: String,
    val sourceAnchorRefsJson: String,
    val anchorStartSampleIndex: Long?,
    val anchorEndSampleIndexExclusive: Long?,
    val speakerId: String?,
    val speakerDisplayMode: String,
    val timingQuality: String,
    val isUserModified: Boolean,
)

data class EffectiveTranscriptionRef(
    val transcriptionId: String,
    val revisionId: String?,
)

data class EffectiveAiSummaryRef(
    val summaryId: String,
    val revisionId: String?,
)

/** Read-only current content from one Room snapshot; no adoption, recovery or writes. */
data class RecordingCurrentContentSnapshot(
    val recordingId: String,
    val transcription: EffectiveTranscriptionRef?,
    val transcriptionMode: String?,
    val canonicalProfileId: String?,
    val paragraphs: List<EffectiveTranscriptParagraph>,
    val summary: EffectiveAiSummaryRef?,
    val summaryModel: String?,
    val summaryDisplayText: String?,
    val summaryRevisionPayload: String?,
    val summarySourceTranscriptionId: String?,
    val summaryEvidence: List<AiSummaryEvidenceEntity>,
    val summaryStructuredPayload: String? = null,
)

/** Existing structured revision format; never substitute an original when a selected
 * revision cannot be decoded. Legacy unstructured results stay read-only. */
fun RecordingCurrentContentSnapshot.editableSummaryDocument(): AiSummaryRevisionDocument? {
    val ref = summary ?: return null
    return runCatching {
        if (ref.revisionId != null) {
            AiSummaryRevisionCodec.decode(requireNotNull(summaryRevisionPayload))
        } else {
            AiSummaryRevisionCodec.fromOriginal(SummaryResultCodec.decode(
                requireNotNull(summaryStructuredPayload), summaryEvidence.map { it.sourceRef }.toSet(),
            ))
        }
    }.getOrNull()
}

enum class RecordingContentEditKind { TRANSCRIPT_PARAGRAPH, SUMMARY_TITLE, SUMMARY_OVERVIEW, SUMMARY_ITEM }

data class RecordingContentEdit(val kind: RecordingContentEditKind, val targetId: String?, val text: String)

/** Bounded presentation-only lexical result. No AI retrieval or Q&A route. */
data class RecordingContentSearchHit(val recordingId: String, val kind: String, val title: String, val snippet: String)

/** Metadata-only history page. No model output or native handle is loaded. */
data class RecordingContentVersionRow(val id: String, val label: String, val createdAtMs: Long)

/** Metadata-only revision stamp to invalidate an older destructive confirmation. */
data class HistoricalContentRevisionStamp(
    val currentRevisionId: String?,
    val latestRevisionNumber: Int,
    val metadataUpdatedAtMs: Long?,
)

data class RecordingContentHistory(
    val recordingId: String,
    val transcriptOffset: Int,
    val summaryOffset: Int,
    val currentTranscription: EffectiveTranscriptionRef?,
    val currentSummary: EffectiveAiSummaryRef?,
    val transcriptions: List<RecordingContentVersionRow>,
    val summaries: List<RecordingContentVersionRow>,
    val hasMoreTranscriptions: Boolean,
    val hasMoreSummaries: Boolean,
    val transcriptionRevisionStamps: Map<String, HistoricalContentRevisionStamp> = emptyMap(),
    val summaryRevisionStamps: Map<String, HistoricalContentRevisionStamp> = emptyMap(),
)

enum class RecordingContentVersionKind { TRANSCRIPTION, SUMMARY }

/** Read-only projection of a verified existing transcript segment; never a runtime handle. */
data class CurrentCanonicalSegmentSeek(
    val assetId: String,
    val totalSampleCount: Long,
    val startSampleIndex: Long,
)

data class ContentCompletionDecision(
    val currentId: String?,
    val candidateId: String?,
    val adopted: Boolean,
)

sealed interface ContentVersionDeleteResult {
    data object NotFound : ContentVersionDeleteResult
    data object ActiveTask : ContentVersionDeleteResult
    data class ReferencedByAiSummaries(val count: Int) : ContentVersionDeleteResult
    data class Deleted(val fallbackVersionId: String?) : ContentVersionDeleteResult
}

class Stage12CContentRepository(
    private val database: VoicaDatabase,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao = database.stage12cContentDao()
    private val transcriptionDao = database.transcriptionDao()
    private val aiSummaryDao = database.aiSummaryDao()
    private val searchIndexRebuilder = SearchIndexRebuilder(database)

    fun observeTranscriptionMetadata(transcriptionId: String): Flow<TranscriptionUserMetadataEntity?> =
        dao.observeTranscriptionMetadata(transcriptionId)

    fun observeTranscriptionRevisions(transcriptionId: String): Flow<List<TranscriptionRevisionEntity>> =
        dao.observeTranscriptionRevisions(transcriptionId)

    fun observeAiSummaryMetadata(summaryId: String): Flow<AiSummaryUserMetadataEntity?> =
        dao.observeAiSummaryMetadata(summaryId)

    fun observeAiSummaryRevisions(summaryId: String): Flow<List<AiSummaryRevisionEntity>> =
        dao.observeAiSummaryRevisions(summaryId)

    fun observeContentSelection(recordingId: String): Flow<RecordingContentSelectionEntity?> =
        dao.observeContentSelection(recordingId)

    suspend fun loadTranscriptionMetadata(transcriptionId: String): TranscriptionUserMetadataEntity? =
        dao.findTranscriptionMetadata(transcriptionId)

    suspend fun loadTranscriptionRevisions(transcriptionId: String): List<TranscriptionRevisionEntity> =
        dao.observeTranscriptionRevisions(transcriptionId).first()

    suspend fun loadTranscriptionRevisionParagraphs(revisionId: String): List<TranscriptionRevisionParagraphEntity> =
        dao.loadTranscriptionRevisionParagraphs(revisionId)

    suspend fun loadAiSummaryMetadata(summaryId: String): AiSummaryUserMetadataEntity? =
        dao.findAiSummaryMetadata(summaryId)

    suspend fun loadAiSummaryRevisions(summaryId: String): List<AiSummaryRevisionEntity> =
        dao.observeAiSummaryRevisions(summaryId).first()

    suspend fun loadAiSummaryRevision(revisionId: String): AiSummaryRevisionEntity? =
        dao.findAiSummaryRevision(revisionId)

    suspend fun renameTranscriptionVersion(transcriptionId: String, displayName: String?) {
        val transcription = transcriptionDao.findTranscription(transcriptionId) ?: error("transcription not found")
        val current = dao.findTranscriptionMetadata(transcriptionId)
        dao.upsertTranscriptionMetadata(
            TranscriptionUserMetadataEntity(
                transcriptionId = transcription.id,
                displayName = displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(120),
                currentRevisionId = current?.currentRevisionId,
                updatedAtMs = nowMs(),
            ),
        )
        searchIndexRebuilder.reindexEffectiveRecording(transcription.recordingId)
    }

    suspend fun createTranscriptionRevision(
        transcriptionId: String,
        paragraphs: List<TranscriptionRevisionParagraphDraft>,
    ): String {
        val transcription = transcriptionDao.findTranscription(transcriptionId) ?: error("transcription not found")
        require(transcription.state == TranscriptionStateValue.COMPLETED) {
            "only completed transcription can be revised"
        }
        validateParagraphs(paragraphs, transcription.totalSampleCount)

        val revisionId = newId()
        val now = nowMs()
        database.withTransaction {
            val metadata = dao.findTranscriptionMetadata(transcriptionId)
            val revisionNumber = dao.maxTranscriptionRevisionNumber(transcriptionId) + 1
            dao.insertTranscriptionRevision(
                TranscriptionRevisionEntity(
                    id = revisionId,
                    transcriptionId = transcriptionId,
                    revisionNumber = revisionNumber,
                    parentRevisionId = metadata?.currentRevisionId,
                    createdAtMs = now,
                    updatedAtMs = now,
                ),
            )
            dao.insertTranscriptionRevisionParagraphs(
                paragraphs.mapIndexed { index, paragraph ->
                    TranscriptionRevisionParagraphEntity(
                        id = newId(),
                        revisionId = revisionId,
                        paragraphIndex = index,
                        text = paragraph.text,
                        sourceAnchorRefsJson = paragraph.sourceAnchorRefsJson,
                        anchorStartSampleIndex = paragraph.anchorStartSampleIndex,
                        anchorEndSampleIndexExclusive = paragraph.anchorEndSampleIndexExclusive,
                        speakerId = paragraph.speakerId,
                        speakerDisplayMode = paragraph.speakerDisplayMode,
                        timingQuality = paragraph.timingQuality,
                        isUserModified = paragraph.isUserModified,
                    )
                },
            )
            dao.upsertTranscriptionMetadata(
                TranscriptionUserMetadataEntity(
                    transcriptionId = transcriptionId,
                    displayName = metadata?.displayName,
                    currentRevisionId = revisionId,
                    updatedAtMs = now,
                ),
            )
        }
        searchIndexRebuilder.reindexEffectiveRecording(transcription.recordingId)
        return revisionId
    }

    suspend fun loadEffectiveTranscriptParagraphs(transcriptionId: String): List<EffectiveTranscriptParagraph> {
        val transcription = transcriptionDao.findTranscription(transcriptionId) ?: return emptyList()
        val currentRevisionId = validCurrentTranscriptionRevisionId(transcriptionId)
        if (currentRevisionId != null) {
            return dao.loadTranscriptionRevisionParagraphs(currentRevisionId).map { paragraph ->
                EffectiveTranscriptParagraph(
                    stableId = paragraph.id,
                    text = paragraph.text,
                    sourceAnchorRefsJson = paragraph.sourceAnchorRefsJson,
                    anchorStartSampleIndex = paragraph.anchorStartSampleIndex,
                    anchorEndSampleIndexExclusive = paragraph.anchorEndSampleIndexExclusive,
                    speakerId = paragraph.speakerId,
                    speakerDisplayMode = paragraph.speakerDisplayMode,
                    timingQuality = paragraph.timingQuality,
                    isUserModified = paragraph.isUserModified,
                )
            }
        }
        return transcriptionDao.loadSegments(transcription.id).map { segment ->
            EffectiveTranscriptParagraph(
                stableId = segment.id,
                text = segment.finalText,
                sourceAnchorRefsJson = "[\"SEGMENT:${segment.id}\"]",
                anchorStartSampleIndex = segment.startSampleIndex,
                anchorEndSampleIndexExclusive = segment.endSampleIndexExclusive,
                speakerId = null,
                speakerDisplayMode = TranscriptRevisionSpeakerDisplayModeValue.INHERIT,
                timingQuality = TranscriptRevisionTimingQualityValue.EXACT,
                isUserModified = false,
            )
        }
    }

    suspend fun setCurrentTranscriptionRevision(transcriptionId: String, revisionId: String?) {
        val transcription = transcriptionDao.findTranscription(transcriptionId) ?: error("transcription not found")
        val revision = revisionId?.let { dao.findTranscriptionRevision(it) }
        require(revisionId == null || revision?.transcriptionId == transcriptionId) {
            "revision does not belong to transcription"
        }
        val metadata = dao.findTranscriptionMetadata(transcriptionId)
        dao.upsertTranscriptionMetadata(
            TranscriptionUserMetadataEntity(
                transcriptionId = transcription.id,
                displayName = metadata?.displayName,
                currentRevisionId = revisionId,
                updatedAtMs = nowMs(),
            ),
        )
        searchIndexRebuilder.reindexEffectiveRecording(transcription.recordingId)
    }

    suspend fun deleteTranscriptionRevision(revisionId: String): Boolean {
        val revision = dao.findTranscriptionRevision(revisionId) ?: return false
        val transcription = transcriptionDao.findTranscription(revision.transcriptionId)
        val deleted = database.withTransaction {
            val metadata = dao.findTranscriptionMetadata(revision.transcriptionId)
            val wasCurrent = metadata?.currentRevisionId == revisionId
            val deleted = dao.deleteTranscriptionRevision(revisionId) == 1
            if (deleted && wasCurrent) {
                val fallback = dao.findLatestTranscriptionRevision(revision.transcriptionId)
                dao.upsertTranscriptionMetadata(
                    TranscriptionUserMetadataEntity(
                        transcriptionId = revision.transcriptionId,
                        displayName = metadata?.displayName,
                        currentRevisionId = fallback?.id,
                        updatedAtMs = nowMs(),
                    ),
                )
            }
            deleted
        }
        if (deleted && transcription != null) {
            searchIndexRebuilder.reindexEffectiveRecording(transcription.recordingId)
        }
        return deleted
    }

    suspend fun createAiSummaryRevision(
        summaryId: String,
        revisionPayloadJson: String,
        revisionSchemaVersion: Int = 1,
    ): String {
        require(revisionPayloadJson.isNotBlank())
        require(revisionSchemaVersion >= 1)
        val summary = aiSummaryDao.findSummary(summaryId) ?: error("AI summary not found")
        require(summary.status == AiSummaryStateValue.COMPLETED) {
            "only completed AI summary can be revised"
        }

        val revisionId = newId()
        val now = nowMs()
        database.withTransaction {
            val metadata = dao.findAiSummaryMetadata(summaryId)
            val revisionNumber = dao.maxAiSummaryRevisionNumber(summaryId) + 1
            dao.insertAiSummaryRevision(
                AiSummaryRevisionEntity(
                    id = revisionId,
                    aiSummaryId = summaryId,
                    revisionNumber = revisionNumber,
                    parentRevisionId = metadata?.currentRevisionId,
                    revisionSchemaVersion = revisionSchemaVersion,
                    revisionPayloadJson = revisionPayloadJson,
                    createdAtMs = now,
                    updatedAtMs = now,
                ),
            )
            dao.upsertAiSummaryMetadata(
                AiSummaryUserMetadataEntity(
                    aiSummaryId = summaryId,
                    currentRevisionId = revisionId,
                    updatedAtMs = now,
                ),
            )
        }
        searchIndexRebuilder.reindexEffectiveRecording(summary.recordingId)
        return revisionId
    }

    suspend fun setCurrentAiSummaryRevision(summaryId: String, revisionId: String?) {
        val summary = aiSummaryDao.findSummary(summaryId) ?: error("AI summary not found")
        val revision = revisionId?.let { dao.findAiSummaryRevision(it) }
        require(revisionId == null || revision?.aiSummaryId == summaryId) {
            "revision does not belong to AI summary"
        }
        dao.upsertAiSummaryMetadata(
            AiSummaryUserMetadataEntity(
                aiSummaryId = summaryId,
                currentRevisionId = revisionId,
                updatedAtMs = nowMs(),
            ),
        )
        searchIndexRebuilder.reindexEffectiveRecording(summary.recordingId)
    }

    suspend fun deleteAiSummaryRevision(revisionId: String): Boolean {
        val revision = dao.findAiSummaryRevision(revisionId) ?: return false
        val summary = aiSummaryDao.findSummary(revision.aiSummaryId)
        val deleted = database.withTransaction {
            val metadata = dao.findAiSummaryMetadata(revision.aiSummaryId)
            val wasCurrent = metadata?.currentRevisionId == revisionId
            val deleted = dao.deleteAiSummaryRevision(revisionId) == 1
            if (deleted && wasCurrent) {
                val fallback = dao.findLatestAiSummaryRevision(revision.aiSummaryId)
                dao.upsertAiSummaryMetadata(
                    AiSummaryUserMetadataEntity(
                        aiSummaryId = revision.aiSummaryId,
                        currentRevisionId = fallback?.id,
                        updatedAtMs = nowMs(),
                    ),
                )
            }
            deleted
        }
        if (deleted && summary != null) {
            searchIndexRebuilder.reindexEffectiveRecording(summary.recordingId)
        }
        return deleted
    }

    /** Read the existing current-effective selections and their payloads atomically.
     *  Inactive/deleting recordings must not expose retained content. */
    suspend fun loadRecordingCurrentContent(recordingId: String): RecordingCurrentContentSnapshot? =
        database.withTransaction {
            if (!database.recordingDao().isRecordingActive(recordingId)) return@withTransaction null
            val transcription = resolveEffectiveTranscription(recordingId)
            val transcript = transcription?.let { transcriptionDao.findTranscription(it.transcriptionId) }
            check(transcription == null || (transcript?.recordingId == recordingId &&
                transcript.state == TranscriptionStateValue.COMPLETED))
            val paragraphs = transcription?.let {
                loadEffectiveTranscriptParagraphs(it.transcriptionId)
            }.orEmpty()
            val summary = resolveEffectiveAiSummary(recordingId)
            val entity = summary?.let { aiSummaryDao.findSummary(it.summaryId) }
            check(summary == null || (entity?.recordingId == recordingId &&
                entity.status == AiSummaryStateValue.COMPLETED))
            entity?.transcriptionId?.let { sourceId ->
                check(transcriptionDao.findTranscription(sourceId)?.recordingId == recordingId)
            }
            val revision = summary?.let { ref ->
                ref.revisionId?.let { revisionId ->
                    dao.findAiSummaryRevision(revisionId).also {
                        check(it?.aiSummaryId == ref.summaryId)
                    }
                }
            }
            RecordingCurrentContentSnapshot(recordingId, transcription, transcript?.mode,
                transcript?.canonicalProfileId, paragraphs, summary, entity?.model,
                entity?.displayText, revision?.revisionPayloadJson, entity?.transcriptionId,
                summary?.let { aiSummaryDao.loadEvidence(it.summaryId) }.orEmpty(), entity?.structuredPayloadJson)
        }

    /** One explicit edit of a currently displayed recording snapshot. The existing
     * revision APIs and reindex run in the same outer transaction as stale/active checks.
     * Keep all original versions and original evidence; do not fabricate timing. */
    suspend fun editRecordingCurrentContent(
        expected: RecordingCurrentContentSnapshot, edit: RecordingContentEdit,
    ): Boolean = database.withTransaction {
        val value = edit.text.trim()
        if (value.isEmpty() || value.length > 16_384) return@withTransaction false
        val current = loadRecordingCurrentContent(expected.recordingId)
        if (current == null || current != expected) return@withTransaction false
        when (edit.kind) {
            RecordingContentEditKind.TRANSCRIPT_PARAGRAPH -> {
                val ref = current.transcription ?: return@withTransaction false
                val target = current.paragraphs.singleOrNull { it.stableId == edit.targetId }
                    ?: return@withTransaction false
                if (target.text == value) return@withTransaction false
                val drafts = current.paragraphs.map { paragraph ->
                    val changed = paragraph.stableId == target.stableId
                    val timing = if (!changed) paragraph.timingQuality
                    else if (paragraph.anchorStartSampleIndex != null && paragraph.anchorEndSampleIndexExclusive != null &&
                        paragraph.timingQuality != TranscriptRevisionTimingQualityValue.APPROXIMATE) {
                        TranscriptRevisionTimingQualityValue.ANCHORED
                    } else TranscriptRevisionTimingQualityValue.APPROXIMATE
                    TranscriptionRevisionParagraphDraft(
                        if (changed) value else paragraph.text, paragraph.sourceAnchorRefsJson,
                        paragraph.anchorStartSampleIndex, paragraph.anchorEndSampleIndexExclusive, paragraph.speakerId,
                        paragraph.speakerDisplayMode, timing, changed || paragraph.isUserModified,
                    )
                }
                createTranscriptionRevision(ref.transcriptionId, drafts)
            }
            else -> {
                val ref = current.summary ?: return@withTransaction false
                val document = current.editableSummaryDocument() ?: return@withTransaction false
                val edited = when (edit.kind) {
                    RecordingContentEditKind.SUMMARY_TITLE ->
                        if (edit.targetId == null) AiSummaryRevisionEditor.editTitle(document, value) else return@withTransaction false
                    RecordingContentEditKind.SUMMARY_OVERVIEW ->
                        if (edit.targetId == null) AiSummaryRevisionEditor.editOverview(document, value) else return@withTransaction false
                    RecordingContentEditKind.SUMMARY_ITEM -> {
                        val target = edit.targetId ?: return@withTransaction false
                        if (document.sections.flatMap { it.items }.count { it.id == target } != 1) return@withTransaction false
                        AiSummaryRevisionEditor.editItem(document, target, value)
                    }
                    else -> return@withTransaction false
                }
                if (edited == document) return@withTransaction false
                val encoded = AiSummaryRevisionCodec.encode(edited)
                check(AiSummaryRevisionCodec.decode(encoded) == edited)
                createAiSummaryRevision(ref.summaryId, encoded, edited.schemaVersion)
            }
        }
        true
    }

    /** Explicit local lexical search via the existing Stage 14 FTS index.
     * Refresh the existing index only on request, and exclude stale effective
     * versions/revisions, inactive rows and corrupt selected summary revisions. */
    suspend fun searchRecordingCurrentContent(query: String): List<RecordingContentSearchHit> =
        database.withTransaction {
            val term = query.trim()
            if (term.isEmpty() || term.length > 100) return@withTransaction emptyList()
            searchIndexRebuilder.rebuildIfRequired()
            val types = setOf(SearchDocumentTypeValue.RECORDING, SearchDocumentTypeValue.TRANSCRIPT_UNIT,
                SearchDocumentTypeValue.SUMMARY_TITLE_OVERVIEW, SearchDocumentTypeValue.SUMMARY_ITEM)
            val rows = UnifiedSearchRepository(database).search(term, types, limit = 50)
            val result = mutableListOf<RecordingContentSearchHit>()
            for (row in rows) {
                val id = row.recordingId ?: continue
                if (!database.recordingDao().isRecordingActive(id)) continue
                when (row.documentType) {
                    SearchDocumentTypeValue.RECORDING -> Unit
                    SearchDocumentTypeValue.TRANSCRIPT_UNIT -> {
                        val ref = resolveEffectiveTranscription(id) ?: continue
                        if (row.transcriptionId != ref.transcriptionId || row.revisionId != ref.revisionId) continue
                    }
                    SearchDocumentTypeValue.SUMMARY_TITLE_OVERVIEW, SearchDocumentTypeValue.SUMMARY_ITEM -> {
                        val ref = resolveEffectiveAiSummary(id) ?: continue
                        if (row.aiSummaryId != ref.summaryId || row.revisionId != ref.revisionId) continue
                        if (ref.revisionId != null) {
                            val revision = dao.findAiSummaryRevision(ref.revisionId) ?: continue
                            if (revision.aiSummaryId != ref.summaryId ||
                                runCatching { AiSummaryRevisionCodec.decode(revision.revisionPayloadJson) }.isFailure) continue
                        }
                    }
                    else -> continue
                }
                result += RecordingContentSearchHit(id, row.documentType,
                    row.displayTitle.take(120), row.displayText.take(240))
            }
            result.toList()
        }

    /** The bounded metadata page and effective selections share the same Room snapshot. */
    suspend fun loadRecordingContentHistory(
        recordingId: String, transcriptOffset: Int = 0, summaryOffset: Int = 0,
    ): RecordingContentHistory? = database.withTransaction {
        require(transcriptOffset >= 0 && summaryOffset >= 0)
        if (!database.recordingDao().isRecordingActive(recordingId)) return@withTransaction null
        val pageSize = 25
        val transcripts = transcriptionDao.loadCompletedHistoryPage(recordingId, pageSize + 1, transcriptOffset)
        val summaries = aiSummaryDao.loadCompletedHistoryPage(recordingId, pageSize + 1, summaryOffset)
        val transcriptRows = transcripts.take(pageSize)
        val summaryRows = summaries.take(pageSize)
        val transcriptMetadata = transcriptRows.associate { it.id to dao.findTranscriptionMetadata(it.id) }
        RecordingContentHistory(
            recordingId, transcriptOffset, summaryOffset, resolveEffectiveTranscription(recordingId), resolveEffectiveAiSummary(recordingId),
            transcriptRows.map { row ->
                row.copy(label = transcriptMetadata[row.id]?.displayName?.takeIf { it.isNotBlank() } ?: row.label)
            }, summaryRows, transcripts.size > pageSize, summaries.size > pageSize,
            transcriptionRevisionStamps = transcriptRows.associate { row ->
                val metadata = transcriptMetadata[row.id]
                row.id to HistoricalContentRevisionStamp(metadata?.currentRevisionId,
                    dao.maxTranscriptionRevisionNumber(row.id), metadata?.updatedAtMs)
            },
            summaryRevisionStamps = summaryRows.associate { row ->
                val metadata = dao.findAiSummaryMetadata(row.id)
                row.id to HistoricalContentRevisionStamp(metadata?.currentRevisionId,
                    dao.maxAiSummaryRevisionNumber(row.id), metadata?.updatedAtMs)
            },
        )
    }

    /** Explicit selection only. Recheck active recording + both effective refs inside the
     * existing Room transaction, including the existing search-index update. */
    suspend fun adoptRecordingContentVersion(
        expected: RecordingContentHistory, kind: RecordingContentVersionKind, targetId: String,
    ): Boolean = database.withTransaction {
        val recordingId = expected.recordingId
        if (!database.recordingDao().isRecordingActive(recordingId) ||
            resolveEffectiveTranscription(recordingId) != expected.currentTranscription ||
            resolveEffectiveAiSummary(recordingId) != expected.currentSummary
        ) return@withTransaction false
        when (kind) {
            RecordingContentVersionKind.TRANSCRIPTION -> {
                if (expected.transcriptions.none { it.id == targetId }) return@withTransaction false
                val target = transcriptionDao.findTranscription(targetId)
                if (target?.recordingId != recordingId || target.state != TranscriptionStateValue.COMPLETED) {
                    return@withTransaction false
                }
                setCurrentTranscriptionVersion(recordingId, targetId)
            }
            RecordingContentVersionKind.SUMMARY -> {
                if (expected.summaries.none { it.id == targetId }) return@withTransaction false
                val target = aiSummaryDao.findSummary(targetId)
                if (target?.recordingId != recordingId || target.status != AiSummaryStateValue.COMPLETED ||
                    (target.transcriptionId != null &&
                        transcriptionDao.findTranscription(target.transcriptionId)?.recordingId != recordingId)
                ) return@withTransaction false
                setCurrentAiSummaryVersion(recordingId, targetId)
            }
        }
        true
    }

    /** Explicitly delete a non-current completed version from the exact visible history page.
     * Preserve current selections and summary provenance; reuse the existing delete and index
     * transaction. A stale page, missing recording or dependent summary cannot delete data. */
    suspend fun deleteHistoricalRecordingContentVersion(
        expected: RecordingContentHistory, kind: RecordingContentVersionKind, targetId: String,
    ): Boolean = database.withTransaction {
        val current = loadRecordingContentHistory(expected.recordingId, expected.transcriptOffset, expected.summaryOffset)
        if (current == null || current != expected) return@withTransaction false
        val outcome = when (kind) {
            RecordingContentVersionKind.TRANSCRIPTION -> {
                if (targetId == current.currentTranscription?.transcriptionId ||
                    current.transcriptions.none { it.id == targetId }) return@withTransaction false
                val target = transcriptionDao.findTranscription(targetId)
                if (target?.recordingId != current.recordingId ||
                    target.state != TranscriptionStateValue.COMPLETED) return@withTransaction false
                deleteTranscriptionVersion(targetId)
            }
            RecordingContentVersionKind.SUMMARY -> {
                if (targetId == current.currentSummary?.summaryId ||
                    current.summaries.none { it.id == targetId }) return@withTransaction false
                val target = aiSummaryDao.findSummary(targetId)
                if (target?.recordingId != current.recordingId ||
                    target.status != AiSummaryStateValue.COMPLETED) return@withTransaction false
                deleteAiSummaryVersion(targetId)
            }
        }
        if (outcome !is ContentVersionDeleteResult.Deleted) return@withTransaction false
        // A selection changed unexpectedly: fail the outer Room transaction, including the delete.
        check(resolveEffectiveTranscription(current.recordingId) == current.currentTranscription)
        check(resolveEffectiveAiSummary(current.recordingId) == current.currentSummary)
        true
    }

    /**
     * Re-resolve the exact current summary at click time. Only original, exact segment evidence
     * is admitted here; speaker spans and edited anchors require their own verified mapping.
     */
    suspend fun resolveCurrentSummarySegmentSeek(
        recordingId: String, summaryId: String, evidenceId: String,
    ): CurrentCanonicalSegmentSeek? = database.withTransaction {
        if (!database.recordingDao().isRecordingActive(recordingId) ||
            resolveCurrentAiSummaryId(recordingId) != summaryId) return@withTransaction null
        val summary = aiSummaryDao.findSummary(summaryId) ?: return@withTransaction null
        if (summary.recordingId != recordingId || summary.status != AiSummaryStateValue.COMPLETED) return@withTransaction null
        val sourceId = summary.transcriptionId ?: return@withTransaction null
        val transcript = transcriptionDao.findTranscription(sourceId) ?: return@withTransaction null
        if (transcript.recordingId != recordingId || transcript.state != TranscriptionStateValue.COMPLETED ||
            transcript.canonicalProfileId != "CANONICAL_PCM16_16000_MONO_WAV_V1") return@withTransaction null
        val evidence = aiSummaryDao.loadEvidence(summaryId).singleOrNull { it.id == evidenceId }
            ?: return@withTransaction null
        if (evidence.aiSummaryId != summaryId || evidence.sourceKind != "TRANSCRIPT_SEGMENT" ||
            evidence.startSampleIndex < 0L || evidence.endSampleIndexExclusive <= evidence.startSampleIndex ||
            evidence.endSampleIndexExclusive > transcript.totalSampleCount) return@withTransaction null
        val segment = transcriptionDao.loadSegments(sourceId).singleOrNull { it.id == evidence.sourceId }
            ?: return@withTransaction null
        if (segment.transcriptionId != sourceId || segment.startSampleIndex != evidence.startSampleIndex ||
            segment.endSampleIndexExclusive != evidence.endSampleIndexExclusive) return@withTransaction null
        resolveCanonicalSegmentSeek(recordingId, transcript, segment)
    }

    /** Original exact segment only: a revised or no-longer-current transcript is not a seek authority. */
    suspend fun resolveCurrentTranscriptSegmentSeek(
        recordingId: String, transcriptionId: String, segmentId: String,
    ): CurrentCanonicalSegmentSeek? = database.withTransaction {
        if (!database.recordingDao().isRecordingActive(recordingId) ||
            resolveEffectiveTranscription(recordingId) != EffectiveTranscriptionRef(transcriptionId, null)) return@withTransaction null
        val transcript = transcriptionDao.findTranscription(transcriptionId) ?: return@withTransaction null
        val segment = transcriptionDao.loadSegments(transcriptionId).singleOrNull { it.id == segmentId }
            ?: return@withTransaction null
        resolveCanonicalSegmentSeek(recordingId, transcript, segment)
    }

    private suspend fun resolveCanonicalSegmentSeek(
        recordingId: String, transcript: TranscriptionEntity, segment: TranscriptSegmentEntity,
    ): CurrentCanonicalSegmentSeek? {
        if (transcript.recordingId != recordingId || transcript.state != TranscriptionStateValue.COMPLETED ||
            transcript.canonicalProfileId != "CANONICAL_PCM16_16000_MONO_WAV_V1" ||
            segment.transcriptionId != transcript.id || segment.startSampleIndex < 0L ||
            segment.endSampleIndexExclusive <= segment.startSampleIndex ||
            segment.endSampleIndexExclusive > transcript.totalSampleCount) return null
        val asset = database.recordingDao().findAsset(recordingId, AudioAssetRole.CANONICAL_WAV) ?: return null
        if (asset.recordingId != recordingId || asset.assetId != transcript.sourceCanonicalAssetId ||
            asset.integrityState != AudioIntegrityState.VERIFIED || asset.formatValidationState != AudioValidationState.VALID ||
            asset.sampleRateHz != 16_000 || asset.channelCount != 1 ||
            !asset.sha256.matches(Regex("[0-9a-fA-F]{64}")) ||
            !asset.sha256.equals(transcript.sourceCanonicalSha256, ignoreCase = true)) return null
        return CurrentCanonicalSegmentSeek(asset.assetId, transcript.totalSampleCount, segment.startSampleIndex)
    }

    suspend fun resolveCurrentTranscriptionId(recordingId: String): String? {
        val selectedId = dao.findContentSelection(recordingId)?.currentTranscriptionId
        val selected = selectedId?.let { transcriptionDao.findTranscription(it) }
        if (selected?.recordingId == recordingId && selected.state == TranscriptionStateValue.COMPLETED) {
            return selected.id
        }
        return transcriptionDao.findLatestCompleted(recordingId)?.id
    }

    suspend fun resolveEffectiveTranscription(recordingId: String): EffectiveTranscriptionRef? {
        val transcriptionId = resolveCurrentTranscriptionId(recordingId) ?: return null
        return EffectiveTranscriptionRef(
            transcriptionId = transcriptionId,
            revisionId = validCurrentTranscriptionRevisionId(transcriptionId),
        )
    }

    suspend fun resolveCurrentAiSummaryId(recordingId: String): String? {
        val selectedId = dao.findContentSelection(recordingId)?.currentAiSummaryId
        val selected = selectedId?.let { aiSummaryDao.findSummary(it) }
        if (selected?.recordingId == recordingId && selected.status == AiSummaryStateValue.COMPLETED) {
            return selected.id
        }
        return aiSummaryDao.findLatestCompleted(recordingId)?.id
    }

    suspend fun resolveEffectiveAiSummary(recordingId: String): EffectiveAiSummaryRef? {
        val summaryId = resolveCurrentAiSummaryId(recordingId) ?: return null
        return EffectiveAiSummaryRef(
            summaryId = summaryId,
            revisionId = validCurrentAiSummaryRevisionId(summaryId),
        )
    }

    suspend fun resolveTranscriptionCandidateId(recordingId: String): String? {
        val currentId = resolveCurrentTranscriptionId(recordingId) ?: return null
        val current = transcriptionDao.findTranscription(currentId) ?: return null
        val candidate = transcriptionDao.findLatestCompletedExcluding(recordingId, currentId) ?: return null
        return candidate.id.takeIf {
            isNewer(
                candidate.completedAtMs,
                candidate.createdAtMs,
                current.completedAtMs,
                current.createdAtMs,
            )
        }
    }

    suspend fun resolveAiSummaryCandidateId(recordingId: String): String? {
        val currentId = resolveCurrentAiSummaryId(recordingId) ?: return null
        val current = aiSummaryDao.findSummary(currentId) ?: return null
        val candidate = aiSummaryDao.findLatestCompletedExcluding(recordingId, currentId) ?: return null
        return candidate.id.takeIf {
            isNewer(
                candidate.completedAtMs,
                candidate.createdAtMs,
                current.completedAtMs,
                current.createdAtMs,
            )
        }
    }

    suspend fun onTranscriptionCompleted(
        recordingId: String,
        transcriptionId: String,
    ): ContentCompletionDecision {
        val completed = transcriptionDao.findTranscription(transcriptionId) ?: error("transcription not found")
        require(completed.recordingId == recordingId && completed.state == TranscriptionStateValue.COMPLETED)

        val decision = database.withTransaction {
            val selection = dao.findContentSelection(recordingId)
            val persisted = selection?.currentTranscriptionId?.let { transcriptionDao.findTranscription(it) }
            val validPersisted =
                persisted?.takeIf {
                    it.recordingId == recordingId && it.state == TranscriptionStateValue.COMPLETED
                }
            val currentId =
                when {
                    validPersisted != null -> validPersisted.id
                    else ->
                        transcriptionDao.findLatestCompletedExcluding(recordingId, transcriptionId)?.id
                            ?: transcriptionId
                }
            val row =
                (selection ?: RecordingContentSelectionEntity(
                    recordingId = recordingId,
                    currentTranscriptionId = null,
                    currentAiSummaryId = null,
                    updatedAtMs = nowMs(),
                )).copy(
                    currentTranscriptionId = currentId,
                    updatedAtMs = nowMs(),
                )
            dao.upsertContentSelection(row)
            ContentCompletionDecision(
                currentId = currentId,
                candidateId = transcriptionId.takeIf { it != currentId },
                adopted = currentId == transcriptionId,
            )
        }
        searchIndexRebuilder.reindexEffectiveRecording(recordingId)
        return decision
    }

    suspend fun onAiSummaryCompleted(
        recordingId: String,
        summaryId: String,
    ): ContentCompletionDecision {
        val completed = aiSummaryDao.findSummary(summaryId) ?: error("AI summary not found")
        require(completed.recordingId == recordingId && completed.status == AiSummaryStateValue.COMPLETED)

        val decision = database.withTransaction {
            val selection = dao.findContentSelection(recordingId)
            val persisted = selection?.currentAiSummaryId?.let { aiSummaryDao.findSummary(it) }
            val validPersisted =
                persisted?.takeIf {
                    it.recordingId == recordingId && it.status == AiSummaryStateValue.COMPLETED
                }
            val currentId =
                when {
                    validPersisted != null -> validPersisted.id
                    else ->
                        aiSummaryDao.findLatestCompletedExcluding(recordingId, summaryId)?.id
                            ?: summaryId
                }
            val row =
                (selection ?: RecordingContentSelectionEntity(
                    recordingId = recordingId,
                    currentTranscriptionId = null,
                    currentAiSummaryId = null,
                    updatedAtMs = nowMs(),
                )).copy(
                    currentAiSummaryId = currentId,
                    updatedAtMs = nowMs(),
                )
            dao.upsertContentSelection(row)
            ContentCompletionDecision(
                currentId = currentId,
                candidateId = summaryId.takeIf { it != currentId },
                adopted = currentId == summaryId,
            )
        }
        searchIndexRebuilder.reindexEffectiveRecording(recordingId)
        return decision
    }

    suspend fun setCurrentTranscriptionVersion(recordingId: String, transcriptionId: String?) {
        val selected = transcriptionId?.let { transcriptionDao.findTranscription(it) }
        require(
            transcriptionId == null ||
                (selected?.recordingId == recordingId && selected.state == TranscriptionStateValue.COMPLETED),
        )
        val current = dao.findContentSelection(recordingId)
        dao.upsertContentSelection(
            RecordingContentSelectionEntity(
                recordingId = recordingId,
                currentTranscriptionId = transcriptionId,
                currentAiSummaryId = current?.currentAiSummaryId,
                updatedAtMs = nowMs(),
            ),
        )
        searchIndexRebuilder.reindexEffectiveRecording(recordingId)
    }

    suspend fun setCurrentAiSummaryVersion(recordingId: String, summaryId: String?) {
        val selected = summaryId?.let { aiSummaryDao.findSummary(it) }
        require(
            summaryId == null ||
                (selected?.recordingId == recordingId && selected.status == AiSummaryStateValue.COMPLETED),
        )
        val current = dao.findContentSelection(recordingId)
        dao.upsertContentSelection(
            RecordingContentSelectionEntity(
                recordingId = recordingId,
                currentTranscriptionId = current?.currentTranscriptionId,
                currentAiSummaryId = summaryId,
                updatedAtMs = nowMs(),
            ),
        )
        searchIndexRebuilder.reindexEffectiveRecording(recordingId)
    }

    suspend fun deleteTranscriptionVersion(transcriptionId: String): ContentVersionDeleteResult {
        val transcription = transcriptionDao.findTranscription(transcriptionId)
            ?: return ContentVersionDeleteResult.NotFound
        if (transcription.state in TranscriptionStateValue.ACTIVE) {
            return ContentVersionDeleteResult.ActiveTask
        }
        val outcome = database.withTransaction {
            val dependentSummaries = aiSummaryDao.countForTranscription(transcriptionId)
            if (dependentSummaries > 0) {
                return@withTransaction ContentVersionDeleteResult.ReferencedByAiSummaries(
                    dependentSummaries,
                )
            }
            check(transcriptionDao.deleteVersion(transcriptionId) == 1)
            val fallback = transcriptionDao.findLatestCompleted(transcription.recordingId)?.id
            val selection = dao.findContentSelection(transcription.recordingId)
            if (selection?.currentTranscriptionId == transcriptionId) {
                dao.upsertContentSelection(
                    selection.copy(
                        currentTranscriptionId = fallback,
                        updatedAtMs = nowMs(),
                    ),
                )
            }
            ContentVersionDeleteResult.Deleted(fallback)
        }
        if (outcome is ContentVersionDeleteResult.Deleted) {
            searchIndexRebuilder.reindexEffectiveRecording(transcription.recordingId)
        }
        return outcome
    }

    suspend fun deleteAiSummaryVersion(summaryId: String): ContentVersionDeleteResult {
        val summary = aiSummaryDao.findSummary(summaryId)
            ?: return ContentVersionDeleteResult.NotFound
        if (summary.status in AiSummaryStateValue.ACTIVE) {
            return ContentVersionDeleteResult.ActiveTask
        }
        val outcome = database.withTransaction {
            check(aiSummaryDao.deleteVersion(summaryId) == 1)
            val fallback = aiSummaryDao.findLatestCompleted(summary.recordingId)?.id
            val selection = dao.findContentSelection(summary.recordingId)
            if (selection?.currentAiSummaryId == summaryId) {
                dao.upsertContentSelection(
                    selection.copy(
                        currentAiSummaryId = fallback,
                        updatedAtMs = nowMs(),
                    ),
                )
            }
            ContentVersionDeleteResult.Deleted(fallback)
        }
        if (outcome is ContentVersionDeleteResult.Deleted) {
            searchIndexRebuilder.reindexEffectiveRecording(summary.recordingId)
        }
        return outcome
    }

    private suspend fun validCurrentTranscriptionRevisionId(transcriptionId: String): String? {
        val revisionId = dao.findTranscriptionMetadata(transcriptionId)?.currentRevisionId ?: return null
        return dao.findTranscriptionRevision(revisionId)
            ?.takeIf { it.transcriptionId == transcriptionId }
            ?.id
    }

    private suspend fun validCurrentAiSummaryRevisionId(summaryId: String): String? {
        val revisionId = dao.findAiSummaryMetadata(summaryId)?.currentRevisionId ?: return null
        return dao.findAiSummaryRevision(revisionId)
            ?.takeIf { it.aiSummaryId == summaryId }
            ?.id
    }

    private fun isNewer(
        candidateCompletedAtMs: Long?,
        candidateCreatedAtMs: Long,
        currentCompletedAtMs: Long?,
        currentCreatedAtMs: Long,
    ): Boolean {
        val candidateTime = candidateCompletedAtMs ?: candidateCreatedAtMs
        val currentTime = currentCompletedAtMs ?: currentCreatedAtMs
        return candidateTime > currentTime ||
            (candidateTime == currentTime && candidateCreatedAtMs > currentCreatedAtMs)
    }

    private fun validateParagraphs(
        paragraphs: List<TranscriptionRevisionParagraphDraft>,
        totalSampleCount: Long,
    ) {
        require(paragraphs.isNotEmpty())
        paragraphs.forEach { paragraph ->
            require(paragraph.text.isNotBlank())
            require(paragraph.sourceAnchorRefsJson.isNotBlank())
            require(paragraph.speakerDisplayMode in TranscriptRevisionSpeakerDisplayModeValue.ALL)
            require(paragraph.timingQuality in TranscriptRevisionTimingQualityValue.ALL)
            val start = paragraph.anchorStartSampleIndex
            val end = paragraph.anchorEndSampleIndexExclusive
            require((start == null) == (end == null))
            if (start != null && end != null) {
                require(start >= 0L)
                require(end > start)
                require(end <= totalSampleCount)
            }
            if (paragraph.timingQuality == TranscriptRevisionTimingQualityValue.EXACT) {
                require(start != null && end != null)
            }
        }
    }

    private fun newId(): String = idFactory().also { require(it.isNotBlank()) }
}
