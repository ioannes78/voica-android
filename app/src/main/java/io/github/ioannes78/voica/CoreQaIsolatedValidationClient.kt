package io.github.ioannes78.voica

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import io.github.ioannes78.voica.model.CpuCandidateBackendSelection
import io.github.ioannes78.voica.model.CpuCandidateCloseObservation
import io.github.ioannes78.voica.model.CpuCandidateValidationCoverage
import io.github.ioannes78.voica.model.CpuCandidateValidationObservation
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Bounds the parent's wait for synchronous Binder/control calls, not native execution.
 * An abandoned lane cannot be reused; a late result cannot become release evidence.
 * Do not interrupt an unknown native owner or infer termination from timeout.
 */
internal class CoreQaValidatorCallLane : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "coreqa-validator-control").apply { isDaemon = true }
    }
    private val abandoned = AtomicBoolean(false)
    private val inFlight = AtomicBoolean(false)

    suspend fun <T> call(timeoutMs: Long, operation: () -> T): T {
        require(timeoutMs > 0L)
        currentCoroutineContext().ensureActive()
        check(!abandoned.get() && inFlight.compareAndSet(false, true))
        val result = CompletableDeferred<T>()
        try {
            check(!abandoned.get())
            executor.execute {
                val outcome = runCatching { operation() }
                inFlight.set(false)
                if (!abandoned.get()) {
                    outcome.fold({ result.complete(it) }, { result.completeExceptionally(it) })
                }
            }
            val value = withTimeout(timeoutMs) { result.await() }
            check(!abandoned.get())
            return value
        } catch (failure: Throwable) {
            abandoned.set(true)
            result.cancel()
            throw failure
        }
    }

    override fun close() {
        abandoned.set(true)
        executor.shutdown()
    }
}

/** Correlated observation for independent device review, not authorization. */
internal class CoreQaValidationTerminalObservation internal constructor(
    val attempt: CoreQaProductValidationAttempt,
    val validation: CoreQaProductCpuValidationReview,
    val remotePid: Int,
    val processExitTimestampMs: Long,
) {
    val confirmsNativeRelease: Boolean get() = false
    val authorizesConfirmation: Boolean get() = false
}

/**
 * Parent-side T-A candidate, not reachable from product UI or startup.
 * Existing CoreQA native-service permission and product gate remain closed.
 * Even a correlated terminal observation cannot release the owner in this build.
 */
