package io.github.ioannes78.voica

import io.github.ioannes78.voica.ai.AiSummaryResult
import io.github.ioannes78.voica.ai.EvidenceSourceRef
import io.github.ioannes78.voica.ai.OfflineQaFailureCode
import io.github.ioannes78.voica.ai.OfflineQaRequest
import io.github.ioannes78.voica.ai.OfflineQaSnapshot
import io.github.ioannes78.voica.ai.OfflineSummaryFailureCode
import io.github.ioannes78.voica.ai.StructuredTranscriptInput
import io.github.ioannes78.voica.ai.StructuredTranscriptUnit
import io.github.ioannes78.voica.ai.TranscriptEvidenceSourceKind
import io.github.ioannes78.voica.database.OfflineSummaryEvidencePersistenceDraft
import io.github.ioannes78.voica.localllm.LiteRtLmRuntimeContract
import io.github.ioannes78.voica.localllm.LocalLlmBackend
import io.github.ioannes78.voica.localllm.LocalLlmBackendPolicy
import io.github.ioannes78.voica.localllm.LocalLlmBackendResolution
import io.github.ioannes78.voica.localllm.LocalLlmDiagnostics
import io.github.ioannes78.voica.localllm.LocalLlmFailure
import io.github.ioannes78.voica.localllm.LocalLlmFailureCode
import io.github.ioannes78.voica.localllm.LocalLlmFailurePhase
import io.github.ioannes78.voica.localllm.LocalLlmGenerationResult
import io.github.ioannes78.voica.localllm.LocalLlmModelIdentity
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeException
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSummaryCoordinatorTest {
    @Test
    fun successfulDirectSummaryUsesAutoAndResolvesEffectiveTranscriptExactlyOnce() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            var resolveCalls = 0
            var completionCalls = 0
            var observedConfig: LocalLlmRuntimeConfig? = null
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    resolveInput = {
                        resolveCalls += 1
                        input()
                    },
                    generateLocal = { _, config ->
                        observedConfig = config
                        generation(validJson())
                    },
                    onCompleted = { _, _ -> completionCalls += 1 },
                )

            val started = coordinator.start(RECORDING_ID)
            assertTrue(started is OfflineSummaryStartOutcome.Started)
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.COMPLETED, terminal.phase)
            assertFalse(terminal.repairAttempted)
            assertEquals(1, resolveCalls)
            assertEquals(1, completionCalls)
            assertEquals(LocalLlmBackendPolicy.AUTO, observedConfig?.backendPolicy)
            assertEquals(4_000, observedConfig?.maxNumTokens)
            assertEquals(
                listOf("CREATED", "PREPARING", "ANALYZING", "VALIDATING", "COMPLETED"),
                persistence.transitions,
            )
            assertEquals(1, persistence.completedEvidence.size)
            assertEquals("S00001", persistence.completedEvidence.single().sourceRef)
            assertTrue(persistence.modelIdentitySnapshot.contains(Stage172OfflineSummaryModelContract.ARTIFACT_SHA256))
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun cancellationAfterDurableDirectCommitPreservesCompletedResult() = runBlocking {
        val scope = appScope()
        val admission = OfflineAiTaskAdmission()
        val committed = CompletableDeferred<Unit>()
        val finishCommit = CompletableDeferred<Unit>()
        val persistence = FakePersistence().apply {
            afterComplete = { committed.complete(Unit); finishCommit.await() }
        }
        val coordinator = coordinator(scope, persistence, taskAdmission = admission)
        try {
            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            withTimeout(5000) { committed.await() }
            assertTrue(coordinator.cancel(RECORDING_ID))
            assertEquals(null, admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, "other"))
            finishCommit.complete(Unit)
            assertEquals(OfflineSummaryRunPhase.COMPLETED, awaitTerminal(coordinator).phase)
            assertFalse(persistence.cancelled)
            assertEquals(null, persistence.failedCode)
            assertEquals(1, persistence.completedEvidence.size)
            assertEquals("COMPLETED", persistence.transitions.last())
            withTimeout(5000) {
                while (admission.current() != null) kotlinx.coroutines.yield()
            }
        } finally {
            finishCommit.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun directSourceChangeBeforeRepairPreventsSecondGenerationOrCompletion() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            var checks = 0
            var calls = 0
            persistence.beforeDirectSourceCheck = {
                checks += 1
                if (checks == 2) throw io.github.ioannes78.voica.database.OfflineSummaryDirectSourceChangedException()
            }
            val coordinator = coordinator(
                scope = appScope, persistence = persistence,
                generateLocal = { _, _ ->
                    calls += 1
                    generation("""{"schemaVersion":1}""")
                },
            )
            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            assertEquals(OfflineSummaryRunPhase.FAILED, awaitTerminal(coordinator).phase)
            assertEquals(2, checks)
            assertEquals(1, calls)
            assertEquals(OfflineSummaryFailureCode.INPUT_NOT_AVAILABLE, persistence.failedCode)
            assertTrue(persistence.completedEvidence.isEmpty())
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun invalidFirstOutputGetsExactlyOneRepairAndCompletes() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            val prompts = mutableListOf<String>()
            val configs = mutableListOf<LocalLlmRuntimeConfig>()
            var generationCalls = 0
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    generateLocal = { prompt, config ->
                        prompts += prompt
                        configs += config
                        generationCalls += 1
                        if (generationCalls == 1) {
                            generation("""{"schemaVersion":1}""")
                        } else {
                            generation(validJson())
                        }
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.COMPLETED, terminal.phase)
            assertTrue(terminal.repairAttempted)
            assertEquals(2, generationCalls)
            assertEquals(2, prompts.size)
            assertTrue(prompts[1].contains("JSON 修复器"))
            assertTrue(prompts[1].contains("error=MISSING_FIELD"))
            assertTrue(prompts[1].contains("BEGIN_INVALID_JSON_DATA"))
            assertTrue(configs.all { it.backendPolicy == LocalLlmBackendPolicy.AUTO })
            assertEquals(1, persistence.completedEvidence.size)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun secondInvalidOutputFailsRepairWithoutThirdGeneration() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            var generationCalls = 0
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    generateLocal = { _, _ ->
                        generationCalls += 1
                        generation("""{"schemaVersion":1}""")
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.FAILED, terminal.phase)
            assertEquals(OfflineSummaryFailureCode.REPAIR_FAILED, terminal.failureCode)
            assertTrue(terminal.repairAttempted)
            assertEquals(2, generationCalls)
            assertEquals(OfflineSummaryFailureCode.REPAIR_FAILED, persistence.failedCode)
            assertEquals(null, persistence.completedResult)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun invalidEvidenceAfterRepairFailsWithoutPersistingEvidence() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            var generationCalls = 0
            val invalidEvidenceJson = validJson(evidenceRef = "S99999")
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    generateLocal = { _, _ ->
                        generationCalls += 1
                        generation(invalidEvidenceJson)
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.FAILED, terminal.phase)
            assertEquals(OfflineSummaryFailureCode.REPAIR_FAILED, terminal.failureCode)
            assertEquals(2, generationCalls)
            assertTrue(persistence.completedEvidence.isEmpty())
            assertEquals(null, persistence.completedResult)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun missingModelFailsPersistedRunWithoutInvokingRuntime() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            var generationCalls = 0
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    verifyModelReady = {
                        throw OfflineSummaryCoordinatorException(
                            OfflineSummaryFailureCode.MODEL_NOT_INSTALLED,
                            "missing model",
                        )
                    },
                    generateLocal = { _, _ ->
                        generationCalls += 1
                        generation(validJson())
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.FAILED, terminal.phase)
            assertEquals(OfflineSummaryFailureCode.MODEL_NOT_INSTALLED, terminal.failureCode)
            assertEquals(0, generationCalls)
            assertEquals(OfflineSummaryFailureCode.MODEL_NOT_INSTALLED, persistence.failedCode)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun duplicateStartForSameRecordingIsRejectedBeforeSecondInputResolution() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            val enteredRuntime = CompletableDeferred<Unit>()
            val releaseRuntime = CompletableDeferred<Unit>()
            var resolveCalls = 0
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    resolveInput = {
                        resolveCalls += 1
                        input()
                    },
                    generateLocal = { _, _ ->
                        enteredRuntime.complete(Unit)
                        releaseRuntime.await()
                        generation(validJson())
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            enteredRuntime.await()
            val duplicate = coordinator.start(RECORDING_ID)

            assertTrue(duplicate is OfflineSummaryStartOutcome.Rejected)
            duplicate as OfflineSummaryStartOutcome.Rejected
            assertEquals(OfflineSummaryFailureCode.RUNTIME_BUSY, duplicate.code)
            assertEquals(1, resolveCalls)

            releaseRuntime.complete(Unit)
            assertEquals(OfflineSummaryRunPhase.COMPLETED, awaitTerminal(coordinator).phase)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun p1RuntimeBusyMapsToProductRuntimeBusy() = runBlocking {
        assertRuntimeFailureMaps(
            failureCode = LocalLlmFailureCode.BUSY,
            expected = OfflineSummaryFailureCode.RUNTIME_BUSY,
        )
    }

    @Test
    fun p1ResourceBlockMapsToProductResourceBlocked() = runBlocking {
        assertRuntimeFailureMaps(
            failureCode = LocalLlmFailureCode.INSUFFICIENT_MEMORY,
            expected = OfflineSummaryFailureCode.RESOURCE_BLOCKED,
        )
    }

    @Test
    fun criticalSpeechTaskBlocksBeforeInputOrModelWork() = runBlocking {
        val appScope = appScope()
        try {
            var resolveCalls = 0
            var modelCalls = 0
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = FakePersistence(),
                    resolveInput = {
                        resolveCalls += 1
                        input()
                    },
                    verifyModelReady = {
                        modelCalls += 1
                        modelIdentity()
                    },
                    criticalTaskReason = { "录音正在运行" },
                )

            val result = coordinator.start(RECORDING_ID)

            assertTrue(result is OfflineSummaryStartOutcome.Rejected)
            result as OfflineSummaryStartOutcome.Rejected
            assertEquals(OfflineSummaryFailureCode.RESOURCE_BLOCKED, result.code)
            assertEquals(0, resolveCalls)
            assertEquals(0, modelCalls)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun userCancellationPersistsCancelledAndReleasesFeatureOwnership() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            val enteredRuntime = CompletableDeferred<Unit>()
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    generateLocal = { _, _ ->
                        enteredRuntime.complete(Unit)
                        awaitCancellation()
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            enteredRuntime.await()
            assertTrue(coordinator.cancel(RECORDING_ID))
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.CANCELLED, terminal.phase)
            assertEquals(OfflineSummaryFailureCode.GENERATION_CANCELLED, terminal.failureCode)
            assertTrue(persistence.cancelled)
            assertTrue(persistence.transitions.contains("CANCELLED"))
            assertFalse(coordinator.cancel(RECORDING_ID))
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun generationIsOwnedByApplicationScopeNotCallerScope() = runBlocking {
        val appScope = appScope()
        val callerJob = Job()
        val callerScope = CoroutineScope(callerJob + Dispatchers.Unconfined)
        try {
            val enteredRuntime = CompletableDeferred<Unit>()
            val releaseRuntime = CompletableDeferred<Unit>()
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = FakePersistence(),
                    generateLocal = { _, _ ->
                        enteredRuntime.complete(Unit)
                        releaseRuntime.await()
                        generation(validJson())
                    },
                )
            val startResult = CompletableDeferred<OfflineSummaryStartOutcome>()

            callerScope.launch {
                startResult.complete(coordinator.start(RECORDING_ID))
            }.join()
            assertTrue(startResult.await() is OfflineSummaryStartOutcome.Started)
            enteredRuntime.await()

            callerJob.cancel()
            releaseRuntime.complete(Unit)

            assertEquals(OfflineSummaryRunPhase.COMPLETED, awaitTerminal(coordinator).phase)
        } finally {
            callerJob.cancel()
            appScope.cancel()
        }
    }

    @Test
    fun startupReconciliationInterruptsWithoutAutoResumeOrDuplicateResume() = runBlocking {
        val appScope = appScope()
        try {
            val persistence = FakePersistence().apply { interruptCount = 2 }
            var generationCalls = 0
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    generateLocal = { _, _ ->
                        generationCalls += 1
                        generation(validJson())
                    },
                )

            assertEquals(2, coordinator.reconcileOnStartup())
            assertEquals(0, coordinator.reconcileOnStartup())
            assertEquals(0, generationCalls)
            assertTrue(coordinator.state.value.isEmpty())
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun sharedAdmissionBlocksSummaryStartAndResumeBeforeInputAndQaUntilCleanup() = runBlocking {
        val appScope = appScope()
        val admission = OfflineAiTaskAdmission()
        try {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var resolves = 0
            val coordinator = coordinator(
                scope = appScope,
                persistence = FakePersistence(),
                taskAdmission = admission,
                resolveInput = { resolves++; input() },
                generateLocal = { _, _ ->
                    entered.complete(Unit)
                    release.await()
                    generation(validJson())
                },
            )
            val qa = checkNotNull(admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, "another"))
            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Rejected)
            assertTrue(coordinator.resume(RECORDING_ID, "saved") is OfflineSummaryStartOutcome.Rejected)
            assertEquals(0, resolves)
            assertTrue(admission.release(qa))
            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            entered.await()
            assertTrue(coordinator.start("another") is OfflineSummaryStartOutcome.Rejected)
            assertTrue(coordinator.resume("another", "saved") is OfflineSummaryStartOutcome.Rejected)
            assertEquals(null, admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, "another"))
            release.complete(Unit)
            assertEquals(OfflineSummaryRunPhase.COMPLETED, awaitTerminal(coordinator).phase)
            withTimeout(5000) {
                while (admission.current() != null) kotlinx.coroutines.yield()
            }
            assertTrue(admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, "another") != null)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun rejectedApplicationScopeDoesNotLeakAdmission() = runBlocking {
        val appScope = appScope()
        appScope.cancel()
        val admission = OfflineAiTaskAdmission()
        val coordinator = coordinator(scope = appScope, persistence = FakePersistence(), taskAdmission = admission)
        assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Rejected)
        assertEquals(null, admission.current())
    }

    private suspend fun assertRuntimeFailureMaps(
        failureCode: LocalLlmFailureCode,
        expected: OfflineSummaryFailureCode,
    ) {
        val appScope = appScope()
        try {
            val persistence = FakePersistence()
            val coordinator =
                coordinator(
                    scope = appScope,
                    persistence = persistence,
                    generateLocal = { _, _ ->
                        throw LocalLlmRuntimeException(
                            LocalLlmFailure(
                                code = failureCode,
                                phase = LocalLlmFailurePhase.PREFLIGHT,
                                message = failureCode.name,
                                requestedPolicy = LocalLlmBackendPolicy.AUTO,
                            ),
                        )
                    },
                )

            assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            val terminal = awaitTerminal(coordinator)

            assertEquals(OfflineSummaryRunPhase.FAILED, terminal.phase)
            assertEquals(expected, terminal.failureCode)
            assertEquals(expected, persistence.failedCode)
        } finally {
            appScope.cancel()
        }
    }

    private fun coordinator(
        scope: CoroutineScope,
        persistence: OfflineSummaryPersistencePort,
        resolveInput: suspend (String) -> StructuredTranscriptInput = { input() },
        verifyModelReady: suspend () -> LocalLlmModelIdentity = { modelIdentity() },
        generateLocal: suspend (String, LocalLlmRuntimeConfig) -> LocalLlmGenerationResult =
            { _, _ -> generation(validJson()) },
        onCompleted: suspend (String, String) -> Unit = { _, _ -> },
        criticalTaskReason: () -> String? = { null },
        taskAdmission: OfflineAiTaskAdmission = OfflineAiTaskAdmission(),
    ): OfflineSummaryCoordinator =
        OfflineSummaryCoordinator(
            scope = scope,
            resolveInput = resolveInput,
            verifyModelReady = verifyModelReady,
            generateLocal = generateLocal,
            persistence = persistence,
            onCompleted = onCompleted,
            criticalTaskReason = criticalTaskReason,
            taskAdmission = taskAdmission,
        )

    private suspend fun awaitTerminal(coordinator: OfflineSummaryCoordinator): OfflineSummaryRunState =
        withTimeout(5_000L) {
            coordinator.state
                .map { it[RECORDING_ID] }
                .filterNotNull()
                .first {
                    it.phase == OfflineSummaryRunPhase.COMPLETED ||
                        it.phase == OfflineSummaryRunPhase.FAILED ||
                        it.phase == OfflineSummaryRunPhase.CANCELLED
                }
        }

    private fun appScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun input(): StructuredTranscriptInput =
        StructuredTranscriptInput(
            recordingId = RECORDING_ID,
            transcriptionId = "transcription-1",
            transcriptionRevisionId = "revision-1",
            inputContentDigest = "a".repeat(64),
            transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "canonical-1",
            canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "pcm16k-mono",
            totalSampleCount = 16_000L,
            languageConfig = "zh",
            alignmentId = "alignment-1",
            units =
                listOf(
                    StructuredTranscriptUnit(
                        evidence =
                            EvidenceSourceRef(
                                ref = "S00001",
                                sourceKind = TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT,
                                sourceId = "segment-1",
                                speakerId = "speaker-1",
                                speakerDisplayName = "甲",
                                assignmentQuality = "ASSIGNED",
                                overlap = false,
                                ambiguous = false,
                                startSampleIndex = 0L,
                                endSampleIndexExclusive = 8_000L,
                            ),
                        text = "第一版计划周五发布。",
                        detectedLanguage = "zh",
                        speakerId = "speaker-1",
                        speakerDisplayName = "甲",
                    ),
                ),
        )

    private fun modelIdentity(): LocalLlmModelIdentity =
        LocalLlmModelIdentity(
            modelId = Stage172OfflineSummaryModelContract.MODEL_ID,
            modelFamily = "Gemma 4 E2B",
            artifact = Stage172OfflineSummaryModelContract.ARTIFACT,
            revision = Stage172OfflineSummaryModelContract.MODEL_REVISION,
            sha256 = Stage172OfflineSummaryModelContract.ARTIFACT_SHA256,
            runtimeId = LiteRtLmRuntimeContract.RUNTIME_ID,
            runtimeVersion = LiteRtLmRuntimeContract.RUNTIME_VERSION,
        )

    private fun generation(text: String): LocalLlmGenerationResult {
        val identity = modelIdentity()
        val resolution =
            LocalLlmBackendResolution(
                requestedPolicy = LocalLlmBackendPolicy.AUTO,
                resolvedBackend = LocalLlmBackend.GPU,
                reason = "GPU_AVAILABLE",
                fallbackAttempted = false,
            )
        return LocalLlmGenerationResult(
            text = text,
            modelIdentity = identity,
            backendResolution = resolution,
            diagnostics =
                LocalLlmDiagnostics(
                    runtimeVersion = LiteRtLmRuntimeContract.RUNTIME_VERSION,
                    modelIdentity = identity,
                    backendResolution = resolution,
                ),
        )
    }

    private fun validJson(evidenceRef: String = "S00001"): String =
        """
        {
          "schemaVersion":1,
          "contentType":"MEETING",
          "classificationConfidence":0.9,
          "title":"发布计划",
          "overview":"第一版计划周五发布。",
          "sections":[
            {
              "id":"section-1",
              "type":"SUMMARY",
              "label":"总结",
              "items":[
                {
                  "id":"item-1",
                  "text":"第一版计划周五发布。",
                  "evidenceRefs":["$evidenceRef"],
                  "epistemicStatus":"TRANSCRIPT_STATED",
                  "attributes":{}
                }
              ]
            }
          ]
        }
        """.trimIndent()

    private class FakePersistence : OfflineSummaryPersistencePort {
        val transitions = mutableListOf<String>()
        var modelIdentitySnapshot: String = ""
        var failedCode: OfflineSummaryFailureCode? = null
        var completedResult: AiSummaryResult? = null
        var completedEvidence: List<OfflineSummaryEvidencePersistenceDraft> = emptyList()
        var cancelled = false
        var interruptCount = 0
        var afterCreate: suspend () -> Unit = {}
        var afterPreparing: suspend () -> Unit = {}
        var beforeCancel: suspend () -> Unit = {}
        var beforeDirectSourceCheck: suspend () -> Unit = {}
        var afterComplete: suspend () -> Unit = {}

        override suspend fun create(
            input: StructuredTranscriptInput,
            modelIdentitySnapshot: String,
        ): String {
            assertEquals(RECORDING_ID, input.recordingId)
            this.modelIdentitySnapshot = modelIdentitySnapshot
            originalInput = input
            transitions += "CREATED"
            afterCreate()
            return "summary-1"
        }

        override suspend fun markPreparing(summaryId: String) {
            assertEquals("summary-1", summaryId)
            transitions += "PREPARING"
            afterPreparing()
        }

        override suspend fun markAnalyzing(summaryId: String) {
            assertEquals("summary-1", summaryId)
            transitions += "ANALYZING"
        }

        override suspend fun markValidating(summaryId: String) {
            assertEquals("summary-1", summaryId)
            transitions += "VALIDATING"
        }

        private var originalInput: StructuredTranscriptInput? = null

        override suspend fun requireDirectSource(summaryId: String, input: StructuredTranscriptInput) {
            assertEquals("summary-1", summaryId)
            assertEquals(originalInput, input)
            beforeDirectSourceCheck()
        }

        override suspend fun complete(
            summaryId: String,
            input: StructuredTranscriptInput,
            result: AiSummaryResult,
            evidence: List<OfflineSummaryEvidencePersistenceDraft>,
        ) {
            assertEquals("summary-1", summaryId)
            assertEquals(originalInput, input)
            completedResult = result
            completedEvidence = evidence
            transitions += "COMPLETED"
            afterComplete()
        }

        override suspend fun fail(
            summaryId: String,
            code: OfflineSummaryFailureCode,
            sanitizedMessage: String?,
        ) {
            assertEquals("summary-1", summaryId)
            failedCode = code
            transitions += "FAILED:$code"
            assertFalse(sanitizedMessage?.contains('\n') == true)
        }

        override suspend fun cancel(summaryId: String) {
            assertEquals("summary-1", summaryId)
            beforeCancel()
            cancelled = true
            transitions += "CANCELLED"
        }

        override suspend fun interruptAllActive(): Int {
            val count = interruptCount
            interruptCount = 0
            if (count > 0) transitions += "INTERRUPTED:$count"
            return count
        }
    }

    private companion object {
        const val RECORDING_ID = "recording-1"
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = java.util.ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
    }

    @Test fun cancellationAfterDurableCreateOrPreparingCleansBeforeLeaseRelease() = runBlocking {
        for (duringCreate in listOf(true, false)) {
            val appScope = appScope()
            val admission = OfflineAiTaskAdmission()
            val entered = CompletableDeferred<Unit>()
            val resumeCreate = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val finishCleanup = CompletableDeferred<Unit>()
            val persistence = FakePersistence().apply {
                val pause: suspend () -> Unit = { entered.complete(Unit); resumeCreate.await() }
                if (duringCreate) afterCreate = pause else afterPreparing = pause
                beforeCancel = { cleaning.complete(Unit); finishCleanup.await() }
            }
            var generated = 0
            val coordinator = coordinator(appScope, persistence, taskAdmission = admission,
                generateLocal = { _, _ -> generated++; generation(validJson()) })
            val starter = launch { coordinator.start(RECORDING_ID) }
            try {
                withTimeout(5000) { entered.await() }
                starter.cancel()
                resumeCreate.complete(Unit)
                withTimeout(5000) { cleaning.await() }
                assertEquals(null, admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, "other"))
                finishCleanup.complete(Unit)
                withTimeout(5000) { starter.join() }
                assertTrue(starter.isCancelled)
                assertEquals(0, generated)
                assertEquals(if (duringCreate) listOf("CREATED", "CANCELLED")
                    else listOf("CREATED", "PREPARING", "CANCELLED"), persistence.transitions)
                assertEquals(OfflineSummaryRunPhase.CANCELLED, awaitTerminal(coordinator).phase)
                assertEquals(null, admission.current())
            } finally {
                resumeCreate.complete(Unit)
                finishCleanup.complete(Unit)
                starter.cancelAndJoin()
                appScope.cancel()
            }
        }
    }

    @Test fun queuedChildCancellationBeforeFirstDispatchCleansDurableRow() = runBlocking {
        for (cancelScope in listOf(false, true)) {
            val dispatcher = QueuedDispatcher()
            val appScope = CoroutineScope(SupervisorJob() + dispatcher)
            val admission = OfflineAiTaskAdmission()
            val persistence = FakePersistence()
            var generated = 0
            val coordinator = coordinator(appScope, persistence, taskAdmission = admission,
                generateLocal = { _, _ -> generated++; generation(validJson()) })
            try {
                assertTrue(coordinator.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
                assertEquals(listOf("CREATED", "PREPARING"), persistence.transitions)
                if (cancelScope) appScope.cancel() else assertTrue(coordinator.cancel(RECORDING_ID))
                assertEquals(null, admission.tryAcquire(OfflineAiTaskAdmission.Kind.QA, "other"))
                dispatcher.drain()
                assertEquals(listOf("CREATED", "PREPARING", "CANCELLED"), persistence.transitions)
                assertEquals(OfflineSummaryRunPhase.CANCELLED, awaitTerminal(coordinator).phase)
                assertEquals(0, generated)
                assertEquals(null, admission.current())
            } finally {
                appScope.cancel()
                dispatcher.drain()
            }
        }
    }

    @Test fun inputResolutionCancellationDoesNotCreateSummaryOrConvertToFailure() = runBlocking {
        val appScope = appScope()
        val admission = OfflineAiTaskAdmission()
        val persistence = FakePersistence()
        try {
            val coordinator = coordinator(appScope, persistence, taskAdmission = admission,
                resolveInput = { throw java.util.concurrent.CancellationException("test") })
            assertTrue(runCatching { coordinator.start(RECORDING_ID) }.exceptionOrNull()
                is java.util.concurrent.CancellationException)
            assertTrue(persistence.transitions.isEmpty())
            assertTrue(coordinator.state.value.isEmpty())
            assertEquals(null, admission.current())
        } finally {
            appScope.cancel()
        }
    }

    // G08: deliberately return IDLE from the product state reader even while
    // the other product is inside generation/cleanup. This is fault modeling
    // of stale state publication, not reproduction of the native mutex race.
    private fun qaGeneration(): LocalLlmGenerationResult {
        val identity = modelIdentity()
        val backend = LocalLlmBackendResolution(
            LocalLlmBackendPolicy.CPU, LocalLlmBackend.CPU, "G08_FAKE_CPU",
        )
        return LocalLlmGenerationResult(
            """{"schemaVersion":2,"status":"ANSWERED","reason":"NONE","claims":[{"text":"第一版计划周五发布。","evidenceIds":["S00001"]}]}""",
            identity, backend, LocalLlmDiagnostics(
                runtimeVersion = LiteRtLmRuntimeContract.RUNTIME_VERSION,
                modelIdentity = identity,
                backendResolution = backend,
            ),
        )
    }

    @Test fun sharedProductLeaseRejectsQaEvenIfRuntimeStateIsFalselyIdle() = runBlocking {
        val scope = appScope()
        val admission = OfflineAiTaskAdmission()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val snapshot = OfflineQaSnapshot.from(input())
        val request = OfflineQaRequest(snapshot.source, "第一版计划")
        var summaryCalls = 0
        var qaReads = 0
        var qaCalls = 0
        val summary = coordinator(scope, FakePersistence(), taskAdmission = admission,
            generateLocal = { _, _ ->
                summaryCalls++
                entered.complete(Unit)
                release.await()
                generation(validJson())
            })
        val qa = OfflineQaCoordinator(
            admission = admission,
            requireCurrent = { qaReads++; snapshot },
            verifyModel = { modelIdentity() },
            generate = { _, _ -> qaCalls++; qaGeneration() },
            runtimeState = { LocalLlmRuntimeState.IDLE },
            criticalTaskReason = { null },
        )
        try {
            assertTrue(summary.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            withTimeout(5000) { entered.await() }
            val owner = checkNotNull(admission.current())
            assertEquals(OfflineAiTaskAdmission.Kind.SUMMARY, owner.kind)
            repeat(3) {
                assertEquals(OfflineQaOutcome.Failed(OfflineQaFailureCode.RUNTIME_BUSY), qa.ask(request))
                assertTrue(admission.current() === owner)
            }
            assertEquals(0, qaReads)
            assertEquals(0, qaCalls)
            release.complete(Unit)
            assertEquals(OfflineSummaryRunPhase.COMPLETED, awaitTerminal(summary).phase)
            withTimeout(5000) { while (admission.current() != null) kotlinx.coroutines.yield() }
            assertTrue(qa.ask(request) is OfflineQaOutcome.Answer)
            assertEquals(1, qaCalls)
            assertEquals(1, summaryCalls)
            assertEquals(null, admission.current())
        } finally {
            release.complete(Unit)
            scope.cancel()
        }
    }

    @Test fun sharedProductLeaseBlocksSummaryThroughQaCancellationCleanup() = runBlocking {
        val scope = appScope()
        val admission = OfflineAiTaskAdmission()
        val entered = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val finishCleanup = CompletableDeferred<Unit>()
        val snapshot = OfflineQaSnapshot.from(input())
        val request = OfflineQaRequest(snapshot.source, "第一版计划")
        val persistence = FakePersistence()
        var resolves = 0
        var summaryCalls = 0
        val summary = coordinator(scope, persistence, taskAdmission = admission,
            resolveInput = { resolves++; input() },
            generateLocal = { _, _ -> summaryCalls++; generation(validJson()) })
        val qa = OfflineQaCoordinator(
            admission = admission,
            requireCurrent = { snapshot },
            verifyModel = { modelIdentity() },
            generate = { _, _ ->
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cleaning.complete(Unit)
                        finishCleanup.await()
                    }
                }
            },
            runtimeState = { LocalLlmRuntimeState.IDLE },
            criticalTaskReason = { null },
        )
        val job = launch { qa.ask(request) }
        try {
            withTimeout(5000) { entered.await() }
            val owner = checkNotNull(admission.current())
            assertEquals(OfflineAiTaskAdmission.Kind.QA, owner.kind)
            job.cancel()
            withTimeout(5000) { cleaning.await() }
            for (outcome in listOf(summary.start(RECORDING_ID), summary.resume(RECORDING_ID, "saved"))) {
                assertTrue(outcome is OfflineSummaryStartOutcome.Rejected)
                assertEquals(OfflineSummaryFailureCode.RUNTIME_BUSY,
                    (outcome as OfflineSummaryStartOutcome.Rejected).code)
            }
            assertTrue(admission.current() === owner)
            assertEquals(0, resolves)
            assertEquals(0, summaryCalls)
            assertTrue(persistence.transitions.isEmpty())
            finishCleanup.complete(Unit)
            withTimeout(5000) { job.join() }
            assertTrue(job.isCancelled)
            assertEquals(null, admission.current())
            assertTrue(summary.start(RECORDING_ID) is OfflineSummaryStartOutcome.Started)
            assertEquals(OfflineSummaryRunPhase.COMPLETED, awaitTerminal(summary).phase)
            withTimeout(5000) { while (admission.current() != null) kotlinx.coroutines.yield() }
            assertEquals(1, summaryCalls)
            assertEquals(1, resolves)
        } finally {
            finishCleanup.complete(Unit)
            job.cancelAndJoin()
            scope.cancel()
        }
    }
}
