package io.github.ioannes78.voica

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Entered only by an explicit navigation action. Metadata only, no model file inspection. */
@Composable
internal fun CoreQaPinnedModelCatalogPanel() {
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
        Text("下载、导入权重、安装、启用及推理均未开放。",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 12.dp))
    }
}
