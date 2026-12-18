package io.github.ioannes78.voica

import android.app.Application
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.ioannes78.voica.audio.PlaybackSnapshot
import io.github.ioannes78.voica.audio.PlaybackState
import io.github.ioannes78.voica.database.RecordingLibraryRepository
import io.github.ioannes78.voica.playback.AndroidPlaybackController
import io.github.ioannes78.voica.database.VoicaDatabase
import io.github.ioannes78.voica.ui.library.RecordingLibraryRoute
import io.github.ioannes78.voica.ui.library.RecordingLibraryViewModel
import io.github.ioannes78.voica.ui.playback.PlaybackCard
import io.github.ioannes78.voica.ui.theme.VoicaTheme
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext

/** R5 uses the real Room/library stack, without creating the full product AppContainer. */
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
        sourceAllowed = { source ->
            CoreQaPolicy.allowsCanonicalSource(
                source.sourceRole, source.sourceContainer, source.sourceSizeBytes,
            )
        },
    )
    private val playbackCommands = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sourceResolver = RoomAudioSourceResolver(repository, root)
    val playback = CoreQaForegroundPlayback(
        scope = playbackCommands,
        prepareWav = { id ->
            when (canonical.generate(id)) {
                CanonicalGenerationOutcome.Ready, CanonicalGenerationOutcome.AlreadyReady -> true
                else -> false
            }
        },
        recordingActive = repository::isRecordingActive,
        createController = {
            // No ServiceBackedPlaybackController/MediaSession/service startup.
            AndroidPlaybackController(application, sourceResolver, scope, resumeAfterTransientFocusLoss = false)
        },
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
            override suspend fun stopPlaybackIfTarget(recordingId: String) {
                withContext(Dispatchers.Main.immediate) { playback.stopForDeletion(recordingId) }
            }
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
    private lateinit var library: CoreQaLibraryContainer
    private val foregroundOwner = Any()
    private var selectedId by mutableStateOf<String?>(null)
    private var catalogVisible by mutableStateOf(false)

    private fun selectRecording(id: String?) {
        library.playback.select(foregroundOwner, id)
        selectedId = id
    }

    override fun onResume() {
        super.onResume()
        library.playback.enter(foregroundOwner, selectedId)
    }

    override fun onPause() {
        library.playback.leave(foregroundOwner)
        super.onPause()
    }

    override fun onDestroy() {
        library.playback.leave(foregroundOwner)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("selectedRecordingId", selectedId)
        outState.putBoolean("catalogVisible", catalogVisible)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        check(CoreQaPolicy.isCoreQa(packageName))
        library = (application as CoreQaLibraryApplication).library
        catalogVisible = savedInstanceState?.getBoolean("catalogVisible") == true
        selectedId = if (catalogVisible) null else savedInstanceState?.getString("selectedRecordingId")
        setContent {
            VoicaTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val vm: RecordingLibraryViewModel = viewModel(factory = library.factory)
                    val recordings by library.repository.recordings.collectAsState(initial = emptyList())
                    val snapshot by library.playback.snapshot.collectAsState()
                    val selected = recordings.firstOrNull { it.id == selectedId }
                    BackHandler(enabled = selectedId != null || catalogVisible) {
                        if (catalogVisible) catalogVisible = false else selectRecording(null)
                    }
                    val contentModifier = Modifier.fillMaxSize().padding(top = 12.dp)
                    Column(modifier = if (selectedId != null || catalogVisible) {
                        contentModifier.verticalScroll(rememberScrollState())
                    } else contentModifier) {
                        Text("闻知 CoreQA · 本地录音库", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 16.dp))
                        Text("R5 · 本地 WAV、前台播放与只读模型目录",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        if (catalogVisible) {
                            Button(onClick = { catalogVisible = false }, modifier = Modifier.padding(16.dp)) {
                                Text("返回录音库")
                            }
                            CoreQaPinnedModelCatalogPanel()
                        } else if (selectedId != null) {
                            Button(onClick = { selectRecording(null) }, modifier = Modifier.padding(16.dp)) {
                                Text("返回录音库")
                            }
                            Text(selected?.displayName ?: "录音已不存在", modifier = Modifier.padding(16.dp))
                            selected?.let {
                                Text("原始文件：" + it.originalFilename, modifier = Modifier.padding(horizontal = 16.dp))
                                Text("时长（ms）：" + (it.mediaDurationMs?.toString() ?: "未知"),
                                    modifier = Modifier.padding(horizontal = 16.dp))
                                val id = it.id
                                val player = library.playback
                                val visible = snapshot.takeIf { state -> state.recordingId == id }
                                    ?: PlaybackSnapshot()
                                if (snapshot.state == PlaybackState.ERROR && snapshot.recordingId == null) {
                                    Text("播放器未能安全释放，请退出应用后重新启动。",
                                        modifier = Modifier.padding(16.dp))
                                } else if (visible.state == PlaybackState.IDLE) {
                                    Button(onClick = { player.play(foregroundOwner, id) },
                                        modifier = Modifier.padding(16.dp)) { Text("播放录音") }
                                } else {
                                    PlaybackCard(
                                        snapshot = visible, recordingName = it.displayName,
                                        onPlay = { player.play(foregroundOwner, id) },
                                        onPause = { player.pause(foregroundOwner, id) },
                                        onSeek = { sample -> player.seek(foregroundOwner, id, sample) },
                                        onSpeed = { speed -> player.speed(foregroundOwner, id, speed) },
                                        onRetry = { player.play(foregroundOwner, id) },
                                    )
                                    Button(onClick = { player.stop(foregroundOwner, id) },
                                        modifier = Modifier.padding(16.dp)) { Text("停止并释放") }
                                }
                            }
                        } else {
                            Button(onClick = {
                                selectRecording(null)
                                catalogVisible = true
                            }, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text("离线模型目录")
                            }
                            RecordingLibraryRoute(
                                padding = PaddingValues(0.dp), viewModel = vm,
                                onOpenRecording = { selectRecording(it) },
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
