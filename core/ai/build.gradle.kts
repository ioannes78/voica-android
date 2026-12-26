import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
}

// Publish only synthetic QA benchmark diagnostics, not arbitrary test output.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    addTestOutputListener(object : org.gradle.api.tasks.testing.TestOutputListener {
        override fun onOutput(descriptor: org.gradle.api.tasks.testing.TestDescriptor, event: org.gradle.api.tasks.testing.TestOutputEvent) {
            val prefixes = when (descriptor.className) {
                "io.github.ioannes78.voica.ai.OfflineQaRetrievalBenchmarkTest" ->
                    listOf("QA_BENCH ", "QA_BENCH_MISS ")
                "io.github.ioannes78.voica.ai.OfflineQaRetrievalGeneralizationTest" ->
                    listOf("QA_R2 ", "QA_R2_CATEGORY ", "QA_R2_MISS ", "QA_R2_FALSE_POSITIVE ")
                "io.github.ioannes78.voica.ai.OfflineQaRankingCompetitionTest" ->
                    listOf("QA_RANK ", "QA_RANK_CASE ")
                "io.github.ioannes78.voica.ai.OfflineQaLongRecordingScaleTest" ->
                    listOf("QA_SCALE ")
                "io.github.ioannes78.voica.ai.OfflineQaExternalCorpusTest" ->
                    listOf("QA_EXTERNAL ")
                "io.github.ioannes78.voica.ai.OfflineQaAlgorithmComparisonTest" ->
                    listOf("QA_R5C ", "QA_R5C_CATEGORY ")
                "io.github.ioannes78.voica.ai.OfflineQaRetrievalResourceOptimizationTest" ->
                    listOf("QA_R5D_SCALE ", "QA_R6_SCALE ")
                "io.github.ioannes78.voica.ai.OfflineQaMultiExcerptDevelopmentTest" ->
                    listOf("QA_R6 ", "QA_R6_CASE ", "QA_R6_PROBE ", "QA_R6_PLACEMENT ", "QA_R6_RANK ")
                "io.github.ioannes78.voica.ai.OfflineQaR6AcceptanceTest" ->
                    listOf("QA_R6_GATE ", "QA_R6_GATE_DELTA ", "QA_R6_GATE_DECISION ")
                "io.github.ioannes78.voica.ai.OfflineQaSemanticBoundaryTest" ->
                    listOf("QA_G03 ", "QA_G03_PROBE ", "QA_G03_BIND ", "QA_G03_QUAL ", "QA_G03_REVISION ", "QA_G03_RELATION ", "QA_G03_COMBINED ", "QA_G03_POLICY ", "QA_G03_POLICY_VERDICTS ", "QA_G03_POLICY_DECISION ")
                else -> emptyList()
            }
            event.message.lineSequence()
                .filter { line -> prefixes.any { prefix -> line.startsWith(prefix) } }
                .forEach { logger.lifecycle(it) }
        }
    })
}

// Benchmark stdout is an acceptance artifact; a cached Test result cannot replay it.
// Limit fresh execution to this JVM test task, retaining compilation/other module caches.
tasks.named<org.gradle.api.tasks.testing.Test>("test") {
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("QA benchmark requires fresh execution") { true }
}
