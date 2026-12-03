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
                else -> emptyList()
            }
            event.message.lineSequence()
                .filter { line -> prefixes.any { prefix -> line.startsWith(prefix) } }
                .forEach { logger.lifecycle(it) }
        }
    })
}
