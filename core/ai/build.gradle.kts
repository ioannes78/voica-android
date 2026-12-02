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
            if (descriptor.className == "io.github.ioannes78.voica.ai.OfflineQaRetrievalBenchmarkTest") {
                event.message.lineSequence().filter { it.startsWith("QA_BENCH ") || it.startsWith("QA_BENCH_MISS ") }.forEach { logger.lifecycle(it) }
            }
        }
    })
}
