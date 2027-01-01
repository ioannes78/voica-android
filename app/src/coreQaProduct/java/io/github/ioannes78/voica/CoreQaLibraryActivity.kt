package io.github.ioannes78.voica

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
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
import io.github.ioannes78.voica.database.RecordingCurrentContentSnapshot
import io.github.ioannes78.voica.database.RecordingContentVersionKind
import io.github.ioannes78.voica.database.Stage12CContentRepository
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

internal class CoreQaLibraryContainer(private val application: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val root = File(application.noBackupFilesDir, "recordings")
    private val database = VoicaDatabase.create(application)
    val repository = RecordingLibraryRepository(database = database, recordingsRoot = root)
    val contentRepository = Stage12CContentRepository(database)
    private val textExporter by lazy { ContentTextExportCoordinator(application) }
    suspend fun exportCurrentContent(expected: RecordingCurrentContentSnapshot,
        kind: RecordingContentVersionKind, recordingName: String): Boolean {
        val document = withContext(Dispatchers.IO) {
            val current = contentRepository.loadRecordingCurrentContent(expected.recordingId)
            if (current == null || current != expected) null
            else currentCoreQaTextDocument(current, kind, recordingName)
        } ?: return false
        return textExporter.exportToDownloads(document, TextExportFormat.TXT).exported
    }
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
    private val modelImportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val modelImport = CoreQaForegroundModelImport(
        scope = modelImportScope,
        createBackend = { CoreQaAndroidModelImportBackend(application) },
        admitStage = { owner ->
            withContext(Dispatchers.Main.immediate) { playback.releaseForModelImport(owner) }
        },
        allowInstall = { CoreQaPolicy.allowsProductModelInstallation(application.packageName) },
        allowSpeechImport = { CoreQaPolicy.allowsProductSpeechImport(application.packageName) },
    )
    fun modelSource(uri: Uri) = CoreQaAndroidLocalModelSource(application, uri, modelImportScope)
    fun speechModelSource(uri: Uri, modelId: String) = CoreQaModelImportSource { cancellation ->
        CoreQaAndroidLocalModelSource.forPinnedSpeechModel(application, uri, modelImportScope, modelId).open(cancellation)
    }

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
    private var searchVisible by mutableStateOf(false)
    private var resumed by mutableStateOf(false)
    private var chosenUri by mutableStateOf<Uri?>(null)
    private var pendingPicker = false
    private var pendingSpeechModelId: String? = null
    private var chosenSpeechModelId by mutableStateOf<String?>(null)
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expected = pendingPicker
        val target = pendingSpeechModelId
        pendingPicker = false
        pendingSpeechModelId = null
        val uri = result.data?.data
        if (expected && catalogVisible && result.resultCode == Activity.RESULT_OK && uri != null) {
            if (CoreQaPolicy.allowsModelDocument(packageName, uri.scheme, uri.authority) &&
                (if (target == null) CoreQaPolicy.allowsProductGemmaImport(packageName) else CoreQaPolicy.allowsProductSpeechImport(packageName))) {
                chosenSpeechModelId = target
                chosenUri = uri
            } else {
                Toast.makeText(this, "仅允许受控的本地文档提供者。", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun chooseModel() {
        if (!CoreQaPolicy.allowsProductGemmaImport(packageName) || library.modelImport.state.value.phase != CoreQaModelImportPhase.EMPTY) return
        launchModelPicker(null)
    }

    private fun chooseSpeechModel(modelId: String) {
        if (!CoreQaPolicy.allowsProductSpeechImport(packageName)) return
        launchModelPicker(modelId)
    }

    private fun launchModelPicker(modelId: String?) {
        if (!resumed || !catalogVisible || pendingPicker || library.modelImport.state.value.busy ||
            !(if (modelId == null) CoreQaPolicy.allowsProductGemmaImport(packageName) else CoreQaPolicy.allowsProductSpeechImport(packageName))) return
        chosenUri = null
        chosenSpeechModelId = null
        pendingSpeechModelId = modelId
        pendingPicker = true
        try {
            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: Exception) {
            pendingPicker = false
            pendingSpeechModelId = null
            Toast.makeText(this, "无法打开本地文件选择器。", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmModel() {
        if (!resumed || !catalogVisible || chosenSpeechModelId != null || !CoreQaPolicy.allowsProductGemmaImport(packageName)) return
        val uri = chosenUri ?: return
        if (library.modelImport.stage(foregroundOwner, library.modelSource(uri)) != null) {
            chosenUri = null
        }
    }

    private fun confirmSpeechModel(modelId: String) {
        if (!resumed || !catalogVisible || chosenSpeechModelId != modelId ||
            !CoreQaPolicy.allowsProductSpeechImport(packageName)) return
        val uri = chosenUri ?: return
        if (library.modelImport.stageSpeech(foregroundOwner, modelId, library.speechModelSource(uri, modelId)) != null) {
            chosenUri = null
            chosenSpeechModelId = null
        }
    }

    private fun openCatalog() {
        if (!resumed) return
        searchVisible = false
        selectRecording(null)
        catalogVisible = true
        library.modelImport.enter(foregroundOwner)
    }

    private fun closeCatalog() {
        if (library.modelImport.state.value.busy) {
            library.modelImport.cancel(foregroundOwner)
            return
        }
        pendingPicker = false
        pendingSpeechModelId = null
        chosenSpeechModelId = null
        chosenUri = null
        library.modelImport.leave(foregroundOwner)
        catalogVisible = false
    }

    private fun selectRecording(id: String?) {
        if (id != null && (catalogVisible || library.modelImport.state.value.busy)) return
        if (id != null) searchVisible = false
        library.playback.select(foregroundOwner, id)
        selectedId = id
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (library.modelImport.state.value.busy) {
            catalogVisible = true
            selectedId = null
            searchVisible = false
        }
        library.playback.enter(foregroundOwner, selectedId)
        if (catalogVisible) library.modelImport.enter(foregroundOwner)
    }

    override fun onPause() {
        resumed = false
        chosenSpeechModelId = null
        chosenUri = null
        library.modelImport.leave(foregroundOwner)
        library.playback.leave(foregroundOwner)
        super.onPause()
    }

    override fun onDestroy() {
        library.modelImport.leave(foregroundOwner)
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
                    val importState by library.modelImport.state.collectAsState()
                    val showCatalog = catalogVisible || importState.busy
                    val selected = recordings.firstOrNull { it.id == selectedId }
                    BackHandler(enabled = selectedId != null || showCatalog || searchVisible) {
                        if (showCatalog) closeCatalog() else if (searchVisible) searchVisible = false else selectRecording(null)
                    }
                    val contentModifier = Modifier.fillMaxSize().padding(top = 12.dp)
                    Column(modifier = if (selectedId != null || showCatalog || searchVisible) {
                        contentModifier.verticalScroll(rememberScrollState())
                    } else contentModifier) {
                        Text("闻知 CoreQA · 本地录音库", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.padding(horizontal = 16.dp))
                        Text("本地 WAV · 前台播放 · 受控模型暂存",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        if (showCatalog) {
                            Button(onClick = ::closeCatalog, modifier = Modifier.padding(16.dp),
                                enabled = !importState.busy) {
                                Text("返回录音库")
                            }
                            CoreQaPinnedModelCatalogPanel(
                                importState = importState, hasSelection = chosenUri != null && chosenSpeechModelId == null,
                                selectedSpeechModelId = chosenSpeechModelId,
                                speechImportAllowed = CoreQaPolicy.allowsProductSpeechImport(packageName),
                                onChooseSpeech = { id -> if (!vm.hasPendingLocalFileOperation()) chooseSpeechModel(id) },
                                onConfirmSpeech = { id -> if (!vm.hasPendingLocalFileOperation()) confirmSpeechModel(id) },
                                onReviewSpeech = { id -> if (resumed && catalogVisible && !vm.hasPendingLocalFileOperation()) library.modelImport.reviewSpeech(foregroundOwner, id) },
                                onInstallSpeech = { id -> if (resumed && catalogVisible && !vm.hasPendingLocalFileOperation()) library.modelImport.installSpeech(foregroundOwner, id) },
                                foreground = resumed && catalogVisible,
                                onChoose = ::chooseModel, onConfirm = {
                                    if (!vm.hasPendingLocalFileOperation()) confirmModel()
                                    else Toast.makeText(this@CoreQaLibraryActivity, "请先等待录音文件操作结束。", Toast.LENGTH_SHORT).show()
                                },
                                gemmaImportAllowed = CoreQaPolicy.allowsProductGemmaImport(packageName),
                                gemmaDiscardAllowed = CoreQaPolicy.allowsProductGemmaDiscard(packageName),
                                installationAllowed = CoreQaPolicy.allowsProductModelInstallation(packageName),
                                onInstall = {
                                    if (resumed && catalogVisible && !vm.hasPendingLocalFileOperation()) {
                                        library.modelImport.install(foregroundOwner)
                                    }
                                },
                                onCancel = { library.modelImport.cancel(foregroundOwner) },
                                onRefresh = { if (resumed) library.modelImport.refresh(foregroundOwner) },
                                onDiscard = { if (resumed && catalogVisible && CoreQaPolicy.allowsProductGemmaDiscard(packageName)) library.modelImport.discard(foregroundOwner) },
                            )
                        } else if (searchVisible) {
                            Button(onClick = { searchVisible = false }, modifier = Modifier.padding(16.dp)) { Text("返回录音库") }
                            CoreQaCurrentContentSearch(resumed, library.contentRepository) { id ->
                                if (resumed && !catalogVisible && !importState.busy && !vm.hasPendingLocalFileOperation() &&
                                    recordings.any { it.id == id }) selectRecording(id)
                            }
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
                                CoreQaRecordingContentPanel(
                                    recordingId = id, foreground = resumed,
                                    repository = library.contentRepository,
                                    evidenceSeekAvailable = visible.state in setOf(PlaybackState.READY, PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.COMPLETED),
                                    onAdopt = { expected, kind, targetId ->
                                        if (!resumed || selectedId != id || catalogVisible ||
                                            vm.hasPendingLocalFileOperation() || expected.recordingId != id) {
                                            false
                                        } else {
                                            player.selectContentVersion(foregroundOwner, id) {
                                                withContext(Dispatchers.IO) {
                                                    library.contentRepository.adoptRecordingContentVersion(expected, kind, targetId)
                                                }
                                            }
                                        }
                                    },
                                    onDeleteHistory = { expected, kind, targetId ->
                                        if (!resumed || selectedId != id || catalogVisible ||
                                            vm.hasPendingLocalFileOperation() || expected.recordingId != id) {
                                            false
                                        } else {
                                            player.selectContentVersion(foregroundOwner, id) {
                                                withContext(Dispatchers.IO) {
                                                    library.contentRepository.deleteHistoricalRecordingContentVersion(expected, kind, targetId)
                                                }
                                            }
                                        }
                                    },
                                    onEdit = { expected, edit ->
                                        if (!resumed || selectedId != id || catalogVisible ||
                                            vm.hasPendingLocalFileOperation() || expected.recordingId != id) {
                                            false
                                        } else {
                                            player.selectContentVersion(foregroundOwner, id) {
                                                withContext(Dispatchers.IO) {
                                                    library.contentRepository.editRecordingCurrentContent(expected, edit)
                                                }
                                            }
                                        }
                                    },
                                    onExport = { expected, kind ->
                                        if (!resumed || selectedId != id || catalogVisible ||
                                            vm.hasPendingLocalFileOperation() || expected.recordingId != id) {
                                            false
                                        } else {
                                            player.selectContentVersion(foregroundOwner, id) {
                                                library.exportCurrentContent(expected, kind, it.displayName)
                                            }
                                        }
                                    },
                                    onSeekTranscript = { transcriptionId, segmentId ->
                                        if (resumed && selectedId == id && !catalogVisible &&
                                            !vm.hasPendingLocalFileOperation()) {
                                            player.seekCurrentEvidence(foregroundOwner, id,
                                                resolve = { library.contentRepository.resolveCurrentTranscriptSegmentSeek(id, transcriptionId, segmentId) },
                                                onRejected = {
                                                    Toast.makeText(this@CoreQaLibraryActivity, "转写来源与当前播放不一致，未定位。", Toast.LENGTH_SHORT).show()
                                                })
                                        }
                                    },
                                    onSeekEvidence = { summaryId, evidenceId ->
                                        if (resumed && selectedId == id && !catalogVisible &&
                                            !vm.hasPendingLocalFileOperation()) {
                                            player.seekCurrentEvidence(foregroundOwner, id,
                                                resolve = { library.contentRepository.resolveCurrentSummarySegmentSeek(id, summaryId, evidenceId) },
                                                onRejected = {
                                                    Toast.makeText(this@CoreQaLibraryActivity, "证据来源与当前播放不一致，未定位。", Toast.LENGTH_SHORT).show()
                                                })
                                        }
                                    },
                                )
                            }
                        } else {
                            Button(onClick = {
                                if (resumed && !vm.hasPendingLocalFileOperation() && !importState.busy) searchVisible = true
                            }, modifier = Modifier.padding(horizontal = 16.dp)) { Text("全文搜索") }
                            Button(onClick = {
                                if (!vm.hasPendingLocalFileOperation()) openCatalog()
                                else Toast.makeText(this@CoreQaLibraryActivity, "请先等待录音文件操作结束。", Toast.LENGTH_SHORT).show()
                            }, modifier = Modifier.padding(horizontal = 16.dp)) {
                                Text("离线模型目录")
                            }
                            RecordingLibraryRoute(
                                padding = PaddingValues(0.dp), viewModel = vm,
                                onOpenRecording = { selectRecording(it) },
                                onOpenUnifiedSearch = {
                                    if (resumed && !vm.hasPendingLocalFileOperation() && !importState.busy) searchVisible = true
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
