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
    internal fun envelope(): CoreQaValidationEnvelope =
        CoreQaValidationEnvelope(attemptId, taskId,
            records.map { CoreQaValidationRecordPin(it.modelId, validationJournalDigest(it)) })
    init {
        require(attemptId.isNotBlank() && taskId.isNotBlank())
        require(this.records.size in 1..2 && this.records.map { it.modelId }.distinct().size == this.records.size)
    }
}

/** Bounded, path-free transport identity. No consent is encoded in this envelope. */
internal data class CoreQaValidationRecordPin(val modelId: String, val journalSha256: String) {
    init {
        require(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,95}$").matches(modelId))
        require(Regex("^[0-9a-f]{64}$").matches(journalSha256))
    }
}

internal data class CoreQaValidationEnvelope(
    val attemptId: String,
    val taskId: String,
    val models: List<CoreQaValidationRecordPin>,
) {
    init {
        require(java.util.UUID.fromString(attemptId).toString() == attemptId)
        require(taskId.isNotBlank() && taskId.length <= 128)
        require(models.size in 1..2 && models.map { it.modelId }.distinct().size == models.size)
    }

    internal fun transportDigest(): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for (field in listOf(attemptId, taskId) + models.flatMap { listOf(it.modelId, it.journalSha256) }) {
            val bytes = field.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

/** Digest all existing journal codec fields in deterministic, length-framed order. */
internal fun validationJournalDigest(record: ModelInstallJournalRecord): String {
    val properties = ModelInstallJournalCodec.encode(record)
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    for (key in properties.stringPropertyNames().sorted()) {
        field(key)
        field(properties.getProperty(key))
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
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
