package io.github.ioannes78.voica

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.ioannes78.voica.database.RecordingCurrentContentSnapshot
import io.github.ioannes78.voica.database.RecordingContentEdit
import io.github.ioannes78.voica.database.RecordingContentEditKind
import io.github.ioannes78.voica.database.editableSummaryDocument
import io.github.ioannes78.voica.database.RecordingContentHistory
import io.github.ioannes78.voica.database.RecordingContentVersionKind
import io.github.ioannes78.voica.database.RecordingContentVersionRow
import io.github.ioannes78.voica.database.Stage12CContentRepository
import io.github.ioannes78.voica.database.TranscriptRevisionTimingQualityValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Product content surface using the same Room selection and revision contracts.
 * Explicit completed-version selection only; no inference, restore or task mutations. */
@Composable
internal fun CoreQaRecordingContentPanel(
    recordingId: String,
    foreground: Boolean,
    repository: Stage12CContentRepository,
    evidenceSeekAvailable: Boolean,
    onSeekEvidence: (String, String) -> Unit,
    onSeekTranscript: (String, String) -> Unit,
    onAdopt: suspend (RecordingContentHistory, RecordingContentVersionKind, String) -> Boolean,
    onDeleteHistory: suspend (RecordingContentHistory, RecordingContentVersionKind, String) -> Boolean,
    onEdit: suspend (RecordingCurrentContentSnapshot, RecordingContentEdit) -> Boolean,
    onExport: suspend (RecordingCurrentContentSnapshot, RecordingContentVersionKind) -> Boolean,
) {
    // Dispose all loaded text when the foreground recording changes or the activity pauses.
    if (!foreground) return
    key(recordingId) {
        var opened by remember { mutableStateOf(false) }
        var refresh by remember { mutableStateOf(0) }
        Column(modifier = Modifier.padding(16.dp)) {
            Text("转写与总结", style = MaterialTheme.typography.titleMedium)
            Text(CoreQaPolicy.EXECUTION_DENIED, style = MaterialTheme.typography.bodySmall)
            Text("查看并管理已有完成结果，不会启动模型。", style = MaterialTheme.typography.bodySmall)
            if (!opened) {
                Button(onClick = { opened = true }) { Text("查看已有内容") }
            } else {
                TextButton(onClick = { opened = false }) { Text("收起") }
                TextButton(onClick = { refresh++ }) { Text("刷新内容") }
                key(refresh) {
                    val result by produceState<Result<RecordingCurrentContentSnapshot?>?>(null, recordingId) {
                        value = withContext(Dispatchers.IO) {
                            try {
                                Result.success(repository.loadRecordingCurrentContent(recordingId))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                Result.failure(IllegalStateException("读取内容失败"))
                            }
                        }
                    }
                    val loaded = result
                    when {
                        loaded == null -> Text("正在读取本地内容…")
                        loaded.isFailure -> Text("读取内容失败，请刷新。", color = MaterialTheme.colorScheme.error)
                        loaded.getOrNull()?.recordingId != recordingId -> Text("录音不存在或不可用。")
                        else -> {
                            CurrentContent(requireNotNull(loaded.getOrNull()), evidenceSeekAvailable, onSeekEvidence, onSeekTranscript,
                                onEdit, onExport, onChanged = { refresh++ })
                            RecordingVersionHistory(recordingId, repository, onAdopt, onDeleteHistory, onChanged = { refresh++ })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentContent(content: RecordingCurrentContentSnapshot, evidenceSeekAvailable: Boolean,
    onSeekEvidence: (String, String) -> Unit, onSeekTranscript: (String, String) -> Unit,
    onEdit: suspend (RecordingCurrentContentSnapshot, RecordingContentEdit) -> Boolean,
    onExport: suspend (RecordingCurrentContentSnapshot, RecordingContentVersionKind) -> Boolean,
    onChanged: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var edit by remember(content) { mutableStateOf<RecordingContentEdit?>(null) }
    var export by remember(content) { mutableStateOf<RecordingContentVersionKind?>(null) }
    var busy by remember(content) { mutableStateOf(false) }
    var feedback by remember(content) { mutableStateOf<String?>(null) }
    feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    Text("当前转写", style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 12.dp))
    val transcription = content.transcription
    if (transcription == null) {
        Text("暂无已完成的转写。")
    } else {
        Text(if (transcription.revisionId == null) "模型原稿" else "当前人工修订",
            style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = !busy && content.paragraphs.isNotEmpty(), onClick = { export = RecordingContentVersionKind.TRANSCRIPTION }) {
            Text("导出当前转写")
        }
        var visibleCount by remember(transcription) { mutableStateOf(30) }
        content.paragraphs.take(visibleCount).forEach { paragraph ->
            val start = paragraph.anchorStartSampleIndex
            // Only the known canonical 16 kHz profile has this timestamp conversion.
            if (start != null && start >= 0L && content.canonicalProfileId == "CANONICAL_PCM16_16000_MONO_WAV_V1") {
                val seconds = start / 16_000L
                val time = "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
                if (transcription.revisionId == null && paragraph.timingQuality == TranscriptRevisionTimingQualityValue.EXACT && evidenceSeekAvailable) {
                    TextButton(onClick = { onSeekTranscript(transcription.transcriptionId, paragraph.stableId) }) { Text(time) }
                } else {
                    Text(if (paragraph.timingQuality == TranscriptRevisionTimingQualityValue.EXACT) time else "约 $time",
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(paragraph.text, modifier = Modifier.padding(bottom = 8.dp))
            TextButton(enabled = !busy && paragraph.text.length <= 16_384, onClick = {
                edit = RecordingContentEdit(RecordingContentEditKind.TRANSCRIPT_PARAGRAPH, paragraph.stableId, paragraph.text)
            }) { Text("编辑段落") }
        }
        if (content.paragraphs.isEmpty()) Text("该转写没有可显示的文本。")
        if (visibleCount < content.paragraphs.size) {
            TextButton(onClick = { visibleCount += 30 }) {
                Text("继续阅读（已显示 ${visibleCount.coerceAtMost(content.paragraphs.size)}/${content.paragraphs.size} 段）")
            }
        }
    }
    Text("当前总结", style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 16.dp))
    val summary = content.summary
    if (summary == null) {
        Text("暂无已完成的总结。")
    } else {
        Text(if (summary.revisionId == null) "原始结果" else "当前人工修订",
            style = MaterialTheme.typography.bodySmall)
        if (content.summarySourceTranscriptionId != content.transcription?.transcriptionId) {
            Text("该总结来自其他转写版本，不代表当前转写。", style = MaterialTheme.typography.bodySmall)
        }
        val document = remember(content) { content.editableSummaryDocument() }
        TextButton(enabled = !busy && (document != null || (summary.revisionId == null && !content.summaryDisplayText.isNullOrBlank())),
            onClick = { export = RecordingContentVersionKind.SUMMARY }) { Text("导出当前总结") }
        if (document != null) {
                Text(document.title, style = MaterialTheme.typography.titleSmall)
                TextButton(enabled = !busy && document.title.length <= 16_384, onClick = {
                    edit = RecordingContentEdit(RecordingContentEditKind.SUMMARY_TITLE, null, document.title)
                }) { Text("编辑标题") }
                Text(document.overview)
                TextButton(enabled = !busy && document.overview.length <= 16_384, onClick = {
                    edit = RecordingContentEdit(RecordingContentEditKind.SUMMARY_OVERVIEW, null, document.overview)
                }) { Text("编辑概述") }
                document.sections.forEach { section ->
                    Text(section.label, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp))
                    section.items.forEach { item ->
                        Text("• ${item.text}")
                        TextButton(enabled = !busy && item.text.length <= 16_384, onClick = {
                            edit = RecordingContentEdit(RecordingContentEditKind.SUMMARY_ITEM, item.id, item.text)
                        }) { Text("编辑条目") }
                    }
                }
        } else if (summary.revisionId != null) {
            Text("当前修订无法读取，不会替换为原始结果。", color = MaterialTheme.colorScheme.error)
        } else {
            Text(content.summaryDisplayText?.takeIf { it.isNotBlank() } ?: "该总结没有可显示的内容。")
        }
        Text("原始总结证据（${content.summaryEvidence.size} 条）", style = MaterialTheme.typography.titleSmall)
        var evidenceCount by remember(summary) { mutableStateOf(20) }
        content.summaryEvidence.take(evidenceCount).forEach { evidence ->
            val coordinate = evidence.startSampleIndex.takeIf { it >= 0L }?.let {
                val seconds = it / 16_000L
                "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60)
            }
            Text(evidence.sourceRef + (coordinate?.let { " · $it（待复核）" } ?: ""),
                style = MaterialTheme.typography.bodySmall)
            if (evidence.sourceKind == "TRANSCRIPT_SEGMENT") {
                TextButton(enabled = evidenceSeekAvailable, onClick = { onSeekEvidence(summary.summaryId, evidence.id) }) {
                    Text("定位原录音")
                }
            } else {
                Text("说话人片段暂不支持精确定位", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!evidenceSeekAvailable && content.summaryEvidence.isNotEmpty()) {
            Text("请先播放并加载本录音，然后选择证据。", style = MaterialTheme.typography.bodySmall)
        }
        if (evidenceCount < content.summaryEvidence.size) {
            TextButton(onClick = { evidenceCount += 20 }) { Text("更多证据") }
        }
        Text("只定位原始证据；不代表人工修订内容的全部证据。", style = MaterialTheme.typography.bodySmall)
    }
    edit?.let { request ->
        var draft by remember(request) { mutableStateOf(request.text) }
        AlertDialog(
            onDismissRequest = { edit = null },
            title = { Text("人工修订") },
            text = {
                Column {
                    Text("保存为新修订，不改动模型原稿或原始证据。")
                    OutlinedTextField(value = draft, onValueChange = { if (it.length <= 16_384) draft = it },
                        label = { Text("修订内容") }, minLines = 3, maxLines = 8)
                }
            },
            dismissButton = { TextButton(onClick = { edit = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !busy && draft.isNotBlank() && draft.trim() != request.text.trim(), onClick = {
                    edit = null
                    busy = true
                    scope.launch {
                        try {
                            if (onEdit(content, request.copy(text = draft))) onChanged()
                            else feedback = "修订未保存，当前内容可能已变化，请刷新。"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { feedback = "修订未保存，请刷新后重试。" }
                        finally { busy = false }
                    }
                }) { Text("保存修订") }
            },
        )
    }
    export?.let { kind ->
        AlertDialog(
            onDismissRequest = { export = null },
            title = { Text("导出当前文本？") },
            text = { Text("保存 TXT 到 Downloads/WENZHI-CoreQA。该目录不是应用私有存储，请确认允许在本机共享存储中保留文字。") },
            dismissButton = { TextButton(onClick = { export = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    export = null
                    busy = true
                    scope.launch {
                        try {
                            feedback = if (onExport(content, kind)) "已导出到 WENZHI-CoreQA。"
                            else "未能确认导出成功，请刷新后核对。"
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { feedback = "未能确认导出成功，请核对目录。" }
                        finally { busy = false }
                    }
                }) { Text("确认导出") }
            },
        )
    }
}

@Composable
private fun RecordingVersionHistory(
    recordingId: String,
    repository: Stage12CContentRepository,
    onAdopt: suspend (RecordingContentHistory, RecordingContentVersionKind, String) -> Boolean,
    onDeleteHistory: suspend (RecordingContentHistory, RecordingContentVersionKind, String) -> Boolean,
    onChanged: () -> Unit,
) {
    var opened by remember { mutableStateOf(false) }
    var transcriptOffset by remember { mutableStateOf(0) }
    var summaryOffset by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    TextButton(enabled = !busy, onClick = { opened = !opened }) {
        Text(if (opened) "收起历史版本" else "历史版本")
    }
    if (!opened) return
    val result by produceState<Result<RecordingContentHistory?>?>(null, recordingId, transcriptOffset, summaryOffset) {
        value = null
        value = withContext(Dispatchers.IO) {
            try {
                Result.success(repository.loadRecordingContentHistory(recordingId, transcriptOffset, summaryOffset))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result.failure(IllegalStateException("读取版本失败"))
            }
        }
    }
    val loaded = result
    val history = loaded?.getOrNull()
    if (loaded == null) {
        Text("正在读取历史版本…")
        return
    }
    if (history != null && (history.transcriptOffset != transcriptOffset || history.summaryOffset != summaryOffset)) {
        Text("正在读取历史版本…")
        return
    }
    if (history == null || history.recordingId != recordingId) {
        Text("无法读取历史版本，请刷新。", color = MaterialTheme.colorScheme.error)
        return
    }
    var pending by remember(history) { mutableStateOf<Pair<RecordingContentVersionKind, RecordingContentVersionRow>?>(null) }
    var pendingDelete by remember(history) { mutableStateOf<Pair<RecordingContentVersionKind, RecordingContentVersionRow>?>(null) }
    if (failed) Text("操作未确认成功。当前版本、被总结引用的转写、已变化的历史页或不再可用的录音不能删除；请刷新后核对。", color = MaterialTheme.colorScheme.error)
    Text("已完成的转写版本", style = MaterialTheme.typography.titleSmall)
    if (history.transcriptions.isEmpty()) Text("暂无已完成版本")
    history.transcriptions.forEach { row ->
        HistoryVersionRow(row, row.id == history.currentTranscription?.transcriptionId, !busy && !failed && pending == null && pendingDelete == null,
            onSelect = { pending = RecordingContentVersionKind.TRANSCRIPTION to row },
            onDelete = { pendingDelete = RecordingContentVersionKind.TRANSCRIPTION to row })
    }
    if (transcriptOffset > 0) TextButton(enabled = !busy, onClick = { transcriptOffset -= 25 }) { Text("上一页转写") }
    if (history.hasMoreTranscriptions) TextButton(enabled = !busy && transcriptOffset <= Int.MAX_VALUE - 25,
        onClick = { transcriptOffset += 25 }) { Text("下一页转写") }

    Text("已完成的总结版本", style = MaterialTheme.typography.titleSmall)
    if (history.summaries.isEmpty()) Text("暂无已完成版本")
    history.summaries.forEach { row ->
        HistoryVersionRow(row, row.id == history.currentSummary?.summaryId, !busy && !failed && pending == null && pendingDelete == null,
            onSelect = { pending = RecordingContentVersionKind.SUMMARY to row },
            onDelete = { pendingDelete = RecordingContentVersionKind.SUMMARY to row })
    }
    if (summaryOffset > 0) TextButton(enabled = !busy, onClick = { summaryOffset -= 25 }) { Text("上一页总结") }
    if (history.hasMoreSummaries) TextButton(enabled = !busy && summaryOffset <= Int.MAX_VALUE - 25,
        onClick = { summaryOffset += 25 }) { Text("下一页总结") }

    pendingDelete?.let { (kind, row) ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("永久删除此历史版本？") },
            text = { Text("将删除该非当前版本及其修订，保留录音和当前版本。已被总结引用的转写不会删除。删除后无法恢复。") },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    pendingDelete = null
                    if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                if (onDeleteHistory(history, kind, row.id)) onChanged() else failed = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    pending?.let { (kind, row) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("切换当前版本？") },
            text = { Text("保留历史版本，只更改当前显示内容及原有搜索索引。不会重新转写或生成总结。") },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    pending = null
                    if (!busy) {
                        busy = true
                        scope.launch {
                            try {
                                val changed = onAdopt(history, kind, row.id)
                                if (changed) onChanged() else failed = true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                }) { Text("设为当前") }
            },
        )
    }
}

@Composable
private fun HistoryVersionRow(row: RecordingContentVersionRow, current: Boolean, enabled: Boolean,
    onSelect: () -> Unit, onDelete: () -> Unit) {
    val date = remember(row.createdAtMs) {
        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(row.createdAtMs))
    }
    Text(row.label + " · " + date, style = MaterialTheme.typography.bodySmall)
    if (current) Text("当前版本", style = MaterialTheme.typography.labelSmall)
    else {
        TextButton(enabled = enabled, onClick = onSelect) { Text("设为当前") }
        TextButton(enabled = enabled, onClick = onDelete) { Text("删除历史版本") }
    }
}
