package io.github.ioannes78.voica

import android.app.Application
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.ioannes78.voica.database.RecordingLibraryRepository
import io.github.ioannes78.voica.database.VoicaDatabase
import io.github.ioannes78.voica.ui.library.RecordingLibraryRoute
import io.github.ioannes78.voica.ui.library.RecordingLibraryViewModel
import io.github.ioannes78.voica.ui.theme.VoicaTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** R3 uses the real Room/library stack, without creating the full product AppContainer. */
class CoreQaLibraryApplication : Application() {
    internal val library by lazy {
        check(CoreQaPolicy.isCoreQa(packageName))
        CoreQaLibraryContainer(this)
    }
}

internal class CoreQaLibraryContainer(application: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val root = File(application.noBackupFilesDir, "recordings")
    private val database = VoicaDatabase.create(application)
    val repository = RecordingLibraryRepository(database = database, recordingsRoot = root)
    private val canonical = CanonicalAudioCoordinator(
        repository = repository, recordingsRoot = root, applicationScope = scope,
    )
    // No onImported automatic conversion, no startup recovery, no model/ASR/BLE owner.
    private val importer = LocalAudioImportCoordinator(
        context = application, repository = repository, recordingsRoot = root,
    )
    private val exporter = LocalAudioExportCoordinator(
        context = application, repository = repository, recordingsRoot = root,
        canonicalAudioCoordinator = canonical,
    )
    private val deletion = LocalRecordingDeleteCoordinator(
        repository = repository,
        hooks = object : RecordingDeletionHooks {
            override suspend fun stopPlaybackIfTarget(recordingId: String) = Unit
            override suspend fun cancelCanonicalAndAwait(recordingId: String) {
                canonical.cancelAndAwait(recordingId)
            }
            override suspend fun cancelTranscriptionAndAwait(recordingId: String) = Unit
            override suspend fun cancelDiarizationAndAwait(recordingId: String) = Unit
        },
    )
    val factory = RecordingLibraryViewModel.Factory(repository, importer, deletion, exporter)
}

/** Compile-only library increment; no production execution or model installation entry. */
class CoreQaLibraryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(CoreQaPolicy.isCoreQa(packageName))
        val library = (application as CoreQaLibraryApplication).library
        setContent {
            VoicaTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val vm: RecordingLibraryViewModel = viewModel(factory = library.factory)
                    val recordings by library.repository.recordings.collectAsState(initial = emptyList())
                    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
                    val selected = recordings.firstOrNull { it.id == selectedId }
                    BackHandler(enabled = selectedId != null) { selectedId = null }
                    Column(modifier = Modifier.fillMaxSize().padding(top = 12.dp)) {
                        Text("闻知 CoreQA · 本地录音库", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 16.dp))
                        Text("R3 · 仅本地 PCM WAV；模型、播放、转写及总结尚未开放",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        if (selectedId != null) {
                            Button(onClick = { selectedId = null }, modifier = Modifier.padding(16.dp)) {
                                Text("返回录音库")
                            }
                            Text(selected?.displayName ?: "录音已不存在", modifier = Modifier.padding(16.dp))
                            selected?.let {
                                Text("原始文件：" + it.originalFilename, modifier = Modifier.padding(horizontal = 16.dp))
                                Text("时长（ms）：" + (it.mediaDurationMs?.toString() ?: "未知"),
                                    modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        } else {
                            RecordingLibraryRoute(
                                padding = PaddingValues(0.dp), viewModel = vm,
                                onOpenRecording = { selectedId = it },
                                onOpenUnifiedSearch = {
                                    Toast.makeText(this@CoreQaLibraryActivity, "当前仅支持本地录音名称搜索", Toast.LENGTH_SHORT).show()
                                },
                                localLibraryOnly = true,
                            )
                        }
                    }
                }
            }
        }
    }
}