internal class CoreQaIsolatedValidationClient(private val application: Application) {
    internal suspend fun observeCandidate(
        admission: CoreQaProductCpuAdmission,
        scope: CoreQaProtectedCpuTask,
        observe: () -> CoreQaProductCpuObservation,
    ): CoreQaValidationTerminalObservation = withContext(Dispatchers.IO) {
        check(CoreQaPolicy.allowsProductCpuValidation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        check(android.os.Build.VERSION.SDK_INT >= 30)
        check(Application.getProcessName() == application.packageName)
        val component = ComponentName(application, IsolatedModelValidationService::class.java)
        val connected = CompletableDeferred<IBinder>()
        val connectedOnce = AtomicBoolean(false)
        val bindingUncertain = AtomicBoolean(false)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (name != component || service == null || !connectedOnce.compareAndSet(false, true)) {
                    bindingUncertain.set(true)
                    connected.completeExceptionally(IllegalStateException("invalid or repeated validator connection"))
                    return
                }
                connected.complete(service)
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                // Loss of the connection is not remote process release.
                if (name != component || !connectedOnce.get()) {
                    bindingUncertain.set(true)
                    connected.completeExceptionally(IllegalStateException("validator disconnected before handshake"))
                }
            }
            override fun onBindingDied(name: ComponentName?) {
                bindingUncertain.set(true)
                connected.completeExceptionally(IllegalStateException("validator binding died"))
            }
            override fun onNullBinding(name: ComponentName?) {
                bindingUncertain.set(true)
                connected.completeExceptionally(IllegalStateException("validator returned no binder"))
            }
        }
        val control = CoreQaValidatorCallLane()
        var bound = false
        var attempted = false
        var death: CoreQaValidatorDeathObservation? = null
        try {
            val attempt = scope.prepareProductValidationAttempt()
            val request = scope.requireValidationRequest(attempt)
            val envelope = attempt.envelope()
            // From here even a failed bind is treated conservatively as uncertain.
            admission.recordProtectedCpuOwnershipAttempt(scope, observe)
            attempted = true
            val intent = CoreQaValidationWire.writeEnvelope(Intent(application, IsolatedModelValidationService::class.java), envelope)
            bound = application.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            check(bound)
            val remote = withTimeout(15_000L) { connected.await() }
            check(!bindingUncertain.get() && remote !is Binder &&
                control.call(10_000L) { remote.interfaceDescriptor } == CoreQaValidationWire.DESCRIPTOR)
            val hello = control.call(10_000L) { exchange(remote, envelope, CoreQaValidationWire.HANDSHAKE) }
            check(hello.phase == CoreQaValidationWorkerPhase.HANDSHAKEN && hello.observation == null)
            check(hello.remotePid > 0 && hello.remotePid != Process.myPid())
            val afterHandshakeMs = System.currentTimeMillis()
            val deathObserver = CoreQaValidatorDeathObservation.observe(attempt, remote)
            death = deathObserver
            check(!deathObserver.callbackObserved && !bindingUncertain.get())

            val start = control.call(10_000L) { exchange(remote, envelope, CoreQaValidationWire.START) }
            check(start.remotePid == hello.remotePid &&
                start.phase in setOf(CoreQaValidationWorkerPhase.RUNNING, CoreQaValidationWorkerPhase.VALIDATED,
                    CoreQaValidationWorkerPhase.FAILED))
            val terminal = withTimeout(240_000L) {
                var state = start
                while (state.phase == CoreQaValidationWorkerPhase.RUNNING) {
                    check(!bindingUncertain.get() && !deathObserver.callbackObserved)
                    delay(200L)
                    state = control.call(10_000L) { exchange(remote, envelope, CoreQaValidationWire.STATUS) }
                    check(state.remotePid == hello.remotePid)
                }
                state
            }
            check(terminal.phase in setOf(CoreQaValidationWorkerPhase.VALIDATED, CoreQaValidationWorkerPhase.FAILED))
            check(!bindingUncertain.get() && !deathObserver.callbackObserved)
            val resultReview = terminal.observation?.let { value ->
                admission.reviewProductCpuValidationObservation(request,
                    CpuCandidateValidationObservation(attempt.records.map { it.snapshot.descriptor }, value.runtimeId,
                        value.runtimeVersion, value.coverage, value.backend, value.close))
            }
            val finish = control.call(10_000L) { exchange(remote, envelope, CoreQaValidationWire.FINISH) }
            check(finish.remotePid == hello.remotePid && finish.phase == CoreQaValidationWorkerPhase.EXIT_REQUESTED &&
                finish.observation == terminal.observation)
            withTimeout(15_000L) {
                while (!deathObserver.callbackObserved) {
                    check(!bindingUncertain.get())
                    delay(100L)
                }
            }
            check(!bindingUncertain.get())
            application.unbindService(connection)
            bound = false
            val exited = withTimeout(10_000L) {
                var match: ApplicationExitInfo? = null
                while (match == null) {
                    val now = System.currentTimeMillis()
                    check(now >= afterHandshakeMs && !bindingUncertain.get())
                    val exitRecords = control.call(10_000L) {
                        checkNotNull(application.getSystemService(ActivityManager::class.java))
                            .getHistoricalProcessExitReasons(application.packageName, hello.remotePid, 8)
                    }
                    val exact = exitRecords.filter { it.pid == hello.remotePid &&
                        it.processName == application.packageName + MODEL_VALIDATOR_PROCESS_SUFFIX &&
                        it.realUid == application.applicationInfo.uid && it.timestamp in afterHandshakeMs..now &&
                        it.reason == ApplicationExitInfo.REASON_EXIT_SELF && it.status == 0 }
                    check(exact.size <= 1)
                    match = exact.singleOrNull()
                    if (match == null) delay(250L)
                }
                checkNotNull(match)
            }
            check(!bindingUncertain.get() && deathObserver.callbackObserved)
            check(terminal.phase == CoreQaValidationWorkerPhase.VALIDATED && resultReview != null)
            CoreQaValidationTerminalObservation(attempt, resultReview, hello.remotePid, exited.timestamp)
        } finally {
            try {
                // Close admission before potentially blocking OS cleanup.
                // Device-reviewed native release authority does not exist in this build.
                if (attempted) admission.completeProtectedCpuTask(scope, releaseConfirmed = false)
                else admission.cancelUnusedProtectedCpuTask(scope)
            } finally {
                control.close()
                try {
                    if (bound) application.unbindService(connection)
                } finally {
                    death?.close()
                }
            }
        }
    }

    private data class WireObservation(
        val runtimeId: String,
        val runtimeVersion: String,
        val coverage: CpuCandidateValidationCoverage,
        val backend: CpuCandidateBackendSelection,
        val close: CpuCandidateCloseObservation,
    )
    private data class WireReply(val remotePid: Int, val phase: CoreQaValidationWorkerPhase, val observation: WireObservation?)

    private fun exchange(remote: IBinder, envelope: CoreQaValidationEnvelope, code: Int): WireReply {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(CoreQaValidationWire.DESCRIPTOR)
            data.writeString(envelope.attemptId)
            check(remote.transact(code, data, reply, 0))
            reply.readException()
            check(reply.readString() == envelope.attemptId && reply.readString() == envelope.taskId &&
                reply.readString() == envelope.transportDigest())
            val pid = reply.readInt()
            val phase = CoreQaValidationWorkerPhase.valueOf(requireNotNull(reply.readString()))
            val observation = when (reply.readInt()) {
                0 -> null
                1 -> WireObservation(requireNotNull(reply.readString()), requireNotNull(reply.readString()),
                    CpuCandidateValidationCoverage.valueOf(requireNotNull(reply.readString())),
                    CpuCandidateBackendSelection.valueOf(requireNotNull(reply.readString())),
                    CpuCandidateCloseObservation.valueOf(requireNotNull(reply.readString())))
                else -> error("invalid validator observation marker")
            }
            check(reply.dataAvail() == 0)
            return WireReply(pid, phase, observation)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
