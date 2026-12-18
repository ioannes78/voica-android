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
    fun discard()
}

internal enum class CoreQaModelImportPhase {
    UNKNOWN, INSPECTING, EMPTY, COPYING, VERIFYING, CANCELLING,
    QUARANTINED, UNTRUSTED, UNSAFE, DISCARDING,
}

internal data class CoreQaModelImportState(
    val phase: CoreQaModelImportPhase = CoreQaModelImportPhase.UNKNOWN,
    val copied: Long = 0L,
    val total: Long = 0L,
    val notice: String? = null,
) {
    val busy: Boolean get() = phase in setOf(CoreQaModelImportPhase.INSPECTING,
        CoreQaModelImportPhase.COPYING, CoreQaModelImportPhase.VERIFYING,
        CoreQaModelImportPhase.CANCELLING, CoreQaModelImportPhase.DISCARDING)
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
) {
    private enum class Kind { INSPECT, STAGE, DISCARD }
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
        if (op.kind != Kind.STAGE) return
        mutableState.value = mutableState.value.copy(phase = CoreQaModelImportPhase.CANCELLING)
        op.cancellation.cancel()
    }

    @Synchronized fun refresh(activity: Any): Job? =
        if (owner === activity && active == null) runLocked(Kind.INSPECT, activity, null) else null

    @Synchronized fun stage(activity: Any, source: CoreQaModelImportSource): Job? =
        if (owner === activity && active == null && mutableState.value.phase == CoreQaModelImportPhase.EMPTY)
            runLocked(Kind.STAGE, activity, source) else null

    @Synchronized fun discard(activity: Any): Job? =
        if (owner === activity && active == null && mutableState.value.phase in
            setOf(CoreQaModelImportPhase.QUARANTINED, CoreQaModelImportPhase.UNTRUSTED))
            runLocked(Kind.DISCARD, activity, null) else null

    private fun runLocked(kind: Kind, activity: Any, source: CoreQaModelImportSource?): Job {
        val op = Operation(kind, CoreQaImportCancellation())
        active = op
        mutableState.value = CoreQaModelImportState(when (kind) {
            Kind.INSPECT -> CoreQaModelImportPhase.INSPECTING
            Kind.STAGE -> CoreQaModelImportPhase.COPYING
            Kind.DISCARD -> CoreQaModelImportPhase.DISCARDING
        })
        return scope.launch {
            var backend: CoreQaModelImportBackend? = null
            var presence = CoreQaQuarantinePresence.UNSAFE_ENTRY
            var receipt: CoreQaQuarantineReceipt? = null
            var failed = false
            try {
                if (kind == Kind.STAGE) {
                    op.cancellation.check()
                    check(admitStage(activity)) { "CoreQA player cleanup/admission failed" }
                    op.cancellation.check()
                }
                val current = createBackend()
                backend = current
                when (kind) {
                    Kind.INSPECT -> Unit
                    Kind.DISCARD -> current.discard()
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
                synchronized(this@CoreQaForegroundModelImport) {
                    if (active === op) {
                        val success = receipt != null && !failed && !op.cancellation.cancelled &&
                            owner === activity && presence == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT
                        val phase = when {
                            success -> CoreQaModelImportPhase.QUARANTINED
                            presence == CoreQaQuarantinePresence.ABSENT -> CoreQaModelImportPhase.EMPTY
                            presence == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT -> CoreQaModelImportPhase.UNTRUSTED
                            else -> CoreQaModelImportPhase.UNSAFE
                        }
                        val notice = when {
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
