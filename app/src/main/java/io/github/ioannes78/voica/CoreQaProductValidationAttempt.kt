package io.github.ioannes78.voica

import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Exact T-A attempt identity, created from the protected storage readback.
 * It is not a runnable request, and never establishes native release or consent.
 */
internal class CoreQaProductValidationAttempt internal constructor(
    val attemptId: String,
    val taskId: String,
    records: List<ModelInstallJournalRecord>,
) {
    val records: List<ModelInstallJournalRecord> = records.toList()
    init {
        require(attemptId.isNotBlank() && taskId.isNotBlank())
        require(this.records.size in 1..2 && this.records.map { it.modelId }.distinct().size == this.records.size)
    }
}

/**
 * A remote Binder death observation for an already authenticated, unique
 * validator attempt. This is one input for later review, never a release receipt.
 * No bind, native invocation, service start, process kill or authorization here.
 *
 * Do not replace this with onServiceDisconnected, onBindingDied, a timeout,
 * a result file, isBinderAlive, or a callback from an arbitrary Binder.
 */
internal class CoreQaValidatorDeathObservation private constructor(
    val attempt: CoreQaProductValidationAttempt,
    private val remoteBinder: IBinder,
) : AutoCloseable {
    private val died = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val recipient = IBinder.DeathRecipient { if (!closed.get()) died.set(true) }

    /** Only true on the observed remote Binder's real death callback. */
    val callbackObserved: Boolean get() = died.get()
    val confirmsNativeRelease: Boolean get() = false
    val authorizesConfirmation: Boolean get() = false

    private fun register() {
        // A local Binder would share our process, and is not a validator identity.
        require(remoteBinder !is Binder)
        try {
            remoteBinder.linkToDeath(recipient, 0)
        } catch (error: RemoteException) {
            // Death before registration is not an authenticated lifecycle observation.
            closed.set(true)
            throw IllegalStateException("validator Binder unavailable before observation", error)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            remoteBinder.unlinkToDeath(recipient, 0)
        }
    }

    companion object {
        /**
         * Future caller must first validate component, unique attempt handshake
         * and binder identity. This method alone cannot authenticate any of them.
         */
        internal fun observe(
            attempt: CoreQaProductValidationAttempt,
            authenticatedRemoteBinder: IBinder,
        ): CoreQaValidatorDeathObservation =
            CoreQaValidatorDeathObservation(attempt, authenticatedRemoteBinder).also { it.register() }
    }
}
