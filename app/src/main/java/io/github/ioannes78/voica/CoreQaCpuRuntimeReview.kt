package io.github.ioannes78.voica

import io.github.ioannes78.voica.localllm.LiteRtLmRuntimeContract
import io.github.ioannes78.voica.localllm.LocalLlmBackend
import io.github.ioannes78.voica.localllm.LocalLlmBackendPolicy
import io.github.ioannes78.voica.localllm.LocalLlmBackendResolver
import io.github.ioannes78.voica.localllm.LocalLlmResourceGate
import io.github.ioannes78.voica.localllm.LocalLlmResourceSnapshot
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeConfig
import io.github.ioannes78.voica.localllm.LocalLlmRuntimeState
import io.github.ioannes78.voica.localllm.LocalLlmThermalLevel

internal enum class CoreQaOwnerObservation { UNKNOWN, IDLE, BUSY }

/** Host-injected observations, not evidence of a device's actual ABI or owner state. */
internal data class CoreQaCpuEnvironment(
    val processAbi: String,
    val packagedAbi: String,
    val runtimeVersion: String,
    val runtimeState: LocalLlmRuntimeState,
    val audioOwner: CoreQaOwnerObservation,
    val asrOwner: CoreQaOwnerObservation,
    val resources: LocalLlmResourceSnapshot,
)

internal data class CoreQaCpuReview(val requiredAvailableBytes: Long) {
    val executionAllowed: Boolean get() = false
}

/** R18 reuses the existing backend resolver and resource gate, never the native owner. */
internal object CoreQaCpuRuntimeReview {
    fun evaluate(config: LocalLlmRuntimeConfig, env: CoreQaCpuEnvironment): CoreQaCpuReview {
        check(config.backendPolicy == LocalLlmBackendPolicy.CPU && !config.speculativeDecoding &&
            config.maxNumTokens <= 4_000 && (config.maxOutputTokens ?: Int.MAX_VALUE) <= 1_024 && config.responseJsonSchema == null) {
            "CoreQA CPU review config outside host scope"
        }
        check(env.processAbi == "arm64-v8a" && env.packagedAbi == "arm64-v8a" &&
            env.runtimeVersion == LiteRtLmRuntimeContract.RUNTIME_VERSION && env.runtimeVersion == "0.18.0") {
            "CoreQA CPU ABI or runtime mismatch"
        }
        check(env.runtimeState == LocalLlmRuntimeState.IDLE &&
            env.audioOwner == CoreQaOwnerObservation.IDLE && env.asrOwner == CoreQaOwnerObservation.IDLE) {
            "CoreQA owner unavailable or unknown"
        }
        val s = env.resources
        check(s.totalMemoryBytes > 0 && s.availableMemoryBytes <= s.totalMemoryBytes &&
            s.lowMemoryThresholdBytes > 0 && s.lowMemoryThresholdBytes < s.totalMemoryBytes &&
            s.thermalLevel in setOf(LocalLlmThermalLevel.NONE, LocalLlmThermalLevel.LIGHT, LocalLlmThermalLevel.MODERATE)) {
            "CoreQA resource observation unknown, inconsistent or hot"
        }
        // Conservative provisional HOST screening budget. The real device's
        // native allocation/peak PSS and KV cache are not estimated or certified.
        // Always use the fixed pin size, never the tiny fixture's file length.
        val margin = maxOf(512L * 1024 * 1024, CoreQaPolicy.GEMMA_BYTES / 2)
        val minimum = Math.addExact(Math.addExact(CoreQaPolicy.GEMMA_BYTES, margin), s.lowMemoryThresholdBytes)
        check(s.availableMemoryBytes >= minimum) { "CoreQA provisional memory headroom insufficient" }
        val decision = LocalLlmResourceGate().evaluate(s)
        check(decision.cpuAllowed)
        val resolved = LocalLlmBackendResolver().resolve(config.backendPolicy, decision).single()
        check(resolved.resolvedBackend == LocalLlmBackend.CPU && !resolved.fallbackAttempted)
        return CoreQaCpuReview(minimum)
    }
}

/** Fake-only lifecycle contract: no path, prompt, tensor, model handle or native interface. */
internal interface CoreQaSyntheticCpuSession : AutoCloseable {
    fun review()
}
