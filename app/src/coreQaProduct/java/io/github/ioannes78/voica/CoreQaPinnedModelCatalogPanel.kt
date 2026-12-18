package io.github.ioannes78.voica

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** R7 compile-only foreground candidate; never offers an activation or execution action. */
@Composable
internal fun CoreQaPinnedModelCatalogPanel(
    importState: CoreQaModelImportState,
    hasSelection: Boolean,
    foreground: Boolean,
    onChoose: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onRefresh: () -> Unit,
    onDiscard: () -> Unit,
) {
    var discardConfirm by remember { mutableStateOf(false) }
    val phase = importState.phase
    val canDiscard = foreground && phase in setOf(
        CoreQaModelImportPhase.QUARANTINED, CoreQaModelImportPhase.UNTRUSTED,
    )
    if (discardConfirm && canDiscard) {
        AlertDialog(
            onDismissRequest = { discardConfirm = false },
            title = { Text("清除隔离暂存文件？") },
            text = { Text("仅清除本应用的隔离文件，不删除原始文档。") },
            confirmButton = {
                TextButton(onClick = { discardConfirm = false; onDiscard() }) { Text("确认清除") }
            },
            dismissButton = {
                TextButton(onClick = { discardConfirm = false }) { Text("取消") }
            },
        )
    }
    val applicationContext = LocalContext.current.applicationContext
    val result by produceState<Result<CoreQaPinnedGemmaMetadata>?>(null, applicationContext) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                CoreQaPinnedModelCatalog.read(
                    applicationContext.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME),
                )
            }
        }
    }
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        Text("固定离线模型目录", style = MaterialTheme.typography.titleMedium)
        val loaded = result
        when {
            loaded == null -> Text("正在核验内置清单…")
            loaded.isFailure -> Text(
                "内置清单缺失或校验失败。模型不可用；不会联网补取。",
                color = MaterialTheme.colorScheme.error,
            )
            else -> {
                val gemma = requireNotNull(loaded.getOrNull())
                Text("Gemma 4 E2B IT", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 12.dp))
                Text("清单身份已核验（仅元数据）", color = MaterialTheme.colorScheme.primary)
                Text("模型 ID：${gemma.modelId}", modifier = Modifier.padding(top = 8.dp))
                Text("固定版本：${gemma.revision}")
                Text("LiteRT-LM：${gemma.runtimeVersion} · arm64-v8a")
                Text("权重文件：${gemma.fileName}")
                Text("预期大小：${gemma.bytes} 字节")
                Text("权重 SHA-256：${gemma.sha256}")
                Text("未检查或安装权重；不能据此判定模型已就绪。",
                    modifier = Modifier.padding(top = 8.dp))
            }
        }
        Text("隔离暂存", style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp))
        val status = when (phase) {
            CoreQaModelImportPhase.UNKNOWN -> "隔离状态未知"
            CoreQaModelImportPhase.INSPECTING -> "正在检查隔离状态…"
            CoreQaModelImportPhase.EMPTY -> "隔离区为空"
            CoreQaModelImportPhase.COPYING -> if (importState.total > 0L) {
                val percent = (100.0 * importState.copied / importState.total).toInt().coerceIn(0, 100)
                "正在复制（$percent% · ${importState.copied} / ${importState.total} 字节）"
            } else "正在核验来源及空间…"
            CoreQaModelImportPhase.VERIFYING -> "正在校验摘要、落盘及回读…"
            CoreQaModelImportPhase.CANCELLING -> "正在取消并等待清理…"
            CoreQaModelImportPhase.QUARANTINED -> "本次暂存完整性校验通过（未安装）"
            CoreQaModelImportPhase.UNTRUSTED -> "存在未受信任的隔离文件"
            CoreQaModelImportPhase.UNSAFE -> "隔离状态不安全或无法确认"
            CoreQaModelImportPhase.DISCARDING -> "正在清除隔离文件…"
        }
        Text(status, modifier = Modifier.padding(vertical = 8.dp))
        importState.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (phase == CoreQaModelImportPhase.EMPTY && loaded?.isSuccess == true) {
            Button(onClick = onChoose, enabled = foreground) {
                Text(if (hasSelection) "重新选择本地文件" else "选择本地模型文件")
            }
            if (hasSelection) {
                Text("已选择文档。仅在确认后读取并校验，不会安装或启用。")
                Button(onClick = onConfirm, enabled = foreground) { Text("确认隔离暂存") }
            }
        }
        if (phase in setOf(CoreQaModelImportPhase.COPYING, CoreQaModelImportPhase.VERIFYING,
                CoreQaModelImportPhase.CANCELLING)) {
            Button(onClick = onCancel, enabled = foreground && phase != CoreQaModelImportPhase.CANCELLING) {
                Text("取消暂存")
            }
        }
        if (canDiscard) Button(onClick = { discardConfirm = true }) { Text("清除隔离文件") }
        if (!importState.busy) TextButton(onClick = onRefresh, enabled = foreground) {
            Text("重新检查隔离状态")
        }
        Text("隔离暂存不等于安装。下载、安装、启用及推理仍未开放。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 12.dp))
    }
}
