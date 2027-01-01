package io.github.ioannes78.voica

import java.io.InputStream
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Cancellation is synchronous; platform cancellation/descriptor closure is scheduled off Main by the adapter. */
internal class CoreQaImportCancellation {
    @Volatile var cancelled = false
        private set
    private var action: (() -> Unit)? = null

    fun check() {
        if (cancelled) throw CancellationException("CoreQA import cancelled")
    }

    fun cancel() {
        val notify = synchronized(this) {
            if (cancelled) return
            cancelled = true
            action
        }
        notify?.let { runCatching(it) }
    }

    fun attachCancellation(callback: () -> Unit): AutoCloseable {
        val notify = synchronized(this) {
            kotlin.check(action == null)
            action = callback
            cancelled
        }
        if (notify) runCatching(callback)
        return AutoCloseable {
            synchronized(this) { if (action === callback) action = null }
        }
    }
}

internal fun interface CoreQaModelImportSource {
    fun open(cancellation: CoreQaImportCancellation): InputStream
}

internal interface CoreQaModelImportBackend {
    fun inspect(): CoreQaQuarantinePresence
    fun stage(source: CoreQaModelImportSource, cancellation: CoreQaImportCancellation,
        progress: (Long, Long) -> Unit): CoreQaQuarantineReceipt
    fun importSpeechPackage(modelId: String, source: CoreQaModelImportSource, cancellation: CoreQaImportCancellation): CoreQaQuarantineReceipt = error(CoreQaPolicy.EXECUTION_DENIED)
    fun reviewSpeechPackage(modelId: String, cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence = error(CoreQaPolicy.EXECUTION_DENIED)
    fun installSpeechPackage(modelId: String, cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence = error(CoreQaPolicy.EXECUTION_DENIED)
    fun discard()
    fun hasLocalInstallState(): Boolean = false
    fun installRetainedGemma(cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence =
        error(CoreQaPolicy.EXECUTION_DENIED)
}

internal enum class CoreQaModelImportPhase {
    UNKNOWN, INSPECTING, EMPTY, COPYING, VERIFYING, CANCELLING,
    QUARANTINED, UNTRUSTED, UNSAFE, DISCARDING,
    INSTALLING, INSTALLED_UNCONFIRMED, INSTALL_REVIEW_REQUIRED,
    SPEECH_IMPORTING, SPEECH_REVIEWING, SPEECH_VERIFIED, SPEECH_INSTALLING, SPEECH_REVIEW_REQUIRED,
}

internal data class CoreQaModelImportState(
    val phase: CoreQaModelImportPhase = CoreQaModelImportPhase.UNKNOWN,
    val copied: Long = 0L,
    val total: Long = 0L,
    val notice: String? = null,
    val speechModelId: String? = null,
) {
    val busy: Boolean get() = phase in setOf(CoreQaModelImportPhase.INSPECTING,
        CoreQaModelImportPhase.COPYING, CoreQaModelImportPhase.VERIFYING,
        CoreQaModelImportPhase.CANCELLING, CoreQaModelImportPhase.DISCARDING, CoreQaModelImportPhase.INSTALLING,
        CoreQaModelImportPhase.SPEECH_IMPORTING, CoreQaModelImportPhase.SPEECH_REVIEWING, CoreQaModelImportPhase.SPEECH_INSTALLING)
}

/**
 * One process-local foreground operation; the scope must use an IO dispatcher.
 * All ownership/state changes are short synchronized operations, never disk or provider IO.
 * No cancellation can make the UI available until the actual worker and cleanup end.
 */
internal class CoreQaForegroundModelImport(
    private val scope: CoroutineScope,
    private val createBackend: () -> CoreQaModelImportBackend,
    private val admitStage: suspend (Any) -> Boolean,
    private val allowInstall: () -> Boolean = { false },
    private val allowSpeechImport: () -> Boolean = { false },
) {
    private enum class Kind { INSPECT, STAGE, DISCARD, INSTALL, SPEECH_IMPORT, SPEECH_REVIEW, SPEECH_INSTALL }
    private class Operation(val kind: Kind, val cancellation: CoreQaImportCancellation)
    private var owner: Any? = null
    private var active: Operation? = null
    private val mutableState = MutableStateFlow(CoreQaModelImportState())
    val state = mutableState.asStateFlow()

    @Synchronized fun enter(activity: Any): Job? {
        if (owner !== activity) {
            cancelStageLocked()
            owner = activity
        }
        if (active != null) return null
        // Never restore a process-local success receipt after foreground transfer/resume.
        return runLocked(Kind.INSPECT, activity, null)
    }

    @Synchronized fun leave(activity: Any) {
        if (owner !== activity) return
        owner = null
        cancelStageLocked()
    }

    @Synchronized fun cancel(activity: Any) {
        if (owner === activity) cancelStageLocked()
    }

    private fun cancelStageLocked() {
        val op = active ?: return
        if (op.kind !in setOf(Kind.STAGE, Kind.INSTALL, Kind.SPEECH_IMPORT, Kind.SPEECH_REVIEW, Kind.SPEECH_INSTALL)) return
        mutableState.value = mutableState.value.copy(phase = CoreQaModelImportPhase.CANCELLING)
        op.cancellation.cancel()
    }

    @Synchronized fun refresh(activity: Any): Job? =
        if (owner === activity && active == null) runLocked(Kind.INSPECT, activity, null) else null

    @Synchronized fun stage(activity: Any, source: CoreQaModelImportSource): Job? =
        if (owner === activity && active == null && mutableState.value.phase == CoreQaModelImportPhase.EMPTY)
            runLocked(Kind.STAGE, activity, source) else null

    @Synchronized fun discard(activity: Any): Job? =
        if (owner === activity && active == null && mutableState.value.speechModelId == null && mutableState.value.phase in
            setOf(CoreQaModelImportPhase.QUARANTINED, CoreQaModelImportPhase.UNTRUSTED))
            runLocked(Kind.DISCARD, activity, null) else null

    @Synchronized fun install(activity: Any): Job? =
        if (owner === activity && active == null && allowInstall() && mutableState.value.speechModelId == null && mutableState.value.phase in
            setOf(CoreQaModelImportPhase.QUARANTINED, CoreQaModelImportPhase.UNTRUSTED))
            runLocked(Kind.INSTALL, activity, null) else null

    @Synchronized fun stageSpeech(activity: Any, modelId: String, source: CoreQaModelImportSource): Job? =
        if (owner === activity && active == null && allowSpeechImport() && modelId.isNotBlank())
            runSpeechLocked(Kind.SPEECH_IMPORT, activity, modelId, source) else null

    @Synchronized fun reviewSpeech(activity: Any, modelId: String): Job? =
        if (owner === activity && active == null && allowSpeechImport() && modelId.isNotBlank())
            runSpeechLocked(Kind.SPEECH_REVIEW, activity, modelId, null) else null

    @Synchronized fun installSpeech(activity: Any, modelId: String): Job? =
        if (owner === activity && active == null && allowInstall() &&
            mutableState.value.speechModelId == modelId && mutableState.value.phase == CoreQaModelImportPhase.SPEECH_VERIFIED)
            runSpeechLocked(Kind.SPEECH_INSTALL, activity, modelId, null) else null

    private fun runSpeechLocked(kind: Kind, activity: Any, modelId: String, source: CoreQaModelImportSource?): Job {
        val op = Operation(kind, CoreQaImportCancellation())
        active = op
        val phase = when (kind) {
            Kind.SPEECH_IMPORT -> CoreQaModelImportPhase.SPEECH_IMPORTING
            Kind.SPEECH_REVIEW -> CoreQaModelImportPhase.SPEECH_REVIEWING
            Kind.SPEECH_INSTALL -> CoreQaModelImportPhase.SPEECH_INSTALLING
            else -> error("unexpected speech operation")
        }
        mutableState.value = CoreQaModelImportState(phase, speechModelId = modelId)
        return scope.launch {
            var verified = false
            var installed = false
            try {
                check(if (kind == Kind.SPEECH_INSTALL) allowInstall() else allowSpeechImport())
                op.cancellation.check()
                check(admitStage(activity))
                op.cancellation.check()
                check(if (kind == Kind.SPEECH_INSTALL) allowInstall() else allowSpeechImport())
                val backend = createBackend()
                when (kind) {
                    Kind.SPEECH_IMPORT -> {
                        backend.importSpeechPackage(modelId, checkNotNull(source), op.cancellation)
                        verified = true
                    }
                    Kind.SPEECH_REVIEW -> {
                        val result = backend.reviewSpeechPackage(modelId, op.cancellation)
                        verified = result == CoreQaProductInstallEvidence.NO_INTENT
                        installed = result == CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED
                    }
                    Kind.SPEECH_INSTALL -> installed = backend.installSpeechPackage(modelId, op.cancellation) ==
                        CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED
                    else -> error("unexpected speech operation")
                }
            } catch (_: Exception) {
                // Preserve package and journal for explicit review; never retry automatically.
            } finally {
                synchronized(this@CoreQaForegroundModelImport) {
                    if (active === op) {
                        val terminal = when {
                            installed -> CoreQaModelImportPhase.INSTALLED_UNCONFIRMED
                            verified && owner === activity && !op.cancellation.cancelled -> CoreQaModelImportPhase.SPEECH_VERIFIED
                            else -> CoreQaModelImportPhase.SPEECH_REVIEW_REQUIRED
                        }
                        active = null
                        mutableState.value = CoreQaModelImportState(terminal, speechModelId = modelId,
                            notice = if (installed) "已保存未确认模型；未启用或验证运行时。" else null)
                    }
                }
            }
        }
    }

    private fun runLocked(kind: Kind, activity: Any, source: CoreQaModelImportSource?): Job {
        val op = Operation(kind, CoreQaImportCancellation())
        active = op
        mutableState.value = CoreQaModelImportState(when (kind) {
            Kind.INSPECT -> CoreQaModelImportPhase.INSPECTING
            Kind.STAGE -> CoreQaModelImportPhase.COPYING
            Kind.DISCARD -> CoreQaModelImportPhase.DISCARDING
            Kind.INSTALL -> CoreQaModelImportPhase.INSTALLING
            else -> error("unexpected Gemma operation")
        })
        return scope.launch {
            var backend: CoreQaModelImportBackend? = null
            var presence = CoreQaQuarantinePresence.UNSAFE_ENTRY
            var receipt: CoreQaQuarantineReceipt? = null
            var installResult: CoreQaProductInstallEvidence? = null
            var failed = false
            try {
                if (kind == Kind.STAGE || kind == Kind.INSTALL) {
                    if (kind == Kind.INSTALL) check(allowInstall())
                    op.cancellation.check()
                    check(admitStage(activity)) { "CoreQA player cleanup/admission failed" }
                    op.cancellation.check()
                }
                val current = createBackend()
                backend = current
                when (kind) {
                    Kind.SPEECH_IMPORT, Kind.SPEECH_REVIEW, Kind.SPEECH_INSTALL -> error("unexpected Gemma operation")
                    Kind.INSPECT -> Unit
                    Kind.DISCARD -> current.discard()
                    Kind.INSTALL -> {
                        op.cancellation.check()
                        check(allowInstall() && !current.hasLocalInstallState())
                        installResult = current.installRetainedGemma(op.cancellation)
                    }
                    Kind.STAGE -> {
                        op.cancellation.check()
                        receipt = current.stage(checkNotNull(source), op.cancellation) { copied, total ->
                            synchronized(this@CoreQaForegroundModelImport) {
                                if (active === op && !op.cancellation.cancelled) {
                                    mutableState.value = CoreQaModelImportState(
                                        phase = if (copied >= total) CoreQaModelImportPhase.VERIFYING
                                            else CoreQaModelImportPhase.COPYING,
                                        copied = copied,
                                        total = total,
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                failed = true
            } finally {
                presence = try {
                    backend?.inspect() ?: CoreQaQuarantinePresence.UNSAFE_ENTRY
                } catch (_: Exception) { CoreQaQuarantinePresence.UNSAFE_ENTRY }
                val installStatePresent = try { backend?.hasLocalInstallState() ?: false }
                    catch (_: Exception) { true }
                synchronized(this@CoreQaForegroundModelImport) {
                    if (active === op) {
                        val success = receipt != null && !failed && !op.cancellation.cancelled &&
                            owner === activity && !installStatePresent && presence == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT
                        val phase = when {
                            installResult == CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED -> CoreQaModelImportPhase.INSTALLED_UNCONFIRMED
                            kind == Kind.INSTALL || installStatePresent -> CoreQaModelImportPhase.INSTALL_REVIEW_REQUIRED
                            success -> CoreQaModelImportPhase.QUARANTINED
                            presence == CoreQaQuarantinePresence.ABSENT -> CoreQaModelImportPhase.EMPTY
                            presence == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT -> CoreQaModelImportPhase.UNTRUSTED
                            else -> CoreQaModelImportPhase.UNSAFE
                        }
                        val notice = when {
                            phase == CoreQaModelImportPhase.INSTALLED_UNCONFIRMED -> "已保存未确认模型；原始包保留，未验证运行时或激活。"
                            phase == CoreQaModelImportPhase.INSTALL_REVIEW_REQUIRED -> "安装状态需要明确复核；保留源与日志，不自动重试、清除或启用。"
                            success -> "文件已通过暂存完整性校验，未安装或启用。"
                            op.cancellation.cancelled -> "导入已停止；如有残留文件，需明确清除。"
                            failed -> "操作未完成：请检查本地文件、空间和隔离状态。"
                            else -> null
                        }
                        active = null
                        mutableState.value = CoreQaModelImportState(phase, notice = notice)
                    }
                }
            }
        }
    }
}
