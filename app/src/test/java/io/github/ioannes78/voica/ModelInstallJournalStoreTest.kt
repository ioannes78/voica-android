package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.LocalModelConfirmationState
import io.github.ioannes78.voica.model.ModelStorage
import io.github.ioannes78.voica.model.ModelCapabilities
import io.github.ioannes78.voica.model.ModelDescriptor
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import io.github.ioannes78.voica.model.ModelFileDescriptor
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelPackageFormat
import io.github.ioannes78.voica.model.ModelSourceType
import io.github.ioannes78.voica.model.RedistributionPolicy
import io.github.ioannes78.voica.model.modelInstallPackagePartName
import io.github.ioannes78.voica.model.modelInstallStagingDirectoryName
import io.github.ioannes78.voica.model.ModelUseRegistry
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ModelInstallJournalStoreTest {
    private val root = Files.createTempDirectory("voica-model-install-journal").toFile()
    private var now = 1_000L
    private val store = ModelInstallJournalStore(root) { now++ }

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun roundTripPreservesFrozenCandidateAndExecutionState() {
        val snapshot = snapshot()
        val initial =
            store.newRecord(
                operationId = "op-1",
                snapshot = snapshot,
                origin = ModelInstallOrigin.MANUAL,
            )
        val written =
            store.write(
                initial.copy(
                    phase = ModelInstallPhase.DOWNLOAD,
                    downloadedBytes = 4L,
                    executorKind = ModelInstallExecutorKind.UIDT,
                    executorGeneration = 3L,
                    attempt = 2,
                ),
            )

        val restored = store.read("op-1")!!

        assertEquals(written, restored)
        assertEquals(snapshot, restored.snapshot)
        assertEquals("https://example.invalid/model.bin", restored.snapshot.descriptor.downloadUrl)
        assertEquals(4L, restored.downloadedBytes)
        assertEquals(3L, restored.executorGeneration)
    }

    @Test
    fun activeJournalProtectsItsPartAndStagingButReadyDoesNot() {
        val snapshot = snapshot()
        val record =
            store.write(
                store.newRecord(
                    operationId = "op-2",
                    snapshot = snapshot,
                    origin = ModelInstallOrigin.AUTO_SMALL,
                ).copy(phase = ModelInstallPhase.EXTRACT),
            )

        val activeProtection = store.transientProtection()
        assertTrue(
            modelInstallPackagePartName(snapshot) in activeProtection.packagePartNames,
        )
        assertTrue(
            modelInstallStagingDirectoryName(snapshot) in activeProtection.stagingDirectoryNames,
        )

        store.write(record.copy(phase = ModelInstallPhase.READY))
        val terminalProtection = store.transientProtection()
        assertFalse(
            modelInstallPackagePartName(snapshot) in terminalProtection.packagePartNames,
        )
        assertFalse(
            modelInstallStagingDirectoryName(snapshot) in terminalProtection.stagingDirectoryNames,
        )
    }

    @Test
    fun corruptJournalDoesNotCrashDirectoryReconciliation() {
        root.resolve("broken.properties").writeText("not=a-valid-journal\n")

        assertTrue(store.readAll().isEmpty())
        assertNull(store.activeForModel("vad"))
    }

    @Test
    fun latestWriteAtomicallyReplacesPreviousState() {
        val initial =
            store.write(
                store.newRecord(
                    operationId = "op-3",
                    snapshot = snapshot(),
                    origin = ModelInstallOrigin.MANUAL,
                ),
            )
        store.write(
            initial.copy(
                phase = ModelInstallPhase.FAILED_RECOVERABLE,
                downloadedBytes = 7L,
                requiresUserResume = true,
                lastFailureCode = "NETWORK",
            ),
        )

        val restored = store.read("op-3")!!
        assertEquals(ModelInstallPhase.FAILED_RECOVERABLE, restored.phase)
        assertEquals(7L, restored.downloadedBytes)
        assertTrue(restored.requiresUserResume)
        assertEquals("NETWORK", restored.lastFailureCode)
    }

    @Test
    fun localProductJournalReopensAndAdvancesOnlyVerifiedMilestones() {
        val inventory = mapOf("vad" to snapshot())
        val intent = store.beginLocalProductInstall(inventory, "vad") {}
        val reopened = ModelInstallJournalStore(root) { now++ }
        assertEquals(listOf(intent), reopened.readLocalProductInstallRecords(inventory))
        val extracting = reopened.advanceLocalProductInstall(inventory, intent, ModelInstallPhase.EXTRACT) {}
        assertThrows(IllegalStateException::class.java) {
            reopened.advanceLocalProductInstall(inventory, intent, ModelInstallPhase.EXTRACT) {}
        }
        val staged = reopened.advanceLocalProductInstall(inventory, extracting, ModelInstallPhase.FILE_VERIFY) {}
        assertEquals(10L, staged.downloadedBytes)
        assertEquals(listOf(staged), store.readLocalProductInstallRecords(inventory))
        assertTrue(staged.phase.protectsTransientStorage)
        assertThrows(IllegalStateException::class.java) {
            store.advanceLocalProductInstall(inventory, staged, ModelInstallPhase.READY) {}
        }
        assertThrows(IllegalStateException::class.java) { store.beginLocalProductInstall(inventory, "vad") {} }
    }

    @Test
    fun localProductJournalCancellationPreservesStorageAndDeniesImplicitRetry() {
        val inventory = mapOf("vad" to snapshot())
        val intent = store.beginLocalProductInstall(inventory, "vad") {}
        val extracting = store.advanceLocalProductInstall(inventory, intent, ModelInstallPhase.EXTRACT) {}
        val interrupted = store.advanceLocalProductInstall(inventory, extracting,
            ModelInstallPhase.INTERRUPTED, userCancelled = true) {}
        assertTrue(interrupted.requiresUserResume)
        assertTrue(interrupted.cancelRequested)
        assertTrue(interrupted.phase.protectsTransientStorage)
        assertEquals(listOf(interrupted), ModelInstallJournalStore(root).readLocalProductInstallRecords(inventory))
        assertTrue(modelInstallStagingDirectoryName(interrupted.snapshot) in store.transientProtection().stagingDirectoryNames)
        assertThrows(IllegalStateException::class.java) {
            store.advanceLocalProductInstall(inventory, interrupted, ModelInstallPhase.EXTRACT) {}
        }
        assertThrows(IllegalStateException::class.java) { store.beginLocalProductInstall(inventory, "vad") {} }
    }

    @Test
    fun localProductJournalRejectsDuplicatePropertiesPinMismatchAndForeignRecords() {
        val inventory = mapOf("vad" to snapshot())
        val intent = store.beginLocalProductInstall(inventory, "vad") {}
        val journal = root.resolve(intent.operationId + ".properties")
        val original = journal.readBytes()
        assertThrows(IllegalStateException::class.java) {
            store.readLocalProductInstallRecords(mapOf("vad" to snapshot().copy(manifestDigest = "b".repeat(64))))
        }
        journal.appendText("\nphase=REQUESTED\n")
        assertThrows(IllegalStateException::class.java) { store.readLocalProductInstallRecords(inventory) }
        journal.writeBytes(original)
        root.resolve("foreign.properties").writeText("not=a-journal")
        assertThrows(IllegalStateException::class.java) { store.readLocalProductInstallRecords(inventory) }
        assertTrue(root.resolve("foreign.properties").exists())
        assertTrue(original.contentEquals(journal.readBytes()))
    }

    @Test
    fun localProductJournalPreservesAbandonedTempAndPriorCommittedBytes() {
        val inventory = mapOf("vad" to snapshot())
        val intent = store.beginLocalProductInstall(inventory, "vad") {}
        val journal = root.resolve(intent.operationId + ".properties")
        val original = journal.readBytes()
        var checks = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            store.advanceLocalProductInstall(inventory, intent, ModelInstallPhase.EXTRACT) {
                if (++checks == 3) throw java.util.concurrent.CancellationException()
            }
        }
        val temporary = root.resolve(intent.operationId + ".properties.tmp")
        assertTrue(temporary.isFile)
        assertTrue(original.contentEquals(journal.readBytes()))
        assertThrows(IllegalStateException::class.java) { store.readLocalProductInstallRecords(inventory) }
        assertThrows(IllegalStateException::class.java) { store.beginLocalProductInstall(inventory, "vad") {} }
        assertTrue(temporary.isFile)
    }

    @Test
    fun productInstallTransactionPromotesAndReopensWithoutActivation() {
        val candidate = localProductFixture()
        val owner = CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate)
        assertEquals(CoreQaProductInstallEvidence.NO_INTENT, owner.inspectUnconfirmedLocalProduct {})
        assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, owner.installUnconfirmedLocalProduct {})
        val reopened = CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate)
        assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, reopened.inspectUnconfirmedLocalProduct {})
        val models = root.resolve("models")
        val installed = models.resolve("installed/${candidate.descriptor.modelId}/2-v2")
        assertEquals("local-data", installed.resolve("model.onnx").readText())
        assertFalse(installed.resolve(".confirmed-good").exists())
        assertTrue(models.resolve("state").listFiles().orEmpty().isEmpty())
        assertTrue(models.resolve(".staging").listFiles().orEmpty().isEmpty())
        assertEquals("local-data", root.resolve("coreqa-model-quarantine/candidate.quarantine").readText())
        val record = ModelInstallJournalStore(root.resolve("model-install-journal"))
            .readLocalProductInstallRecords(mapOf(candidate.descriptor.modelId to candidate)).single()
        assertEquals(ModelInstallPhase.FILE_VERIFY, record.phase)
        assertThrows(IllegalStateException::class.java) { reopened.installUnconfirmedLocalProduct {} }
        // A marker/unknown file is not trusted just because the journal exists.
        installed.resolve(".confirmed-good").writeText("not a valid confirmation")
        assertEquals(CoreQaProductInstallEvidence.REVIEW_REQUIRED, reopened.inspectUnconfirmedLocalProduct {})
        assertTrue(installed.resolve(".confirmed-good").exists())
    }

    @Test
    fun productInstallTransactionCancellationKeepsSourceAndNeverResumes() {
        val candidate = localProductFixture()
        val owner = CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate)
        val partial = root.resolve("models/.staging/${candidate.descriptor.modelId}-2-v2/model.onnx")
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            owner.installUnconfirmedLocalProduct {
                if (partial.length() > 0L) throw java.util.concurrent.CancellationException()
            }
        }
        assertTrue(partial.exists())
        assertEquals("local-data", root.resolve("coreqa-model-quarantine/candidate.quarantine").readText())
        val record = ModelInstallJournalStore(root.resolve("model-install-journal"))
            .readLocalProductInstallRecords(mapOf(candidate.descriptor.modelId to candidate)).single()
        assertEquals(ModelInstallPhase.INTERRUPTED, record.phase)
        assertTrue(record.cancelRequested)
        assertEquals(CoreQaProductInstallEvidence.REVIEW_REQUIRED, owner.inspectUnconfirmedLocalProduct {})
        assertThrows(IllegalStateException::class.java) { owner.installUnconfirmedLocalProduct {} }
        assertTrue(partial.exists())
    }

    @Test
    fun productConfirmationAndActivationJournalRequireOrderedDiskEvidence() {
        val candidate = localProductFixture()
        val owner = CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate)
        owner.installUnconfirmedLocalProduct {}
        // Tiny fixture only: the disk/metadata primitives are not a runtime validation or consent.
        val inventory = mapOf(candidate.descriptor.modelId to candidate)
        val journal = ModelInstallJournalStore(root.resolve("model-install-journal"))
        val storage = ModelStorage(root.resolve("models"))
        val staged = journal.readLocalProductInstallRecords(inventory).single()
        assertEquals(LocalModelConfirmationState.UNCONFIRMED, storage.inspectLocalConfirmationState(candidate) {})
        assertThrows(IllegalStateException::class.java) {
            journal.advanceLocalProductConfirmationJournal(inventory, staged, ModelInstallPhase.READY, storage) {}
        }
        assertThrows(IllegalStateException::class.java) { storage.writeLocalActivationPointer(candidate) {} }
        val validating = journal.advanceLocalProductConfirmationJournal(inventory, staged,
            ModelInstallPhase.RUNTIME_VALIDATE, storage) {}
        assertThrows(IllegalStateException::class.java) {
            journal.advanceLocalProductConfirmationJournal(inventory, validating, ModelInstallPhase.ATOMIC_ACTIVATE, storage) {}
        }
        assertEquals(LocalModelConfirmationState.CONFIRMED, storage.writeLocalConfirmationMarker(candidate) {})
        assertNull(storage.activeDirectory(candidate.descriptor.modelId))
        assertEquals(LocalConfirmationJournalEvidence.CONFIRMED_PENDING_INTENT,
            journal.inspectLocalProductConfirmationJournal(inventory, candidate.descriptor.modelId, storage) {})
        val activating = journal.advanceLocalProductConfirmationJournal(inventory, validating,
            ModelInstallPhase.ATOMIC_ACTIVATE, storage) {}
        assertThrows(IllegalStateException::class.java) {
            journal.advanceLocalProductConfirmationJournal(inventory, activating, ModelInstallPhase.READY, storage) {}
        }
        assertEquals(LocalModelConfirmationState.POINTED, storage.writeLocalActivationPointer(candidate) {})
        assertEquals(ModelInstallPhase.ATOMIC_ACTIVATE, journal.readLocalProductInstallRecords(inventory).single().phase)
        assertEquals(LocalConfirmationJournalEvidence.POINTER_PENDING_READY,
            journal.inspectLocalProductConfirmationJournal(inventory, candidate.descriptor.modelId, storage) {})
        val ready = journal.advanceLocalProductConfirmationJournal(inventory, activating, ModelInstallPhase.READY, storage) {}
        assertEquals(listOf(ready), ModelInstallJournalStore(root.resolve("model-install-journal")).readLocalProductInstallRecords(inventory))
        assertEquals(ModelInstallPhase.READY, ready.phase)
        assertEquals(LocalConfirmationJournalEvidence.READY_DISK_MATCH,
            journal.inspectLocalProductConfirmationJournal(inventory, candidate.descriptor.modelId, storage) {})
        assertEquals(CoreQaProductInstallEvidence.REVIEW_REQUIRED, owner.inspectUnconfirmedLocalProduct {})
        assertEquals("local-data", root.resolve("coreqa-model-quarantine/candidate.quarantine").readText())
        assertThrows(IllegalStateException::class.java) { storage.writeLocalActivationPointer(candidate) {} }
    }

    @Test
    fun productConfirmationAndActivationRejectAbandonedTempWithoutCleanup() {
        val candidate = localProductFixture()
        CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate).installUnconfirmedLocalProduct {}
        val models = root.resolve("models")
        val markerTemp = models.resolve("installed/${candidate.descriptor.modelId}/2-v2/.confirmed-good.tmp")
        val storage = ModelStorage(models)
        var afterTemporary = false
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            storage.writeLocalConfirmationMarker(candidate) {
                if (markerTemp.isFile) {
                    afterTemporary = true
                    throw java.util.concurrent.CancellationException()
                }
            }
        }
        assertTrue(afterTemporary)
        assertTrue(markerTemp.isFile)
        assertFalse(markerTemp.resolveSibling(".confirmed-good").exists())
        assertThrows(IllegalStateException::class.java) { storage.inspectLocalConfirmationState(candidate) {} }
        assertThrows(IllegalStateException::class.java) { storage.writeLocalActivationPointer(candidate) {} }
        assertTrue(markerTemp.isFile)
        assertTrue(models.resolve("state").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun productModelEvidenceRequiresExactJournalAndInstalledBytes() {
        val candidate = localProductFixture()
        CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate).installUnconfirmedLocalProduct {}
        val inventory = mapOf(candidate.descriptor.modelId to candidate)
        val reader = CoreQaProductModelEvidenceReader(inventory, root)
        fun readEvidence() = reader.withVerifiedProductModelEvidence(listOf(candidate.descriptor.modelId),
            { error("managed model must not open a builtin") }, {}) { it.getValue(candidate.descriptor.modelId) }
        assertEquals(CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED, readEvidence())
        val journal = ModelInstallJournalStore(root.resolve("model-install-journal"))
        val storage = ModelStorage(root.resolve("models"))
        val staged = journal.readLocalProductInstallRecords(inventory).single()
        val validating = journal.advanceLocalProductConfirmationJournal(inventory, staged,
            ModelInstallPhase.RUNTIME_VALIDATE, storage) {}
        assertThrows(IllegalStateException::class.java) { readEvidence() }
        storage.writeLocalConfirmationMarker(candidate) {}
        val activating = journal.advanceLocalProductConfirmationJournal(inventory, validating,
            ModelInstallPhase.ATOMIC_ACTIVATE, storage) {}
        storage.writeLocalActivationPointer(candidate) {}
        // Active pointer alone must not be treated as durable readiness.
        assertThrows(IllegalStateException::class.java) { readEvidence() }
        journal.advanceLocalProductConfirmationJournal(inventory, activating, ModelInstallPhase.READY, storage) {}
        assertEquals(CoreQaRuntimeModelEvidence.VERIFIED_READY, readEvidence())
        val installed = root.resolve("models/installed/${candidate.descriptor.modelId}/2-v2/model.onnx")
        installed.writeText("tampered!!")
        assertThrows(IllegalStateException::class.java) { readEvidence() }
        assertTrue(installed.exists())
        assertTrue(root.resolve("coreqa-model-quarantine/candidate.quarantine").exists())
    }

    @Test
    fun protectedReadyModelBindingRequiresExactSnapshotAndDurableReady() {
        val candidate = localProductFixture()
        CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate).installUnconfirmedLocalProduct {}
        val model = candidate.descriptor
        val inventory = mapOf(model.modelId to candidate)
        val reader = CoreQaProductModelEvidenceReader(inventory, root)
        val registry = ModelUseRegistry()
        fun acquire() = reader.acquireVerifiedProductModelUse(listOf(model.modelId),
            { error("managed model") }, {}, registry)

        acquire().use { scope ->
            assertThrows(IllegalStateException::class.java) {
                scope.requireExactReadyModelBinding(listOf(candidate))
            }
        }
        val journal = ModelInstallJournalStore(root.resolve("model-install-journal"))
        val storage = ModelStorage(root.resolve("models"))
        val staged = journal.readLocalProductInstallRecords(inventory).single()
        val validating = journal.advanceLocalProductConfirmationJournal(inventory, staged,
            ModelInstallPhase.RUNTIME_VALIDATE, storage) {}
        storage.writeLocalConfirmationMarker(candidate) {}
        val activating = journal.advanceLocalProductConfirmationJournal(inventory, validating,
            ModelInstallPhase.ATOMIC_ACTIVATE, storage) {}
        storage.writeLocalActivationPointer(candidate) {}
        assertThrows(IllegalStateException::class.java) { acquire().close() }
        journal.advanceLocalProductConfirmationJournal(inventory, activating, ModelInstallPhase.READY, storage) {}

        val scope = acquire()
        scope.use {
            assertTrue(registry.isInUse(model.modelId, model.version, model.revision))
            it.requireExactReadyModelBinding(listOf(candidate))
            assertThrows(IllegalStateException::class.java) {
                it.requireExactReadyModelBinding(listOf(candidate.copy(
                    descriptor = model.copy(revision = model.revision + 1L),
                )))
            }
            assertThrows(IllegalStateException::class.java) {
                it.requireExactReadyModelBinding(emptyList())
            }
        }
        assertFalse(registry.isInUse(model.modelId, model.version, model.revision))
        assertThrows(IllegalStateException::class.java) {
            scope.requireExactReadyModelBinding(listOf(candidate))
        }
    }

    @Test
    fun productBuiltinEvidenceHashesExactAssetAndDoesNotCreateModelStorage() {
        val payload = "local-data".toByteArray()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val original = snapshot()
        val builtin = original.copy(descriptor = original.descriptor.copy(
            sourceType = ModelSourceType.BUILTIN_WITH_OVERRIDE, builtinAssetPath = "models/test/model.onnx",
            files = original.descriptor.files.map { it.copy(sha256 = digest) },
        ))
        val reader = CoreQaProductModelEvidenceReader(mapOf(builtin.descriptor.modelId to builtin), root)
        val evidence = reader.withVerifiedProductModelEvidence(listOf(builtin.descriptor.modelId), { asset ->
            assertEquals("models/test/model.onnx", asset)
            payload.inputStream()
        }, {}) { it.getValue(builtin.descriptor.modelId) }
        assertEquals(CoreQaRuntimeModelEvidence.VERIFIED_BUILTIN, evidence)
        val registry = ModelUseRegistry()
        reader.acquireVerifiedProductModelUse(listOf(builtin.descriptor.modelId),
            { payload.inputStream() }, {}, registry).use { scope ->
            scope.requireExactReadyModelBinding(listOf(builtin))
            assertTrue(registry.isInUse(builtin.descriptor.modelId, builtin.descriptor.version, builtin.descriptor.revision))
        }
        assertFalse(registry.isInUse(builtin.descriptor.modelId, builtin.descriptor.version, builtin.descriptor.revision))
        assertThrows(IllegalStateException::class.java) {
            reader.withVerifiedProductModelEvidence(listOf(builtin.descriptor.modelId),
                { ByteArray(payload.size).inputStream() }, {}) { error("invalid asset must not publish evidence") }
        }
        assertFalse(root.resolve("models").exists())
        assertFalse(root.resolve("model-install-journal").exists())
        // An orphan journal directory cannot silently downgrade to builtin.
        assertTrue(root.resolve("model-install-journal").mkdir())
        assertThrows(IllegalStateException::class.java) {
            reader.withVerifiedProductModelEvidence(listOf(builtin.descriptor.modelId),
                { error("unresolved override must deny before asset open") }, {}) { it }
        }
    }

    @Test
    fun protectedProductModelUseSpansThreadsAndReleasesExactVersion() {
        val candidate = localProductFixture()
        CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate).installUnconfirmedLocalProduct {}
        val model = candidate.descriptor
        val reader = CoreQaProductModelEvidenceReader(mapOf(model.modelId to candidate), root)
        val arbiter = CoreQaProductHeavyArbiter()
        val request = CoreQaProductCpuRequest(CoreQaCpuTask.MODEL_VALIDATION, "fixture", listOf(model.modelId))
        val reservation = checkNotNull(arbiter.reserve(request))
        val protection = reader.acquireVerifiedProductModelUse(request.modelIds, { error("managed model") }, {},
            arbiter.modelUseRegistry)
        arbiter.attachProtection(reservation, protection)
        val scope = CoreQaProtectedCpuTask(arbiter, reservation, protection)
        val writer = CoreQaQuarantineWriter(root, checkNotNull(model.downloadSizeBytes), checkNotNull(model.packageSha256))
        val pool = Executors.newSingleThreadExecutor()
        try {
            assertTrue(arbiter.modelUseRegistry.isInUse(model.modelId, model.version, model.revision))
            assertFalse(scope.executionAllowed)
            assertNull(arbiter.reserve(request))
            assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY,
                pool.submit<CoreQaQuarantinePresence> { writer.inspect() }.get(5, TimeUnit.SECONDS))
            assertTrue(pool.submit<Boolean> {
                runCatching { reader.acquireVerifiedProductModelUse(request.modelIds,
                    { error("managed model") }, {}, ModelUseRegistry()).close() }.isFailure
            }.get(5, TimeUnit.SECONDS))
            pool.submit {
                scope.recordAttempt { fixed, evidence ->
                    assertEquals(request, fixed)
                    assertEquals(CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED, evidence.getValue(model.modelId))
                }
            }.get(5, TimeUnit.SECONDS)
            assertFalse(scope.cancelUnused())
            assertTrue(pool.submit<Boolean> { scope.complete(true) }.get(5, TimeUnit.SECONDS))
            assertFalse(arbiter.modelUseRegistry.isInUse(model.modelId, model.version, model.revision))
            assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, writer.inspect())
            reader.acquireVerifiedProductModelUse(request.modelIds, { error("managed model") }, {},
                arbiter.modelUseRegistry).close()
            assertTrue(arbiter.releaseUnused(checkNotNull(arbiter.reserve(request))))
        } finally {
            protection.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun protectedProductUncertainReleaseRetainsUsageAndDeniesAnyNewOwner() {
        // Isolated test-local scope: never poison the process-global real OS storage lock.
        val arbiter = CoreQaProductHeavyArbiter()
        val request = CoreQaProductCpuRequest(CoreQaCpuTask.MODEL_VALIDATION, "fixture", listOf("fixture"))
        val reservation = checkNotNull(arbiter.reserve(request))
        var storageReleased = false
        val storage = CoreQaProductStorageLease(root.toPath(), CoreQaQuarantinePresence.ABSENT) { storageReleased = true }
        val usage = arbiter.modelUseRegistry.acquire("fixture", "v1", 1L)
        val protection = CoreQaProtectedModelUse(storage, listOf(usage),
            mapOf("fixture" to CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED), emptyMap())
        arbiter.attachProtection(reservation, protection)
        val scope = CoreQaProtectedCpuTask(arbiter, reservation, protection)
        scope.recordAttempt { _, _ -> }
        assertFalse(scope.complete(false))
        assertFalse(scope.complete(true))
        assertFalse(scope.cancelUnused())
        assertFalse(storageReleased)
        assertTrue(arbiter.modelUseRegistry.isInUse("fixture", "v1", 1L))
        assertNull(arbiter.reserve(request))
    }

    @Test
    fun localSpeechPackagesImportSeparatelyAndCoexistInExistingStorage() {
        val first = localProductFixture()
        val second = first.copy(descriptor = first.descriptor.copy(modelId = "cq6-product-install-fixture-second"))
        val inventory = listOf(first, second).associateBy { it.descriptor.modelId }
        val cache = Files.createTempDirectory("voica-product-cache").toFile()
        try {
            fun owner(model: ModelDescriptorSnapshot) = CoreQaProductInstallTransaction.forLocalSpeechProductTestFixture(
                root, cache, inventory, model.descriptor.modelId)
            val one = owner(first)
            val two = owner(second)
            assertThrows(IllegalStateException::class.java) { one.installUnconfirmedLocalSpeechPackage {} }
            assertEquals(10L, one.importLocalSpeechPackage({ "local-data".byteInputStream() }, {}).bytes)
            assertFalse(root.resolve("models").exists())
            assertFalse(root.resolve("model-install-journal").exists())
            assertEquals(CoreQaProductInstallEvidence.NO_INTENT, one.inspectUnconfirmedLocalSpeechPackage {})
            assertThrows(IllegalStateException::class.java) {
                one.importLocalSpeechPackage({ error("must not open existing part") }, {})
            }
            assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, one.installUnconfirmedLocalSpeechPackage {})
            two.importLocalSpeechPackage({ "local-data".byteInputStream() }, {})
            assertEquals(CoreQaProductInstallEvidence.NO_INTENT, two.inspectUnconfirmedLocalSpeechPackage {})
            assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, two.installUnconfirmedLocalSpeechPackage {})
            assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, owner(first).inspectUnconfirmedLocalSpeechPackage {})
            assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, owner(second).inspectUnconfirmedLocalSpeechPackage {})
            val records = ModelInstallJournalStore(root.resolve("model-install-journal")).readLocalProductInstallRecords(inventory)
            assertEquals(2, records.size)
            assertTrue(records.all { it.phase == ModelInstallPhase.FILE_VERIFY })
            assertTrue(root.resolve("models/state").listFiles().orEmpty().isEmpty())
            val firstPart = cache.resolve("model-packages").resolve(modelInstallPackagePartName(first))
            val secondPart = cache.resolve("model-packages").resolve(modelInstallPackagePartName(second))
            assertEquals("local-data", firstPart.readText())
            assertEquals("local-data", secondPart.readText())
            val evidence = CoreQaProductModelEvidenceReader(inventory, root).withVerifiedProductModelEvidence(
                inventory.keys.toList(), { error("managed") }, {}) { it }
            assertEquals(setOf(CoreQaRuntimeModelEvidence.VERIFIED_UNCONFIRMED), evidence.values.toSet())
            // Cache eviction cannot cause data deletion or silent reinstall.
            assertTrue(firstPart.delete())
            assertEquals(CoreQaProductInstallEvidence.REVIEW_REQUIRED, owner(first).inspectUnconfirmedLocalSpeechPackage {})
            assertTrue(root.resolve("models/installed/${first.descriptor.modelId}/2-v2/model.onnx").isFile)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun localSpeechImportRejectsCorruptPartAndPreservesExistingModelOnConflict() {
        val first = localProductFixture()
        val second = first.copy(descriptor = first.descriptor.copy(modelId = "cq6-product-install-fixture-second"))
        val inventory = listOf(first, second).associateBy { it.descriptor.modelId }
        val cache = Files.createTempDirectory("voica-product-cache").toFile()
        try {
            fun owner(model: ModelDescriptorSnapshot) = CoreQaProductInstallTransaction.forLocalSpeechProductTestFixture(
                root, cache, inventory, model.descriptor.modelId)
            owner(first).importLocalSpeechPackage({ "local-data".byteInputStream() }, {})
            owner(first).installUnconfirmedLocalSpeechPackage {}
            val secondOwner = owner(second)
            val part = cache.resolve("model-packages").resolve(modelInstallPackagePartName(second))
            val temporary = part.resolveSibling(part.name + ".local-import.tmp")
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                secondOwner.importLocalSpeechPackage({ error("cancelled before source open") }, {
                    if (temporary.exists()) throw java.util.concurrent.CancellationException()
                })
            }
            assertTrue(temporary.isFile)
            assertFalse(part.exists())
            assertThrows(IllegalStateException::class.java) { secondOwner.installUnconfirmedLocalSpeechPackage {} }
            assertTrue(temporary.delete()) // fixture-only explicit cleanup, no production recovery API
            assertThrows(IllegalStateException::class.java) {
                secondOwner.importLocalSpeechPackage({ "wrong-data".byteInputStream() }, {})
            }
            assertEquals("wrong-data", temporary.readText())
            assertFalse(part.exists())
            assertThrows(IllegalStateException::class.java) { secondOwner.installUnconfirmedLocalSpeechPackage {} }
            assertThrows(IllegalStateException::class.java) {
                secondOwner.importLocalSpeechPackage({ error("must not reopen") }, {})
            }
            assertEquals(1, ModelInstallJournalStore(root.resolve("model-install-journal")).readLocalProductInstallRecords(inventory).size)
            assertEquals(CoreQaProductInstallEvidence.INSTALLED_UNCONFIRMED, owner(first).inspectUnconfirmedLocalSpeechPackage {})
            // Test-only cleanup, then demonstrate global orphan refusal.
            assertTrue(temporary.delete())
            secondOwner.importLocalSpeechPackage({ "local-data".byteInputStream() }, {})
            val orphan = root.resolve("models/.staging/orphan")
            assertTrue(orphan.mkdir())
            assertThrows(IllegalStateException::class.java) { secondOwner.installUnconfirmedLocalSpeechPackage {} }
            assertTrue(orphan.isDirectory)
            assertEquals("local-data", root.resolve("models/installed/${first.descriptor.modelId}/2-v2/model.onnx").readText())
            assertTrue(part.isFile)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun productConfirmationTransactionSeparatesWritesAndRejectsStaleOrReadOnlyCalls() {
        val candidate = localProductFixture()
        val id = candidate.descriptor.modelId
        val inventory = mapOf(id to candidate)
        val owner = CoreQaProductConfirmationTransaction.forProductConfirmationFixture(root, inventory)
        val readOnly = CoreQaProductConfirmationTransaction.forProductConfirmationFixture(root, inventory, writes = false)
        assertNull(owner.reviewProductConfirmation(id) {}.evidence)
        assertFalse(root.resolve("models").exists())
        CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate).installUnconfirmedLocalProduct {}
        val initial = owner.reviewProductConfirmation(id) {}
        assertEquals(LocalConfirmationJournalEvidence.UNCONFIRMED, initial.evidence)
        assertEquals(initial, readOnly.reviewProductConfirmation(id) {})
        assertThrows(IllegalStateException::class.java) { readOnly.confirmProductModelAfterValidation(initial) {} }
        assertThrows(IllegalStateException::class.java) { owner.activateConfirmedProductModel(initial) {} }
        assertEquals(initial, owner.reviewProductConfirmation(id) {})
        val confirmed = owner.confirmProductModelAfterValidation(initial) {}
        assertEquals(LocalConfirmationJournalEvidence.CONFIRMED_PENDING_INTENT, confirmed.evidence)
        assertEquals(ModelInstallPhase.RUNTIME_VALIDATE, confirmed.record?.phase)
        assertTrue(root.resolve("models/installed/$id/2-v2/.confirmed-good").isFile)
        assertFalse(root.resolve("models/state/$id.properties").exists())
        assertThrows(IllegalStateException::class.java) { owner.confirmProductModelAfterValidation(initial) {} }
        assertThrows(IllegalStateException::class.java) { readOnly.activateConfirmedProductModel(confirmed) {} }
        val ready = owner.activateConfirmedProductModel(confirmed) {}
        assertEquals(LocalConfirmationJournalEvidence.READY_DISK_MATCH, ready.evidence)
        assertEquals(ModelInstallPhase.READY, ready.record?.phase)
        assertEquals(ready, readOnly.reviewProductConfirmation(id) {})
        assertThrows(IllegalStateException::class.java) { owner.activateConfirmedProductModel(confirmed) {} }
        assertThrows(IllegalStateException::class.java) { owner.recoverProductActivation(ready) {} }
    }

    @Test
    fun productConfirmationTransactionRecoveryRequiresFreshExplicitReview() {
        val candidate = localProductFixture()
        val id = candidate.descriptor.modelId
        val inventory = mapOf(id to candidate)
        CoreQaProductInstallTransaction.forLocalProductTestFixture(root, candidate).installUnconfirmedLocalProduct {}
        val owner = CoreQaProductConfirmationTransaction.forProductConfirmationFixture(root, inventory)
        val confirmed = owner.confirmProductModelAfterValidation(owner.reviewProductConfirmation(id) {}) {}
        val pointer = root.resolve("models/state/$id.properties")
        // First interruption after durable activation intent but before pointer creation.
        val journal = ModelInstallJournalStore(root.resolve("model-install-journal"))
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            owner.activateConfirmedProductModel(confirmed) {
                val committed = journal.read(confirmed.record!!.operationId)
                if (committed?.phase == ModelInstallPhase.ATOMIC_ACTIVATE) throw java.util.concurrent.CancellationException()
            }
        }
        assertFalse(pointer.exists())
        val pending = owner.reviewProductConfirmation(id) {}
        assertEquals(LocalConfirmationJournalEvidence.ACTIVATION_PENDING, pending.evidence)
        assertThrows(IllegalStateException::class.java) { owner.activateConfirmedProductModel(confirmed) {} }
        // Second interruption after pointer publication but before READY.
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            owner.recoverProductActivation(pending) {
                if (pointer.isFile) throw java.util.concurrent.CancellationException()
            }
        }
        val originalPointer = pointer.readBytes()
        val pointed = owner.reviewProductConfirmation(id) {}
        assertEquals(LocalConfirmationJournalEvidence.POINTER_PENDING_READY, pointed.evidence)
        assertEquals(ModelInstallPhase.ATOMIC_ACTIVATE, pointed.record?.phase)
        val reopened = CoreQaProductConfirmationTransaction.forProductConfirmationFixture(root, inventory)
        val readOnly = CoreQaProductConfirmationTransaction.forProductConfirmationFixture(root, inventory, writes = false)
        assertEquals(pointed, reopened.reviewProductConfirmation(id) {})
        assertThrows(IllegalStateException::class.java) { readOnly.recoverProductActivation(pointed) {} }
        assertThrows(IllegalStateException::class.java) { reopened.recoverProductActivation(pending) {} }
        assertTrue(originalPointer.contentEquals(pointer.readBytes()))
        val ready = reopened.recoverProductActivation(pointed) {}
        assertEquals(LocalConfirmationJournalEvidence.READY_DISK_MATCH, ready.evidence)
        assertTrue(originalPointer.contentEquals(pointer.readBytes()))
        assertEquals(ModelInstallPhase.READY, ready.record?.phase)
    }

    private fun localProductFixture(): ModelDescriptorSnapshot {
        val payload = "local-data".toByteArray()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val original = snapshot()
        val candidate = original.copy(descriptor = original.descriptor.copy(
            modelId = "cq6-product-install-fixture", packageSha256 = digest,
            files = original.descriptor.files.map { it.copy(sha256 = digest) },
        ))
        CoreQaQuarantineWriter(root, payload.size.toLong(), digest).stage({ payload.inputStream() }, {}, { _, _ -> })
        return candidate
    }

    private fun snapshot(): ModelDescriptorSnapshot =
        ModelDescriptorSnapshot(
            descriptor =
                ModelDescriptor(
                    modelId = "vad",
                    kind = ModelKind.VAD,
                    displayName = "Silero VAD",
                    version = "v2",
                    revision = 2,
                    runtimeId = "sherpa-onnx",
                    runtimeVersionMin = null,
                    runtimeVersionMax = null,
                    languages = setOf("zh"),
                    capabilities = ModelCapabilities(),
                    sourceType = ModelSourceType.MANAGED_DOWNLOAD,
                    builtinAssetPath = null,
                    packageFormat = ModelPackageFormat.SINGLE_FILE,
                    downloadUrl = "https://example.invalid/model.bin",
                    mirrors = listOf("https://mirror.invalid/model.bin"),
                    downloadSizeBytes = 10L,
                    installedSizeBytes = 10L,
                    packageSha256 = "0".repeat(64),
                    files =
                        listOf(
                            ModelFileDescriptor(
                                relativePath = "model.onnx",
                                sizeBytes = 10L,
                                sha256 = "1".repeat(64),
                                packagePath = "model.onnx",
                            ),
                        ),
                    abis = setOf("arm64-v8a"),
                    minSdk = 26,
                    appVersionMin = null,
                    appVersionMax = null,
                    licenseId = "Apache-2.0",
                    licenseUrl = null,
                    sourceUrl = "https://example.invalid/source",
                    homepage = null,
                    attribution = "test",
                    redistributionPolicy = RedistributionPolicy.UPSTREAM_ONLY,
                    releaseChannel = "production",
                    autoUpdateEligible = true,
                ),
            manifestDigest = "a".repeat(64),
        )
}
