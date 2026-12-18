package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelActivationState
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import java.io.InputStream

/** Facts for an offline review, NOT live filesystem handles or authority to use model bytes. */
internal sealed interface CoreQaRecoveryJournal {
    data object Absent : CoreQaRecoveryJournal
    data object UnreadableOrConflicting : CoreQaRecoveryJournal
    data class Recorded(val record: ModelInstallJournalRecord) : CoreQaRecoveryJournal
}

internal enum class CoreQaInstalledObservation {
    ABSENT, VERIFIED_UNCONFIRMED, VERIFIED_CONFIRMED, INVALID_OR_UNREADABLE,
}

internal data class CoreQaInstallRecoveryEvidence(
    val applicationId: String,
    val quarantine: CoreQaQuarantinePresence,
    val journal: CoreQaRecoveryJournal,
    val installed: CoreQaInstalledObservation,
    // null is unreadable/unknown, NEVER an empty activation state.
    val activation: ModelActivationState?,
)

/** Findings only. No executable recovery action, resume, readiness, promotion or activation result. */
internal enum class CoreQaInstallRecoveryFinding {
    NO_INSTALL_OBSERVED,
    QUARANTINE_REVERIFY_REQUIRED,
    INTERRUPTED_MANUAL_REVIEW,
    PROMOTED_UNCONFIRMED_REVIEW,
    CANCELLED_OR_FAILED_REVIEW,
    DENY_SCOPE_OR_DESCRIPTOR,
    DENY_NONLOCAL_OR_BACKGROUND_PROTOCOL,
    DENY_UNREADABLE_OR_CONFLICTING,
    DENY_RUNTIME_OR_ACTIVATION_EVIDENCE,
}

/**
 * CQ6-R9 host-only offline review of the EXISTING model install journal and
 * storage observations. No store constructor, filesystem mutation, runtime
 * owner, scheduler, or recovery callback. Do not call on startup.
 *
 * A future adapter must obtain fresh, coherent observations while holding an
 * appropriate transaction lease, distinguish absence from corruption (including
 * multiple records), recheck ownership/resources, and obtain independent install/
 * runtime authorization. No finding here grants any of those capabilities.
 */
internal class CoreQaInstallRecoveryAudit private constructor(
    private val expected: ModelDescriptorSnapshot,
) {
    fun review(evidence: CoreQaInstallRecoveryEvidence): CoreQaInstallRecoveryFinding {
        if (!CoreQaPolicy.isCoreQa(evidence.applicationId)) {
            return CoreQaInstallRecoveryFinding.DENY_SCOPE_OR_DESCRIPTOR
        }
        val record = (evidence.journal as? CoreQaRecoveryJournal.Recorded)?.record
        // Full equality against the EXACT catalog descriptor, not just model id/version.
        if (record != null && record.snapshot != expected) {
            return CoreQaInstallRecoveryFinding.DENY_SCOPE_OR_DESCRIPTOR
        }
        val activation = evidence.activation
        if (evidence.journal == CoreQaRecoveryJournal.UnreadableOrConflicting ||
            activation == null || evidence.quarantine == CoreQaQuarantinePresence.UNSAFE_ENTRY ||
            evidence.installed == CoreQaInstalledObservation.INVALID_OR_UNREADABLE) {
            return CoreQaInstallRecoveryFinding.DENY_UNREADABLE_OR_CONFLICTING
        }
        // Any activation pointer, partial pointer, historical pointer or marker is
        // unexpected in this never-authorized package. Do not infer a clean state.
        if (activation.activeVersion != null || activation.activeRevision != null ||
            activation.previousVersion != null || activation.previousRevision != null ||
            evidence.installed == CoreQaInstalledObservation.VERIFIED_CONFIRMED ||
            record?.phase in setOf(ModelInstallPhase.RUNTIME_VALIDATE, ModelInstallPhase.ATOMIC_ACTIVATE,
                ModelInstallPhase.READY, ModelInstallPhase.FAILED_RUNTIME)) {
            return CoreQaInstallRecoveryFinding.DENY_RUNTIME_OR_ACTIVATION_EVIDENCE
        }
        if (record != null) {
            // No network download, extracted package, automatic install, legacy worker
            // or persisted download progress is allowed for the local single-file path.
            if (record.origin != ModelInstallOrigin.MANUAL ||
                record.executorKind != ModelInstallExecutorKind.NONE ||
                record.downloadedBytes != 0L ||
                record.totalBytes != expected.descriptor.downloadSizeBytes ||
                record.phase in setOf(ModelInstallPhase.DOWNLOAD, ModelInstallPhase.EXTRACT)) {
                return CoreQaInstallRecoveryFinding.DENY_NONLOCAL_OR_BACKGROUND_PROTOCOL
            }
            if (record.cancelRequested || record.phase in setOf(ModelInstallPhase.CANCELLED,
                    ModelInstallPhase.FAILED_INTEGRITY, ModelInstallPhase.FAILED_CONFIGURATION,
                    ModelInstallPhase.FAILED_RECOVERABLE)) {
                return CoreQaInstallRecoveryFinding.CANCELLED_OR_FAILED_REVIEW
            }
        }
        // A move may have completed before a journal update. The actual candidate
        // observation takes precedence over an earlier nonterminal journal phase.
        if (evidence.installed == CoreQaInstalledObservation.VERIFIED_UNCONFIRMED) {
            return CoreQaInstallRecoveryFinding.PROMOTED_UNCONFIRMED_REVIEW
        }
        if (record != null) return CoreQaInstallRecoveryFinding.INTERRUPTED_MANUAL_REVIEW
        if (evidence.quarantine == CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT) {
            return CoreQaInstallRecoveryFinding.QUARANTINE_REVERIFY_REQUIRED
        }
        // Explicit absence of all observed state is NOT proof of device readiness.
        return CoreQaInstallRecoveryFinding.NO_INSTALL_OBSERVED
    }

    companion object {
        /** Only the exact bounded, raw-byte-pinned metadata can establish comparison identity. */
        fun fromPinnedManifest(input: InputStream): CoreQaInstallRecoveryAudit =
            CoreQaInstallRecoveryAudit(CoreQaPinnedModelCatalog.readInstallReviewSnapshot(input))
    }
}
