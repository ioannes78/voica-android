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
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelSourceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** R7 compile-only foreground candidate; never offers an activation or execution action. */
@Composable
internal fun CoreQaPinnedModelCatalogPanel(
    importState: CoreQaModelImportState,
    hasSelection: Boolean,
    selectedSpeechModelId: String?,
    speechImportAllowed: Boolean,
    onChooseSpeech: (String) -> Unit,
    onConfirmSpeech: (String) -> Unit,
    onReviewSpeech: (String) -> Unit,
    onInstallSpeech: (String) -> Unit,
    foreground: Boolean,
    onChoose: () -> Unit,
    onConfirm: () -> Unit,
    gemmaImportAllowed: Boolean,
    gemmaDiscardAllowed: Boolean,
    installationAllowed: Boolean,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onRefresh: () -> Unit,
    onDiscard: () -> Unit,
) {
    var discardConfirm by remember { mutableStateOf(false) }
    var installConfirm by remember { mutableStateOf(false) }
    var speechInstallConfirm by remember { mutableStateOf<String?>(null) }
    val phase = importState.phase
    val canDiscard = foreground && gemmaDiscardAllowed && importState.speechModelId == null && phase in setOf(
        CoreQaModelImportPhase.QUARANTINED, CoreQaModelImportPhase.UNTRUSTED,
    )
    val canInstall = foreground && importState.speechModelId == null && installationAllowed && phase in setOf(
        CoreQaModelImportPhase.QUARANTINED, CoreQaModelImportPhase.UNTRUSTED,
    )
    val speechTarget = speechInstallConfirm
    if (speechTarget != null && foreground && installationAllowed &&
        phase == CoreQaModelImportPhase.SPEECH_VERIFIED && importState.speechModelId == speechTarget) {
        AlertDialog(
            onDismissRequest = { speechInstallConfirm = null },
            title = { Text("安装未确认的语音模型？") },
            text = { Text("重新校验原始包并保留源；不会确认、启用或启动推理。") },
            confirmButton = { TextButton(onClick = { speechInstallConfirm = null; onInstallSpeech(speechTarget) }) { Text("确认安装") } },
            dismissButton = { TextButton(onClick = { speechInstallConfirm = null }) { Text("取消") } },
        )
    }
    if (installConfirm && canInstall) {
        AlertDialog(
            onDismissRequest = { installConfirm = false },
            title = { Text("安装未确认的 Gemma 模型？") },
            text = { Text("重新校验原始暂存文件，保留源；安装后不会启用、验证运行时或启动推理。") },
            confirmButton = {
                TextButton(onClick = { installConfirm = false; onInstall() }) { Text("确认安装") }
            },
            dismissButton = { TextButton(onClick = { installConfirm = false }) { Text("取消") } },
        )
    }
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
    val result by produceState<Result<CoreQaProductModelInventory>?>(null, applicationContext) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                CoreQaPinnedModelCatalog.readProductInventory(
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
                val gemma = requireNotNull(loaded.getOrNull()).gemma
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
        Text(importState.speechModelId?.let { "语音模型：$it" } ?: "Gemma 隔离暂存", style = MaterialTheme.typography.titleMedium,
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
            CoreQaModelImportPhase.INSTALLING -> "正在重新校验并安装（不启用）…"
            CoreQaModelImportPhase.INSTALLED_UNCONFIRMED -> "已安装但未确认、未启用"
            CoreQaModelImportPhase.INSTALL_REVIEW_REQUIRED -> "安装状态待复核；保留源和日志"
            CoreQaModelImportPhase.SPEECH_IMPORTING -> "正在隔离并校验语音模型包…"
            CoreQaModelImportPhase.SPEECH_REVIEWING -> "正在重新校验语音模型包…"
            CoreQaModelImportPhase.SPEECH_VERIFIED -> "语音模型包已校验，未安装"
            CoreQaModelImportPhase.SPEECH_INSTALLING -> "正在安装未确认语音模型…"
            CoreQaModelImportPhase.SPEECH_REVIEW_REQUIRED -> "语音模型状态待复核；保留源和日志"
        }
        Text(status, modifier = Modifier.padding(vertical = 8.dp))
        importState.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (gemmaImportAllowed && phase == CoreQaModelImportPhase.EMPTY && loaded?.isSuccess == true) {
            Button(onClick = onChoose, enabled = foreground) {
                Text(if (hasSelection) "重新选择 Gemma 文件" else "选择本地 Gemma 文件")
            }
            if (hasSelection) {
                Text("已选择文档。仅在确认后读取并校验，不会安装或启用。")
                Button(onClick = onConfirm, enabled = foreground) { Text("确认隔离暂存") }
            }
        }
        if (!gemmaImportAllowed) Text("Gemma 实际文件读取与隔离暂存尚未授权。", style = MaterialTheme.typography.bodySmall)
        if (phase in setOf(CoreQaModelImportPhase.COPYING, CoreQaModelImportPhase.VERIFYING,
                CoreQaModelImportPhase.CANCELLING, CoreQaModelImportPhase.INSTALLING,
                CoreQaModelImportPhase.SPEECH_IMPORTING, CoreQaModelImportPhase.SPEECH_REVIEWING, CoreQaModelImportPhase.SPEECH_INSTALLING)) {
            Button(onClick = onCancel, enabled = foreground && phase != CoreQaModelImportPhase.CANCELLING) {
                Text("取消操作")
            }
        }
        if (canInstall && loaded?.isSuccess == true) Button(onClick = { installConfirm = true }) { Text("安装未确认模型") }
        if (canDiscard) Button(onClick = { discardConfirm = true }) { Text("清除隔离文件") }
        if (!importState.busy) TextButton(onClick = onRefresh, enabled = foreground) {
            Text("重新检查隔离状态")
        }
        Text("隔离暂存不等于安装。下载、安装、启用及推理仍未开放。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 12.dp))
        loaded?.getOrNull()?.let { inventory ->
            Text("语音处理模型", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 12.dp))
            Text("生产模型目录（仅核验元数据），共 ${inventory.speechModels.size} 项。语音模型导入、安装和转写尚未开放。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp))
            inventory.speechModels.forEach { model ->
                Text(model.displayName, style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp))
                Text("${speechKindLabel(model.kind)} · ${model.version} / R${model.revision}")
                val runtime = buildString {
                    append(model.runtimeId)
                    model.runtimeVersionMin?.let { append(" · 最低 "); append(it) }
                    model.runtimeVersionMax?.let { append(" / 最高 "); append(it) }
                }
                Text(runtime, style = MaterialTheme.typography.bodySmall)
                Text("${model.installedSizeBytes} 字节 · ${model.fileCount} 个清单文件",
                    style = MaterialTheme.typography.bodySmall)
                Text(if (model.sourceType == ModelSourceType.BUILTIN ||
                    model.sourceType == ModelSourceType.BUILTIN_WITH_OVERRIDE) {
                    "内置来源声明；实际文件与运行状态未验证"
                } else "外部来源声明；未验证权重或安装状态",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
                if (foreground && !importState.busy && model.sourceType in setOf(ModelSourceType.MANAGED_DOWNLOAD, ModelSourceType.BUILTIN_WITH_OVERRIDE)) {
                    if (speechImportAllowed) {
                        Button(onClick = { onChooseSpeech(model.modelId) }) { Text("选择本地模型包") }
                        if (selectedSpeechModelId == model.modelId) Button(onClick = { onConfirmSpeech(model.modelId) }) { Text("确认隔离暂存") }
                        TextButton(onClick = { onReviewSpeech(model.modelId) }) { Text("重新校验模型包") }
                    }
                    if (installationAllowed && importState.speechModelId == model.modelId && phase == CoreQaModelImportPhase.SPEECH_VERIFIED) {
                        Button(onClick = { speechInstallConfirm = model.modelId }) { Text("安装未确认模型") }
                    }
                }
            }
        }
    }
}

private fun speechKindLabel(kind: ModelKind): String = when (kind) {
    ModelKind.ASR_STREAMING -> "流式语音识别"
    ModelKind.ASR_SECOND_PASS -> "离线语音识别"
    ModelKind.ASR_LARGE -> "高质量离线识别"
    ModelKind.VAD -> "语音活动检测"
    ModelKind.PUNCTUATION -> "标点恢复"
    ModelKind.SPEAKER -> "说话人分离"
    ModelKind.LOCAL_LLM -> "本地语言模型"
}
