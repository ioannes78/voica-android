package io.github.ioannes78.voica

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.ioannes78.voica.ai.AiSummaryRevisionCodec
import io.github.ioannes78.voica.database.RecordingCurrentContentSnapshot
import io.github.ioannes78.voica.database.Stage12CContentRepository
import io.github.ioannes78.voica.database.TranscriptRevisionTimingQualityValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Read-only product content surface using the same Room selection and revision contracts.
 * No inference, restore, adoption, retries, or task mutations. */
@Composable
internal fun CoreQaRecordingContentPanel(
    recordingId: String,
    foreground: Boolean,
    repository: Stage12CContentRepository,
    evidenceSeekAvailable: Boolean,
    onSeekEvidence: (String, String) -> Unit,
    onSeekTranscript: (String, String) -> Unit,
) {
    // Dispose all loaded text when the foreground recording changes or the activity pauses.
    if (!foreground) return
    key(recordingId) {
        var opened by remember { mutableStateOf(false) }
        var refresh by remember { mutableStateOf(0) }
        Column(modifier = Modifier.padding(16.dp)) {
            Text("转写与总结", style = MaterialTheme.typography.titleMedium)
            Text(CoreQaPolicy.EXECUTION_DENIED, style = MaterialTheme.typography.bodySmall)
            Text("仅查看已有完成结果，不会启动模型。", style = MaterialTheme.typography.bodySmall)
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
                        else -> CurrentContent(requireNotNull(loaded.getOrNull()), evidenceSeekAvailable, onSeekEvidence, onSeekTranscript)
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentContent(content: RecordingCurrentContentSnapshot, evidenceSeekAvailable: Boolean,
    onSeekEvidence: (String, String) -> Unit, onSeekTranscript: (String, String) -> Unit) {
    Text("当前转写", style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 12.dp))
    val transcription = content.transcription
    if (transcription == null) {
        Text("暂无已完成的转写。")
    } else {
        Text(if (transcription.revisionId == null) "模型原稿" else "当前人工修订",
            style = MaterialTheme.typography.bodySmall)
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
        if (summary.revisionId != null) {
            val document = remember(content.summaryRevisionPayload) {
                content.summaryRevisionPayload?.let { runCatching { AiSummaryRevisionCodec.decode(it) }.getOrNull() }
            }
            if (document == null) {
                Text("当前修订无法读取，不会替换为原始结果。", color = MaterialTheme.colorScheme.error)
            } else {
                Text(document.title, style = MaterialTheme.typography.titleSmall)
                Text(document.overview)
                document.sections.forEach { section ->
                    Text(section.label, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp))
                    section.items.forEach { item -> Text("• ${item.text}") }
                }
            }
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
}
