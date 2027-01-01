package io.github.ioannes78.voica.ui.ai

import io.github.ioannes78.voica.OfflineQaOutcome
import io.github.ioannes78.voica.ai.*
import io.github.ioannes78.voica.database.OfflineQaSourceException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.Collections

internal enum class OfflineQaSessionPhase { LOADING, READY, RUNNING, CANCELLING, UNAVAILABLE, CLOSED }

internal data class OfflineQaSessionTurn(
    val question: String,
    val outcome: OfflineQaOutcome,
    val scope: QaSearchScope = QaSearchScope(),
)

internal data class OfflineQaSessionState(
    val phase: OfflineQaSessionPhase = OfflineQaSessionPhase.LOADING,
    val source: OfflineQaSourceIdentity? = null,
    val turns: List<OfflineQaSessionTurn> = emptyList(),
    val pendingQuestion: String? = null,
    val failure: OfflineQaFailureCode? = null,
    val speakers: List<QaSpeakerChoice> = emptyList(),
)

/** Page-owned, dispatcher-confined session. Call public methods from the page dispatcher. */
internal class OfflineQaSession(
    private val recordingId: String,
    parentScope: CoroutineScope,
    private val loadCurrent: suspend (String) -> OfflineQaSnapshot,
    private val ask: suspend (OfflineQaRequest, List<OfflineQaHistoryTurn>) -> OfflineQaOutcome,
) {
    private val owner = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + owner)
    private val mutable = MutableStateFlow(OfflineQaSessionState())
    val state: StateFlow<OfflineQaSessionState> = mutable.asStateFlow()
    private var generation = 0L
    private var task: Job? = null
    private var observationVersion = 0L
    private var observedIdentity: OfflineQaSourceIdentity? = null

    init { require(recordingId.isNotBlank()) }

    fun refresh(): Boolean {
        if (!owner.isActive || task?.isCompleted == false) return false
        val token = ++generation
        val previous = mutable.value
        mutable.value = previous.copy(phase = OfflineQaSessionPhase.LOADING, failure = null)
        launchOwned(token) {
            val observationAtStart = observationVersion
            val snapshot = loadCurrent(recordingId)
            if (observationVersion != observationAtStart && observedIdentity != snapshot.source) {
                throw OfflineQaSourceException(OfflineQaFailureCode.SOURCE_CHANGED)
            }
            if (snapshot.source.recordingId != recordingId) throw OfflineQaSourceException(OfflineQaFailureCode.SOURCE_CHANGED)
            if (isCurrent(token)) {
                mutable.value = OfflineQaSessionState(
                    phase = OfflineQaSessionPhase.READY,
                    source = snapshot.source,
                    speakers = qaSpeakerChoices(snapshot),
                    turns = if (previous.source == snapshot.source) previous.turns else emptyList(),
                )
            }
        }
        return true
    }

    fun submit(question: String, speakerId: String? = null, sampleRange: OfflineQaSampleRange? = null): Boolean {
        val before = mutable.value
        val source = before.source ?: return false
        if (!owner.isActive || before.phase != OfflineQaSessionPhase.READY || task?.isCompleted == false) return false
        val request = try { OfflineQaRequest(source, question.trim(), speakerId, sampleRange) }
        catch (_: IllegalArgumentException) { return false }
        if (speakerId != null && before.speakers.none { it.id == speakerId }) return false
        val searchScope = QaSearchScope(speakerId, sampleRange)
        // Never bridge across failed turns or changes of search scope.
        val usableHistory = before.turns.asReversed()
            .takeWhile { it.scope == searchScope && it.outcome is OfflineQaOutcome.Answer }
            .take(OfflineQaPromptContract.MAX_HISTORY_TURNS).asReversed()
            .map { OfflineQaHistoryTurn((it.outcome as OfflineQaOutcome.Answer).result) }
        val token = ++generation
        mutable.value = before.copy(phase = OfflineQaSessionPhase.RUNNING, pendingQuestion = request.question, failure = null)
        launchOwned(token) {
            requireSource(source)
            val outcome = ask(request, usableHistory)
            currentCoroutineContext().ensureActive()
            if (outcome is OfflineQaOutcome.Failed &&
                outcome.code in setOf(OfflineQaFailureCode.SOURCE_CHANGED, OfflineQaFailureCode.SOURCE_UNAVAILABLE)) {
                throw OfflineQaSourceException(outcome.code)
            }
            if (outcome is OfflineQaOutcome.Answer && outcome.result.context.request != request) {
                throw OfflineQaSourceException(OfflineQaFailureCode.SOURCE_CHANGED)
            }
            requireSource(source)
            if (isCurrent(token)) {
                val turns = Collections.unmodifiableList(ArrayList((before.turns +
                    OfflineQaSessionTurn(request.question, outcome, searchScope)).takeLast(MAX_DISPLAY_TURNS)))
                mutable.value = before.copy(phase = OfflineQaSessionPhase.READY, turns = turns, pendingQuestion = null)
            }
        }
        return true
    }

    fun cancel() {
        val running = task ?: return
        if (running.isCompleted || mutable.value.phase in setOf(OfflineQaSessionPhase.CLOSED, OfflineQaSessionPhase.CANCELLING, OfflineQaSessionPhase.UNAVAILABLE)) return
        val token = ++generation
        mutable.value = mutable.value.copy(phase = OfflineQaSessionPhase.CANCELLING, pendingQuestion = null)
        running.cancel()
        // Wait for coordinator cleanup before allowing another page request.
        launchOwned(token) {
            running.join()
            if (isCurrent(token)) {
                val current = mutable.value
                mutable.value = current.copy(
                    phase = if (current.source == null) OfflineQaSessionPhase.UNAVAILABLE else OfflineQaSessionPhase.READY,
                    failure = OfflineQaFailureCode.CANCELLED,
                )
            }
        }
    }

    fun clear() {
        if (!owner.isActive) return
        mutable.value = mutable.value.copy(turns = emptyList(), pendingQuestion = null, failure = null)
        if (task?.isCompleted == false) cancel()
    }

    /** Ignore initial/unchanged notifications; never silently switch an established session. */
    fun onObservedIdentity(identity: OfflineQaSourceIdentity?) {
        observationVersion++
        observedIdentity = identity
        val expected = mutable.value.source ?: return
        if (identity != expected) invalidate()
    }

    /** Called by page lineage observer; fail closed until refresh verifies a new snapshot. */
    fun invalidate() {
        if (!owner.isActive || mutable.value.phase == OfflineQaSessionPhase.UNAVAILABLE) return
        val old = task
        val previousPhase = mutable.value.phase
        val token = ++generation
        mutable.value = OfflineQaSessionState(phase = OfflineQaSessionPhase.UNAVAILABLE, failure = OfflineQaFailureCode.SOURCE_CHANGED)
        // A cancellation waiter already owns the original cleanup; do not cancel that waiter.
        if (old != null && !old.isCompleted) {
            if (previousPhase != OfflineQaSessionPhase.CANCELLING) old.cancel()
            launchOwned(token) { old.join() }
        }
    }

    fun close() {
        ++generation
        mutable.value = OfflineQaSessionState(phase = OfflineQaSessionPhase.CLOSED)
        owner.cancel()
    }

    private suspend fun requireSource(source: OfflineQaSourceIdentity) {
        if (loadCurrent(recordingId).source != source) throw OfflineQaSourceException(OfflineQaFailureCode.SOURCE_CHANGED)
    }

    private fun isCurrent(token: Long): Boolean = owner.isActive && generation == token

    private fun launchOwned(token: Long, body: suspend () -> Unit) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                body()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: OfflineQaSourceException) {
                if (isCurrent(token)) mutable.value = OfflineQaSessionState(
                    phase = OfflineQaSessionPhase.UNAVAILABLE, failure = error.code,
                )
            } catch (_: Exception) {
                if (isCurrent(token)) mutable.value = OfflineQaSessionState(
                    phase = OfflineQaSessionPhase.UNAVAILABLE, failure = OfflineQaFailureCode.GENERATION_FAILED,
                )
            }
        }
        task = job
        job.start()
    }

    companion object { const val MAX_DISPLAY_TURNS = 20 }
}
