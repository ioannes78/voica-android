package io.github.ioannes78.voica

import io.github.ioannes78.voica.audio.PlaybackController
import io.github.ioannes78.voica.audio.PlaybackError
import io.github.ioannes78.voica.audio.PlaybackErrorCategory
import io.github.ioannes78.voica.audio.PlaybackErrorCode
import io.github.ioannes78.voica.audio.PlaybackSnapshot
import io.github.ioannes78.voica.audio.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * CoreQA-only frontend admission. All calls and [scope] are confined to Main.immediate
 * (or one serial host-test dispatcher). The real controller remains the sole audio owner.
 * No controller creation or canonical conversion occurs on attach/select/resume.
 */
internal class CoreQaForegroundPlayback(
    private val scope: CoroutineScope,
    private val prepareWav: suspend (String) -> Boolean,
    private val recordingActive: suspend (String) -> Boolean,
    private val createController: () -> PlaybackController,
) {
    private data class Slot(
        val epoch: Long,
        val recordingId: String,
        val controller: PlaybackController,
        var observer: Job? = null,
    )

    private val serial = Mutex()
    private val operations = mutableSetOf<Job>()
    private var owner: Any? = null
    private var selected: String? = null
    private var epoch = 0L
    private var latestSeek = 0L
    private var slot: Slot? = null
    private var cleanupFailed = false
    private val mutableSnapshot = MutableStateFlow(PlaybackSnapshot())
    val snapshot = mutableSnapshot.asStateFlow()

    fun enter(activity: Any, recordingId: String?) {
        if (owner === activity && selected == recordingId) return
        invalidate()
        owner = activity
        selected = recordingId
    }

    fun select(activity: Any, recordingId: String?) {
        if (owner !== activity || selected == recordingId) return
        invalidate()
        selected = recordingId
    }

    fun leave(activity: Any): Job? {
        if (owner !== activity) return null
        val cleanup = invalidate()
        owner = null
        selected = null
        return cleanup
    }

    fun stop(activity: Any, recordingId: String): Job? =
        if (owner === activity && selected == recordingId) invalidate() else null

    // Invalidating is synchronous, before cancellation or any suspending cleanup.
    private fun invalidate(): Job {
        val invalidated = epoch++
        operations.toList().forEach { it.cancel() }
        operations.clear()
        mutableSnapshot.value = if (cleanupFailed) cleanupError() else PlaybackSnapshot()
        return scope.launch {
            serial.withLock {
                if (slot?.epoch?.let { it <= invalidated } == true) {
                    releaseLocked()
                }
            }
        }
    }

    /** Called on the same dispatcher after Room marks the recording DELETING.
     * Return only after the target's current or pending source has been released.
     */
    suspend fun stopForDeletion(recordingId: String) {
        if (selected == recordingId) {
            val cleanup = invalidate()
            selected = null
            cleanup.join()
        }
        serial.withLock {
            if (slot?.recordingId == recordingId) {
                check(releaseLocked()) { "CoreQA playback cleanup failed" }
            }
            check(!cleanupFailed) { "CoreQA playback owner cleanup not established" }
        }
    }

    /** Model staging may start only after the foreground library player is fully released. */
    suspend fun releaseForModelImport(activity: Any): Boolean {
        if (owner !== activity || selected != null || cleanupFailed) return false
        return serial.withLock {
            owner === activity && selected == null && !cleanupFailed && releaseLocked()
        }
    }

    private fun current(requestEpoch: Long, recordingId: String): Boolean =
        owner != null && epoch == requestEpoch && selected == recordingId && !cleanupFailed

    private suspend fun stillActive(requestEpoch: Long, recordingId: String): Boolean =
        current(requestEpoch, recordingId) && recordingActive(recordingId) &&
            current(requestEpoch, recordingId)

    // Every command owns one serial transaction, including prepare/load/play.
    // Stale commands are cancelled but also explicitly checked after suspension.
    private fun command(
        activity: Any,
        recordingId: String,
        block: suspend (Long) -> Unit,
    ): Job? {
        if (owner !== activity || selected != recordingId) return null
        val requestEpoch = epoch
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                serial.withLock {
                    if (!current(requestEpoch, recordingId)) return@withLock
                    try {
                        if (!stillActive(requestEpoch, recordingId)) {
                            if (slot?.recordingId == recordingId) releaseLocked()
                            if (current(requestEpoch, recordingId)) sourceError(recordingId)
                            return@withLock
                        }
                        block(requestEpoch)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (slot?.epoch == requestEpoch) releaseLocked()
                        if (current(requestEpoch, recordingId)) sourceError(recordingId)
                    } finally {
                        if (!current(requestEpoch, recordingId) &&
                            slot?.epoch == requestEpoch
                        ) {
                            releaseLocked()
                        }
                    }
                }
            } finally {
                operations.remove(job)
            }
        }
        operations.add(job)
        job.start()
        return job
    }

    fun play(activity: Any, recordingId: String): Job? =
        command(activity, recordingId) { requestEpoch ->
            val prior = slot
            if (prior == null || prior.epoch != requestEpoch ||
                prior.recordingId != recordingId ||
                prior.controller.snapshot.value.state == PlaybackState.ERROR
            ) {
                if (!releaseLocked()) return@command
                mutableSnapshot.value = PlaybackSnapshot(
                    recordingId = recordingId, state = PlaybackState.PREPARING,
                )
                if (!prepareWav(recordingId)) {
                    if (current(requestEpoch, recordingId)) sourceError(recordingId)
                    return@command
                }
                currentCoroutineContext().ensureActive()
                if (!stillActive(requestEpoch, recordingId)) {
                    if (current(requestEpoch, recordingId)) sourceError(recordingId)
                    return@command
                }
                val controller = try {
                    createController()
                } catch (_: Exception) {
                    // Constructor may have acquired platform resources; never retry
                    // a partially constructed owner in the same process.
                    cleanupFailed = true
                    mutableSnapshot.value = cleanupError()
                    return@command
                }
                val created = Slot(requestEpoch, recordingId, controller)
                slot = created
                created.controller.load(recordingId)
                currentCoroutineContext().ensureActive()
                if (!stillActive(requestEpoch, recordingId)) {
                    releaseLocked()
                    if (current(requestEpoch, recordingId)) sourceError(recordingId)
                    return@command
                }
                val loaded = created.controller.snapshot.value
                if (loaded.recordingId != recordingId ||
                    loaded.sourceAssetId == null || loaded.durationSampleCount <= 0L ||
                    loaded.state != PlaybackState.READY
                ) {
                    releaseLocked()
                    if (current(requestEpoch, recordingId)) sourceError(recordingId)
                    return@command
                }
                created.observer = scope.launch {
                    created.controller.snapshot.collect { value ->
                        if (current(requestEpoch, recordingId) && slot === created) {
                            mutableSnapshot.value = value
                        }
                    }
                }
            }
            val active = slot ?: return@command
            if (active.epoch != requestEpoch || !stillActive(requestEpoch, recordingId)) {
                releaseLocked()
                return@command
            }
            currentCoroutineContext().ensureActive()
            active.controller.play()
            if (current(requestEpoch, recordingId)) {
                mutableSnapshot.value = active.controller.snapshot.value
            }
        }

    fun pause(activity: Any, recordingId: String): Job? =
        command(activity, recordingId) { requestEpoch ->
            slot?.takeIf { it.epoch == requestEpoch && it.recordingId == recordingId }
                ?.controller?.pause()
        }

    fun seek(activity: Any, recordingId: String, sample: Long): Job? {
        if (owner !== activity || selected != recordingId) return null
        val request = ++latestSeek
        return command(activity, recordingId) { requestEpoch ->
            if (request == latestSeek) {
                val target = slot?.takeIf { it.epoch == requestEpoch && it.recordingId == recordingId }
                target?.controller?.let { controller ->
                    controller.seekToSample(sample.coerceIn(0L, controller.snapshot.value.durationSampleCount))
                }
            }
        }
    }

    /** Version selection and evidence seeking share this serial owner; a
     * selection must not change the Room binding between seek validation and
     * seek dispatch. Does not load, start, stop, or seek the audio controller. */
    suspend fun selectContentVersion(
        activity: Any, recordingId: String, select: suspend () -> Boolean,
    ): Boolean {
        if (owner !== activity || selected != recordingId) return false
        val requestEpoch = epoch
        return serial.withLock {
            if (owner !== activity || !stillActive(requestEpoch, recordingId)) return@withLock false
            currentCoroutineContext().ensureActive()
            select()
        }
    }

    /** Explicit evidence seek only on an already-loaded exact canonical asset. No prepare/play. */
    fun seekCurrentEvidence(
        activity: Any, recordingId: String,
        resolve: suspend () -> io.github.ioannes78.voica.database.CurrentCanonicalSegmentSeek?,
        onRejected: () -> Unit,
    ): Job? {
        if (owner !== activity || selected != recordingId) return null
        val request = ++latestSeek
        return command(activity, recordingId) { requestEpoch ->
            val target = slot?.takeIf { it.epoch == requestEpoch && it.recordingId == recordingId }
            val anchor = if (target != null) resolve() else null
            // Recheck the request generation after the final suspension: a newer seek may have arrived during Room validation.
            if (!stillActive(requestEpoch, recordingId) || request != latestSeek) return@command
            val snapshot = target?.controller?.snapshot?.value
            if (anchor == null || snapshot == null || snapshot.recordingId != recordingId ||
                snapshot.sourceAssetId != anchor.assetId || snapshot.durationSampleCount != anchor.totalSampleCount ||
                anchor.startSampleIndex !in 0L until anchor.totalSampleCount ||
                snapshot.state !in setOf(PlaybackState.READY, PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.COMPLETED)) {
                onRejected()
                return@command
            }
            checkNotNull(target).controller.seekToSample(anchor.startSampleIndex)
        }
    }

    fun speed(activity: Any, recordingId: String, speed: Float): Job? =
        command(activity, recordingId) { requestEpoch ->
            if (speed in setOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f)) {
                slot?.takeIf { it.epoch == requestEpoch && it.recordingId == recordingId }
                    ?.controller?.setSpeed(speed)
            }
        }

    /** Retain a failed owner and do not admit another owner if cleanup throws. */
    private suspend fun releaseLocked(): Boolean = withContext(NonCancellable) {
        if (cleanupFailed) return@withContext false
        val active = slot ?: return@withContext true
        active.observer?.cancel()
        try {
            active.controller.release()
            slot = null
            true
        } catch (_: Exception) {
            cleanupFailed = true
            mutableSnapshot.value = cleanupError()
            false
        }
    }

    private fun cleanupError() = PlaybackSnapshot(
        state = PlaybackState.ERROR,
        error = PlaybackError(PlaybackErrorCode.INTERNAL_STATE_ERROR,
            PlaybackErrorCategory.INTERNAL, recoverable = false),
    )

    private fun sourceError(recordingId: String) {
        mutableSnapshot.value = PlaybackSnapshot(
            recordingId = recordingId, state = PlaybackState.ERROR,
            error = PlaybackError(PlaybackErrorCode.SOURCE_NOT_AVAILABLE,
                PlaybackErrorCategory.SOURCE, recoverable = true),
        )
    }
}
