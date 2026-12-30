package io.github.ioannes78.voica

import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CoreQaForegroundModelImportTest {
    private class FakeBackend : CoreQaModelImportBackend {
        @Volatile var presence = CoreQaQuarantinePresence.ABSENT
        val opens = AtomicInteger()
        val installs = AtomicInteger()
        @Volatile var installStatePresent = false
        var gate: (() -> Unit)? = null
        var ignoreCancellation = false
        override fun inspect() = presence
        override fun stage(source: CoreQaModelImportSource, cancellation: CoreQaImportCancellation,
            progress: (Long, Long) -> Unit): CoreQaQuarantineReceipt {
            source.open(cancellation).use {
                opens.incrementAndGet()
                assertEquals(1, it.read())
                progress(1, 1)
                gate?.invoke()
                if (!ignoreCancellation) cancellation.check()
            }
            presence = CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT
            return CoreQaQuarantineReceipt(1, "synthetic")
        }
        override fun discard() { presence = CoreQaQuarantinePresence.ABSENT }
        override fun hasLocalInstallState() = installStatePresent
        override fun installRetainedGemma(cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
            installs.incrementAndGet()
            error("test must never reach installation")
        }
    }
    private val source = CoreQaModelImportSource { ByteArrayInputStream(byteArrayOf(1)) }

    @Test fun explicitAdmissionAndRestartDoesNotTrustReceipt() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backend = FakeBackend()
        val owner = Any()
        val controller = CoreQaForegroundModelImport(scope, { backend }, { it === owner })
        try {
            assertNull(controller.stage(owner, source))
            withTimeout(5000) { controller.enter(owner)!!.join() }
            assertEquals(CoreQaModelImportPhase.EMPTY, controller.state.value.phase)
            assertEquals(0, backend.opens.get())
            assertNull(controller.stage(Any(), source))
            withTimeout(5000) { controller.stage(owner, source)!!.join() }
            assertEquals(CoreQaModelImportPhase.QUARANTINED, controller.state.value.phase)
            assertEquals(1, backend.opens.get())
            assertNull(controller.stage(owner, source))
            controller.leave(owner)
            withTimeout(5000) { controller.enter(owner)!!.join() }
            assertEquals(CoreQaModelImportPhase.UNTRUSTED, controller.state.value.phase)
            withTimeout(5000) { controller.discard(owner)!!.join() }
            assertEquals(CoreQaModelImportPhase.EMPTY, controller.state.value.phase)
        } finally { scope.cancel() }
    }

    @Test fun leavingWaitsForWorkerAndRejectsLateSuccess() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backend = FakeBackend()
        val owner = Any()
        val replacement = Any()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        backend.gate = {
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        }
        backend.ignoreCancellation = true
        val controller = CoreQaForegroundModelImport(scope, { backend }, { true })
        try {
            withTimeout(5000) { controller.enter(owner)!!.join() }
            val job = controller.stage(owner, source)!!
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertEquals(CoreQaModelImportPhase.VERIFYING, controller.state.value.phase)
            controller.leave(owner)
            assertEquals(CoreQaModelImportPhase.CANCELLING, controller.state.value.phase)
            assertNull(controller.enter(replacement))
            assertNull(controller.stage(replacement, source))
            assertNull(controller.refresh(replacement))
            assertNull(controller.discard(replacement))
            assertTrue(controller.state.value.busy)
            release.countDown()
            withTimeout(5000) { job.join() }
            assertEquals(CoreQaModelImportPhase.UNTRUSTED, controller.state.value.phase)
            assertFalse(controller.state.value.busy)
            assertEquals(1, backend.opens.get())
            withTimeout(5000) { controller.discard(replacement)!!.join() }
            assertEquals(CoreQaModelImportPhase.EMPTY, controller.state.value.phase)
            println("COREQA_FOREGROUND_IMPORT_HOST syntheticOnly=true explicitAdmission=true cancellationWait=true activation=false")
        } finally { release.countDown(); scope.cancel() }
    }

    @Test fun deniedPlaybackAdmissionNeverOpensSourceAndRequiresRefresh() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backend = FakeBackend()
        val owner = Any()
        val controller = CoreQaForegroundModelImport(scope, { backend }, { false })
        try {
            withTimeout(5000) { controller.enter(owner)!!.join() }
            withTimeout(5000) { controller.stage(owner, source)!!.join() }
            assertEquals(0, backend.opens.get())
            assertEquals(CoreQaModelImportPhase.UNSAFE, controller.state.value.phase)
            assertNull(controller.stage(owner, source))
            withTimeout(5000) { controller.refresh(owner)!!.join() }
            assertEquals(CoreQaModelImportPhase.EMPTY, controller.state.value.phase)
        } finally { scope.cancel() }
    }

    @Test fun realInstallGateDeniedAndExistingInstallStatePreserved() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val backend = FakeBackend().apply { presence = CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT }
        val owner = Any()
        val controller = CoreQaForegroundModelImport(scope, { backend }, { true },
            allowInstall = { CoreQaPolicy.allowsProductModelInstallation(CoreQaPolicy.PACKAGE) })
        try {
            assertFalse(CoreQaPolicy.allowsProductModelInstallation(CoreQaPolicy.PACKAGE))
            withTimeout(5000) { controller.enter(owner)!!.join() }
            assertEquals(CoreQaModelImportPhase.UNTRUSTED, controller.state.value.phase)
            assertNull(controller.install(owner))
            assertEquals(0, backend.installs.get())
            backend.installStatePresent = true
            withTimeout(5000) { controller.refresh(owner)!!.join() }
            assertEquals(CoreQaModelImportPhase.INSTALL_REVIEW_REQUIRED, controller.state.value.phase)
            assertNull(controller.install(owner))
            assertNull(controller.discard(owner))
            assertNull(controller.stage(owner, source))
            assertEquals(0, backend.installs.get())
            assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, backend.presence)
        } finally { scope.cancel() }
    }

    @Test fun actualSpeechReadAndInstallAreIndependentlyDenied() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val owner = Any()
        val backend = FakeBackend()
        val sourceCalls = AtomicInteger()
        val controller = CoreQaForegroundModelImport(scope, { backend }, { true },
            allowInstall = { CoreQaPolicy.allowsProductModelInstallation(CoreQaPolicy.PACKAGE) },
            allowSpeechImport = { CoreQaPolicy.allowsProductSpeechImport(CoreQaPolicy.PACKAGE) })
        try {
            assertFalse(CoreQaPolicy.allowsProductSpeechImport(CoreQaPolicy.PACKAGE))
            assertFalse(CoreQaPolicy.allowsProductModelInstallation(CoreQaPolicy.PACKAGE))
            withTimeout(5000) { controller.enter(owner)!!.join() }
            assertNull(controller.stageSpeech(owner, "speech-test", CoreQaModelImportSource {
                sourceCalls.incrementAndGet()
                error("actual source must remain closed")
            }))
            assertNull(controller.reviewSpeech(owner, "speech-test"))
            assertNull(controller.installSpeech(owner, "speech-test"))
            assertEquals(0, sourceCalls.get())
            assertEquals(CoreQaModelImportPhase.EMPTY, controller.state.value.phase)
            assertEquals(0, backend.installs.get())
        } finally { scope.cancel() }
    }

    @Test fun lateCancellationRegistrationNotifiesExactlyOnce() {
        val token = CoreQaImportCancellation()
        val calls = AtomicInteger()
        token.cancel()
        token.attachCancellation { calls.incrementAndGet() }.use {
            token.cancel()
            assertEquals(1, calls.get())
            assertTrue(runCatching { token.check() }.isFailure)
        }
    }

    @Test fun onlyExactCoreQaLocalDocumentAuthoritiesAllowed() {
        val qa = "io.github.ioannes78.voica.coreqa"
        assertTrue(CoreQaPolicy.allowsModelDocument(qa, "content", "com.android.externalstorage.documents"))
        assertTrue(CoreQaPolicy.allowsModelDocument(qa, "content", "com.android.providers.downloads.documents"))
        assertFalse(CoreQaPolicy.allowsModelDocument(qa, "content", "com.google.android.apps.docs.storage"))
        assertFalse(CoreQaPolicy.allowsModelDocument(qa, "file", "com.android.externalstorage.documents"))
        assertFalse(CoreQaPolicy.allowsModelDocument("io.github.ioannes78.voica.qa", "content", "com.android.externalstorage.documents"))
        assertFalse(CoreQaPolicy.allowsModelDocument(qa, "content", null))
    }
}
