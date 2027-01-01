package io.github.ioannes78.voica

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.ioannes78.voica.database.RecordingContentSearchHit
import io.github.ioannes78.voica.database.SearchDocumentTypeValue
import io.github.ioannes78.voica.database.Stage12CContentRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Existing local lexical FTS only; no embeddings, semantic retrieval or Q&A. */
@Composable
internal fun CoreQaCurrentContentSearch(
    foreground: Boolean, repository: Stage12CContentRepository, onOpenRecording: (String) -> Unit,
) {
    if (!foreground) return
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RecordingContentSearchHit>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    Column(modifier = Modifier.padding(16.dp)) {
        OutlinedTextField(
            value = query, onValueChange = { if (!busy && it.length <= 100) { query = it; results = null; failed = false } },
            label = { Text("搜索录音、转写与总结") }, singleLine = true, enabled = !busy,
        )
        Button(enabled = !busy && query.isNotBlank(), onClick = {
            val term = query
            busy = true
            failed = false
            results = null
            scope.launch {
                try {
                    results = withContext(Dispatchers.IO) { repository.searchRecordingCurrentContent(term) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failed = true }
                finally { busy = false }
            }
        }) { Text(if (busy) "搜索中…" else "本地搜索") }
        if (failed) Text("本地索引读取失败，请重试。", color = MaterialTheme.colorScheme.error)
        results?.let { rows ->
            Text(if (rows.isEmpty()) "未匹配到当前内容。" else "匹配结果（最多显示 50 条）",
                style = MaterialTheme.typography.titleSmall)
            rows.forEach { row ->
                val label = when (row.kind) {
                    SearchDocumentTypeValue.RECORDING -> "录音"
                    SearchDocumentTypeValue.TRANSCRIPT_UNIT -> "转写"
                    else -> "总结"
                }
                Text(label + " · " + row.title, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp))
                Text(row.snippet)
                TextButton(onClick = { onOpenRecording(row.recordingId) }) { Text("查看所属录音") }
            }
        }
    }
}
