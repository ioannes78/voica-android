package io.github.ioannes78.voica

import android.app.Application
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import io.github.ioannes78.voica.model.CpuCandidateValidationObservation
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

/**
 * Private T-A handshake for the existing nonexported :model_validator service.
 * The product execution policy remains independently hard-denied; no new
 * service, caller, manifest permission, model handle, or persistent result.
 */
internal object CoreQaValidationWire {
    const val ACTION = "io.github.ioannes78.voica.COREQA_VALIDATE_ATTEMPT"
    const val DESCRIPTOR = "io.github.ioannes78.voica.CoreQaValidatorAttempt"
    const val HANDSHAKE = IBinder.FIRST_CALL_TRANSACTION
    const val START = HANDSHAKE + 1
    const val STATUS = HANDSHAKE + 2
    const val FINISH = HANDSHAKE + 3
    private const val ATTEMPT = "coreqa_attempt"
    private const val TASK = "coreqa_task"
    private const val IDS = "coreqa_models"
    private const val PINS = "coreqa_journal_pins"

    internal fun writeEnvelope(intent: Intent, envelope: CoreQaValidationEnvelope): Intent =
        intent.setAction(ACTION).putExtra(ATTEMPT, envelope.attemptId).putExtra(TASK, envelope.taskId)
            .putExtra(IDS, envelope.models.map { it.modelId }.toTypedArray())
            .putExtra(PINS, envelope.models.map { it.journalSha256 }.toTypedArray())

    internal fun readEnvelope(intent: Intent?): CoreQaValidationEnvelope {
        val input = requireNotNull(intent)
        require(input.action == ACTION)
        val ids = requireNotNull(input.getStringArrayExtra(IDS))
        val pins = requireNotNull(input.getStringArrayExtra(PINS))
        require(ids.size in 1..2 && pins.size == ids.size)
        return CoreQaValidationEnvelope(
            requireNotNull(input.getStringExtra(ATTEMPT)),
            requireNotNull(input.getStringExtra(TASK)),
            ids.indices.map { CoreQaValidationRecordPin(ids[it], pins[it]) }
        )
    }
}

internal enum class CoreQaValidationWorkerPhase { AWAITING_HANDSHAKE, HANDSHAKEN, RUNNING, VALIDATED, FAILED, EXIT_REQUESTED }

/**
 * One attempt per actual validator process, with an explicit handshake
 * before START. The parent must hold the exact protected model lease and
 * register an authenticated remote-Binder death observer before START.
 * Rebinding never starts work, and terminal state is observation-only.
 */
internal class CoreQaValidatorSessionBinder private constructor(
    private val application: Application,
    private val envelope: CoreQaValidationEnvelope,
    private val workerScope: CoroutineScope,
    private val validate: suspend (CoreQaValidationEnvelope) -> CpuCandidateValidationObservation,
) : Binder() {
    private val stateLock = Any()
    private var parentPid: Int? = null
    private var phase = CoreQaValidationWorkerPhase.AWAITING_HANDSHAKE
    private var terminal: CpuCandidateValidationObservation? = null

    init { attachInterface(null, CoreQaValidationWire.DESCRIPTOR) }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in CoreQaValidationWire.HANDSHAKE..CoreQaValidationWire.FINISH) {
            return super.onTransact(code, data, reply, flags)
        }
        check(CoreQaPolicy.allowsProductCpuValidation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        check(android.os.Build.VERSION.SDK_INT >= 28 &&
            Application.getProcessName() == application.packageName + MODEL_VALIDATOR_PROCESS_SUFFIX)
        require(Binder.getCallingUid() == application.applicationInfo.uid)
        val caller = Binder.getCallingPid()
        require(caller > 0 && caller != Process.myPid() && (flags and IBinder.FLAG_ONEWAY) == 0)
        val response = requireNotNull(reply)
        data.enforceInterface(CoreQaValidationWire.DESCRIPTOR)
        check(data.readString() == envelope.attemptId && data.dataAvail() == 0)
        synchronized(stateLock) {
            when (code) {
                CoreQaValidationWire.HANDSHAKE -> {
                    check(phase == CoreQaValidationWorkerPhase.AWAITING_HANDSHAKE && parentPid == null)
                    parentPid = caller
                    phase = CoreQaValidationWorkerPhase.HANDSHAKEN
                }
                CoreQaValidationWire.START -> {
                    check(parentPid == caller && phase == CoreQaValidationWorkerPhase.HANDSHAKEN)
                    phase = CoreQaValidationWorkerPhase.RUNNING
                    workerScope.launch {
                        try {
                            val observation = validate(envelope)
                            synchronized(stateLock) {
                                check(phase == CoreQaValidationWorkerPhase.RUNNING)
                                terminal = observation
                                phase = CoreQaValidationWorkerPhase.VALIDATED
                            }
                        } catch (cancelled: CancellationException) {
                            synchronized(stateLock) { phase = CoreQaValidationWorkerPhase.FAILED }
                            throw cancelled
                        } catch (_: Exception) {
                            synchronized(stateLock) { phase = CoreQaValidationWorkerPhase.FAILED }
                        }
                    }
                }
                CoreQaValidationWire.STATUS -> check(parentPid == caller && phase != CoreQaValidationWorkerPhase.AWAITING_HANDSHAKE)
                CoreQaValidationWire.FINISH -> {
                    check(parentPid == caller && phase in setOf(CoreQaValidationWorkerPhase.VALIDATED, CoreQaValidationWorkerPhase.FAILED))
                    phase = CoreQaValidationWorkerPhase.EXIT_REQUESTED
                    // Allow the reply to be delivered before this exact worker exits.
                    // The delay is not a release signal; the parent requires independently observed death + exit record.
                    workerScope.launch {
                        delay(100L)
                        check(CoreQaPolicy.allowsProductCpuValidation(application.packageName))
                        check(android.os.Build.VERSION.SDK_INT >= 28 &&
                            Application.getProcessName() == application.packageName + MODEL_VALIDATOR_PROCESS_SUFFIX)
                        kotlin.system.exitProcess(0)
                    }
                }
            }
            response.writeNoException()
            response.writeString(envelope.attemptId)
            response.writeString(envelope.taskId)
            response.writeString(envelope.transportDigest())
            response.writeInt(Process.myPid())
            response.writeString(phase.name)
            val value = terminal
            response.writeInt(if (value == null) 0 else 1)
            if (value != null) {
                response.writeString(value.runtimeId)
                response.writeString(value.packagedRuntimeVersion)
                response.writeString(value.coverage.name)
                response.writeString(value.backend.name)
                response.writeString(value.closeObservation.name)
            }
        }
        return true
    }

    companion object {
        private val processClaimed = AtomicBoolean(false)

        internal fun create(
            application: Application,
            intent: Intent?,
            scope: CoroutineScope,
            validate: suspend (CoreQaValidationEnvelope) -> CpuCandidateValidationObservation,
        ): IBinder {
            check(CoreQaPolicy.allowsProductCpuValidation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
            check(android.os.Build.VERSION.SDK_INT >= 28 &&
                Application.getProcessName() == application.packageName + MODEL_VALIDATOR_PROCESS_SUFFIX)
            val envelope = CoreQaValidationWire.readEnvelope(intent)
            check(processClaimed.compareAndSet(false, true)) { "validator process already claimed" }
            return CoreQaValidatorSessionBinder(application, envelope, scope, validate)
        }
    }
}
