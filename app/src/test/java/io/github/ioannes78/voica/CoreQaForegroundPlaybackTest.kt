package io.github.ioannes78.voica

import io.github.ioannes78.voica.audio.PlaybackController
import io.github.ioannes78.voica.audio.PlaybackSnapshot
import io.github.ioannes78.voica.audio.PlaybackState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CoreQaForegroundPlaybackTest {
    private class FakeController(
        private val loadGate: suspend () -> Unit = {},
        private val valid: Boolean = true,
        private val failRelease: Boolean = false,
    ) : PlaybackController {
        override val snapshot = MutableStateFlow(PlaybackSnapshot())
        override val stateFlow = MutableStateFlow(PlaybackState.IDLE)
        override val positionFlow = MutableStateFlow(0L)
        var playCalls = 0
        var releaseCalls = 0
        val seeks = mutableListOf<Long>()
        override suspend fun load(recordingId: String) {
            loadGate()
            snapshot.value = PlaybackSnapshot(
                recordingId = recordingId,
                sourceAssetId = if (valid) "asset-$recordingId" else null,
                durationSampleCount = if (valid) 16000L else 0L,
                state = if (valid) PlaybackState.READY else PlaybackState.ERROR,
            )
        }
        override suspend fun play() {
            playCalls++
            snapshot.value = snapshot.value.copy(state = PlaybackState.PLAYING)
        }
        override suspend fun pause() {
            snapshot.value = snapshot.value.copy(state = PlaybackState.PAUSED)
        }
        override suspend fun seekToSample(sampleIndex: Long) {
            seeks.add(sampleIndex)
            snapshot.value = snapshot.value.copy(positionSampleIndex = sampleIndex)
        }
        override suspend fun setSpeed(speed: Float) {
            snapshot.value = snapshot.value.copy(speed = speed)
        }
        override suspend fun unload() { snapshot.value = PlaybackSnapshot() }
        override suspend fun release() {
            releaseCalls++
            check(!failRelease) { "injected release failure" }
            snapshot.value = PlaybackSnapshot(state = PlaybackState.RELEASED)
        }
    }

    @Test fun attachSelectionAndResumeNeverCreateOwnerAndExplicitPlayReopensAfterRelease() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            var prepared = 0
            val engines = mutableListOf<FakeController>()
            val player = CoreQaForegroundPlayback(scope, { prepared++; true }, { true }) {
                FakeController().also(engines::add)
            }
            val owner = Any()
            player.enter(owner, "a")
            assertEquals(0, prepared)
            assertTrue(engines.isEmpty())
            player.play(owner, "a")!!.join()
            assertEquals(1, engines.single().playCalls)
            player.pause(owner, "a")!!.join()
            assertEquals(PlaybackState.PAUSED, engines.single().snapshot.value.state)
            player.seek(owner, "a", 99999L)!!.join()
            assertEquals(listOf(16000L), engines.single().seeks)
            player.speed(owner, "a", 1.5f)!!.join()
            assertEquals(1.5f, engines.single().snapshot.value.speed, 0f)
            player.leave(owner)!!.join()
            assertEquals(1, engines.single().releaseCalls)
            player.enter(owner, "a")
            assertEquals(1, engines.size)
            assertEquals(1, prepared)
            player.play(owner, "a")!!.join()
            assertEquals(2, engines.size)
            player.stop(owner, "a")!!.join()
            assertEquals(1, engines.last().releaseCalls)
        } finally { scope.cancel() }
    }

    @Test fun evidenceSeekRequiresLoadedExactAssetWithoutStartingPlayback() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val engine = FakeController()
            var created = 0
            var rejected = 0
            val player = CoreQaForegroundPlayback(scope, { true }, { true }) { created++; engine }
            val owner = Any()
            val anchor = io.github.ioannes78.voica.database.CurrentCanonicalSegmentSeek("asset-a", 16000L, 100L)
            player.enter(owner, "a")
            player.seekCurrentEvidence(owner, "a", { anchor }, { rejected++ })!!.join()
            assertEquals(0, created)
            assertEquals(1, rejected)
            player.play(owner, "a")!!.join()
            player.pause(owner, "a")!!.join()
            player.seekCurrentEvidence(owner, "a", { anchor.copy(assetId = "other") }, { rejected++ })!!.join()
            player.seekCurrentEvidence(owner, "a", { anchor.copy(totalSampleCount = 17000L) }, { rejected++ })!!.join()
            assertEquals(3, rejected)
            assertTrue(engine.seeks.isEmpty())
            player.seekCurrentEvidence(owner, "a", { anchor }, { rejected++ })!!.join()
            assertEquals(listOf(100L), engine.seeks)
            assertEquals(1, engine.playCalls)
            player.leave(owner)!!.join()
            assertNull(player.seekCurrentEvidence(owner, "a", { anchor }, { rejected++ }))
        } finally { scope.cancel() }
    }

    @Test fun evidenceSeekRechecksLatestRequestAfterSuspendingRecordingValidation() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val finalValidationStarted = CompletableDeferred<Unit>()
        val finishValidation = CompletableDeferred<Unit>()
        try {
            // A broken rendezvous must fail this regression, not indefinitely block the whole PR gate.
            withTimeout(10_000L) {
                val engine = FakeController()
                var holdFinalValidation = false
                var rejected = 0
                val player = CoreQaForegroundPlayback(scope, { true }, {
                    if (holdFinalValidation) {
                        holdFinalValidation = false
                        finalValidationStarted.complete(Unit)
                        finishValidation.await()
                    }
                    true
                }) { engine }
                val owner = Any()
                val anchor = io.github.ioannes78.voica.database.CurrentCanonicalSegmentSeek("asset-a", 16000L, 100L)
                player.enter(owner, "a")
                player.play(owner, "a")!!.join()
                player.pause(owner, "a")!!.join()
                assertEquals(PlaybackState.PAUSED, engine.snapshot.value.state)
                assertEquals(anchor.assetId, engine.snapshot.value.sourceAssetId)
                val older = player.seekCurrentEvidence(owner, "a", {
                    // The command's initial recording check has finished. Suspend its final check.
                    holdFinalValidation = true
                    anchor
                }, { rejected++ })!!
                older.invokeOnCompletion {
                    if (!finalValidationStarted.isCompleted) {
                        finalValidationStarted.completeExceptionally(
                            AssertionError("older seek ended before reaching final recording validation", it)
                        )
                    }
                }
                finalValidationStarted.await()
                val newer = player.seekCurrentEvidence(owner, "a", { anchor.copy(startSampleIndex = 200L) },
                    { rejected++ })!!
                finishValidation.complete(Unit)
                older.join()
                newer.join()
                assertEquals(listOf(200L), engine.seeks)
                assertEquals(0, rejected)
                assertEquals(1, engine.playCalls)
                player.leave(owner)!!.join()
            }
        } finally {
            finishValidation.complete(Unit)
            scope.cancel()
        }
    }

    @Test fun versionSelectionSerializesWithEvidenceSeekWithoutAlteringPlayback() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        try {
            withTimeout(10_000L) {
                val engine = FakeController()
                val player = CoreQaForegroundPlayback(scope, { true }, { true }) { engine }
                val owner = Any()
                player.enter(owner, "a")
                player.play(owner, "a")!!.join()
                player.pause(owner, "a")!!.join()
                var selectedVersion = "old"
                val selecting = async {
                    player.selectContentVersion(owner, "a") {
                        started.complete(Unit)
                        finish.await()
                        selectedVersion = "new"
                        true
                    }
                }
                started.await()
                val seek = player.seekCurrentEvidence(owner, "a", {
                    assertEquals("new", selectedVersion)
                    io.github.ioannes78.voica.database.CurrentCanonicalSegmentSeek("asset-a", 16000L, 200L)
                }, { fail("current evidence unexpectedly rejected") })!!
                kotlinx.coroutines.yield()
                assertTrue(engine.seeks.isEmpty())
                finish.complete(Unit)
                assertTrue(selecting.await())
                seek.join()
                assertEquals(listOf(200L), engine.seeks)
                assertEquals(1, engine.playCalls)
                assertEquals(PlaybackState.PAUSED, engine.snapshot.value.state)
                assertFalse(player.selectContentVersion(Any(), "a") { fail("obsolete owner admitted"); true })
                player.leave(owner)!!.join()
            }
        } finally {
            finish.complete(Unit)
            scope.cancel()
        }
    }

    @Test fun backgroundDuringDelayedPreparationNeverCreatesOrStartsOwner() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            var created = 0
            val player = CoreQaForegroundPlayback(scope, {
                started.complete(Unit)
                // Model a converter that finishes despite cancellation.
                withContext(NonCancellable) { finish.await() }
                true
            }, { true }) { created++; FakeController() }
            val owner = Any()
            player.enter(owner, "a")
            val play = player.play(owner, "a")!!
            started.await()
            val close = player.leave(owner)!!
            finish.complete(Unit)
            play.join()
            close.join()
            assertEquals(0, created)
            assertEquals(PlaybackState.IDLE, player.snapshot.value.state)
            assertNull(player.play(owner, "a"))
        } finally { scope.cancel() }
    }

    @Test fun selectionDuringUncooperativeLoadClosesOldHandleBeforeNewStart() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val a = FakeController(loadGate = {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
            })
            val b = FakeController()
            var created = 0
            val player = CoreQaForegroundPlayback(scope, { true }, { true }) {
                if (created++ == 0) a else {
                    assertEquals(1, a.releaseCalls)
                    b
                }
            }
            val owner = Any()
            player.enter(owner, "a")
            val old = player.play(owner, "a")!!
            started.await()
            player.select(owner, "b")
            assertNull(player.play(owner, "a"))
            val replacement = player.play(owner, "b")!!
            finish.complete(Unit)
            old.join()
            replacement.join()
            assertEquals(0, a.playCalls)
            assertEquals(1, a.releaseCalls)
            assertEquals(1, b.playCalls)
            assertEquals("b", b.snapshot.value.recordingId)
            player.leave(owner)!!.join()
        } finally { scope.cancel() }
    }

    @Test fun deleteDuringDelayedLoadWaitsForReleaseAndCannotStartDeletedRecording() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            var active = true
            val controller = FakeController(loadGate = {
                started.complete(Unit)
                withContext(NonCancellable) { finish.await() }
            })
            val player = CoreQaForegroundPlayback(scope, { true }, { active }) { controller }
            val owner = Any()
            player.enter(owner, "a")
            val work = player.play(owner, "a")!!
            started.await()
            active = false
            // Deletion must not report complete while an old source can still open.
            val deleting = async {
                player.stopForDeletion("a")
                assertEquals(1, controller.releaseCalls)
            }
            kotlinx.coroutines.yield()
            assertFalse(deleting.isCompleted)
            finish.complete(Unit)
            work.join()
            deleting.await()
            assertEquals(0, controller.playCalls)
            assertNull(player.play(owner, "a"))
        } finally { scope.cancel() }
    }

    @Test fun deletingPlayingTargetDoesNotUnloadDifferentRecordingOrPermitOldOwner() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val controller = FakeController()
            val player = CoreQaForegroundPlayback(scope, { true }, { true }) { controller }
            val owner = Any()
            val obsolete = Any()
            player.enter(obsolete, "a")
            player.enter(owner, "b")
            assertNull(player.play(obsolete, "a"))
            assertNull(player.leave(obsolete))
            player.play(owner, "b")!!.join()
            player.stopForDeletion("a")
            assertEquals(0, controller.releaseCalls)
            player.stopForDeletion("b")
            assertEquals(1, controller.releaseCalls)
            assertNull(player.play(owner, "b"))
        } finally { scope.cancel() }
    }

    @Test fun queuedSeekLatestWinsWhileLoadIsPending() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val started = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val controller = FakeController(loadGate = {
                started.complete(Unit)
                finish.await()
            })
            val player = CoreQaForegroundPlayback(scope, { true }, { true }) { controller }
            val owner = Any()
            player.enter(owner, "a")
            val work = player.play(owner, "a")!!
            started.await()
            val first = player.seek(owner, "a", 100L)!!
            val last = player.seek(owner, "a", 900L)!!
            finish.complete(Unit)
            work.join()
            first.join()
            last.join()
            assertEquals(listOf(900L), controller.seeks)
            player.leave(owner)!!.join()
            assertEquals(1, controller.releaseCalls)
        } finally { scope.cancel() }
    }

    @Test fun invalidOrInactiveSourceFailsBeforePlayAndReleaseFailurePreventsSecondOwner() = runBlocking {
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        try {
            val bad = FakeController(valid = false)
            val blocked = FakeController(failRelease = true)
            var created = 0
            val player = CoreQaForegroundPlayback(scope, { true }, { it != "missing" }) {
                if (created++ == 0) bad else blocked
            }
            val owner = Any()
            player.enter(owner, "missing")
            player.play(owner, "missing")!!.join()
            assertEquals(0, created)
            player.select(owner, "a")
            player.play(owner, "a")!!.join()
            assertEquals(0, bad.playCalls)
            assertEquals(1, bad.releaseCalls)
            player.play(owner, "a")!!.join()
            assertEquals(1, blocked.playCalls)
            player.stop(owner, "a")!!.join()
            player.select(owner, "b")
            player.play(owner, "b")!!.join()
            assertEquals(2, created)
            assertEquals(1, blocked.releaseCalls)
            assertEquals(PlaybackState.ERROR, player.snapshot.value.state)
        } finally { scope.cancel() }
    }
}
