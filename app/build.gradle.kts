import org.gradle.api.GradleException
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildGitSha = providers.environmentVariable("VOICA_BUILD_GIT_SHA").getOrElse("unknown")
val qaDefaultModelManifestUrl =
    providers.gradleProperty("voica.qa.defaultModelManifestUrl")
        .orNull
        ?.trim()
        .orEmpty()
if ('"' in qaDefaultModelManifestUrl || '\\' in qaDefaultModelManifestUrl) {
    throw GradleException("QA default model manifest URL contains unsupported quoting characters")
}

fun releaseSecret(environmentName: String, propertyName: String): String? =
    providers.environmentVariable(environmentName)
        .orElse(providers.gradleProperty(propertyName))
        .orNull
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

val releaseStoreFile = releaseSecret("VOICA_RELEASE_STORE_FILE", "voica.release.storeFile")
val releaseStorePassword = releaseSecret("VOICA_RELEASE_STORE_PASSWORD", "voica.release.storePassword")
val releaseKeyAlias = releaseSecret("VOICA_RELEASE_KEY_ALIAS", "voica.release.keyAlias")
val releaseKeyPassword = releaseSecret("VOICA_RELEASE_KEY_PASSWORD", "voica.release.keyPassword")
val productionSigningValueCount =
    listOf(
        releaseStoreFile,
        releaseStorePassword,
        releaseKeyAlias,
        releaseKeyPassword,
    ).count { it != null }
val productionSigningConfigured = productionSigningValueCount == 4

if (productionSigningValueCount in 1..3) {
    throw GradleException(
        "Production signing is partially configured. Provide all VOICA_RELEASE_* signing inputs or none of them.",
    )
}

val qaSigningStoreFile = rootProject.file("ci/voica-qa.jks").canonicalFile
val configuredProductionStoreFile =
    releaseStoreFile?.let { rootProject.file(it).canonicalFile }

if (configuredProductionStoreFile == qaSigningStoreFile) {
    throw GradleException("The public QA keystore must never be used for a production release.")
}
if (releaseKeyAlias == "voica-qa") {
    throw GradleException("The public QA key alias must never be used for production.")
}

android {
    namespace = "io.github.ioannes78.voica"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "io.github.ioannes78.voica"
        minSdk = 26
        targetSdk = 37
        versionCode = 92
        versionName = "1.1.0-stage16a2"
        buildConfigField("String", "GIT_SHA", "\"$buildGitSha\"")
        buildConfigField("boolean", "ALLOW_CANDIDATE_MODEL_CHANNEL", "false")
        buildConfigField("String", "QA_DEFAULT_MODEL_MANIFEST_URL", "\"\"")
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    val productionSigningConfig =
        if (productionSigningConfigured) {
            signingConfigs.create("production") {
                storeFile = configuredProductionStoreFile
                storePassword = requireNotNull(releaseStorePassword)
                keyAlias = requireNotNull(releaseKeyAlias)
                keyPassword = requireNotNull(releaseKeyPassword)
            }
        } else {
            null
        }

    signingConfigs {
        create("qa") {
            // Public, test-only QA signing identity. Never use this key for production.
            storeFile = qaSigningStoreFile
            storePassword = "voica-qa-test"
            keyAlias = "voica-qa"
            keyPassword = "voica-qa-test"
        }
    }

    buildTypes {
        create("qa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".qa"
            versionNameSuffix = "-qa"
            signingConfig = signingConfigs.getByName("qa")
            matchingFallbacks += listOf("debug")
        }
        create("m4bLab") {
            // P2-M4B1: separate disposable installation, never an in-place .qa upgrade.
            // This build stays non-destructive: Binder admission and fault injection are disabled.
            initWith(getByName("debug"))
            applicationIdSuffix = ".m4blab"
            versionNameSuffix = "-m4b-lab"
            signingConfig = signingConfigs.getByName("qa")
            matchingFallbacks += listOf("debug")
        }
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            productionSigningConfig?.let { signingConfig = it }
        }
        create("coreQa") {
            // CQ1–CQ4 only: independent, non-debuggable preflight package. Product execution
            // remains unavailable until separately reviewed CQ6 authorization and a new build.
            initWith(getByName("release"))
            applicationIdSuffix = ".coreqa"
            signingConfig = signingConfigs.getByName("qa")
            buildConfigField("boolean", "ALLOW_CANDIDATE_MODEL_CHANNEL", "false")
            matchingFallbacks += listOf("release")
        }
        create("coreQaProduct") {
            // R8 compile-only foreground quarantine lease candidate; same isolated identity, never old .qa.
            // No physical installation authorization and no native/model admission.
            initWith(getByName("release"))
            applicationIdSuffix = ".coreqa"
            signingConfig = signingConfigs.getByName("qa")
            buildConfigField("boolean", "ALLOW_CANDIDATE_MODEL_CHANNEL", "false")
            matchingFallbacks += listOf("release")
        }
        create("releaseQa") {
            // Production-like, minified/shrunk candidate signed only with the public QA identity.
            // Same QA application ID allows an in-place upgrade from earlier Stage 14 QA builds.
            // Candidate model-channel override is permitted only for this non-production QA variant.
            initWith(getByName("release"))
            applicationIdSuffix = ".qa"
            versionNameSuffix = "-export-qa"
            signingConfig = signingConfigs.getByName("qa")
            buildConfigField("boolean", "ALLOW_CANDIDATE_MODEL_CHANNEL", "true")
            buildConfigField(
                "String",
                "QA_DEFAULT_MODEL_MANIFEST_URL",
                "\"$qaDefaultModelManifestUrl\"",
            )
            matchingFallbacks += listOf("release")
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // sherpa-onnx's Android artifact also ships standalone C/C++ API libraries.
            // Voica uses the Java/Kotlin JNI bridge only; libsherpa-onnx-jni.so does not
            // DT_NEEDED either standalone API library. Keep the pair excluded together.
            excludes += setOf(
                "**/libsherpa-onnx-c-api.so",
                "**/libsherpa-onnx-cxx-api.so",
            )
        }
    }
}

// P2-M4B1 disposable Lab runs only Kotlin/Java Binder and Journal mocks.
// Exclude ALL packaged JNI shared objects from this exact build type only,
// making the isolated QA-signed .m4blab APK installable on x86_64 Android AVDs.
// Production, debug, qa and releaseQa keep their existing native libraries and
// arm64-v8a filter. This does not validate any native model runtime.
androidComponents {
    onVariants(selector().withBuildType("coreQa")) { variant ->
        variant.outputs.forEach { it.versionName.set("1.1.0-core-qa") }
    }
    onVariants(selector().withBuildType("coreQaProduct")) { variant ->
        variant.outputs.forEach {
            it.versionCode.set(97)
            it.versionName.set("1.1.0-core-qa-lock-r8")
        }
    }
    onVariants(selector().withBuildType("m4bLab")) { variant ->
        variant.packaging.jniLibs.excludes.add("**/*.so")
    }
}

tasks.register("verifyProductionSigningConfiguration") {
    group = "verification"
    description = "Fails unless the complete non-QA production signing configuration is present."
    doLast {
        if (!productionSigningConfigured) {
            throw GradleException(
                "Production signing is not configured. Provide VOICA_RELEASE_STORE_FILE, " +
                    "VOICA_RELEASE_STORE_PASSWORD, VOICA_RELEASE_KEY_ALIAS, and " +
                    "VOICA_RELEASE_KEY_PASSWORD (or the matching Gradle properties).",
            )
        }
        val store = requireNotNull(configuredProductionStoreFile)
        if (!store.isFile) {
            throw GradleException("Configured production keystore file does not exist.")
        }
        if (store == qaSigningStoreFile || releaseKeyAlias == "voica-qa") {
            throw GradleException("QA signing identity cannot be used for production.")
        }
        logger.lifecycle("Production signing configuration is present and isolated from the QA signer.")
    }
}

// Robolectric lazily fetches large android-all-instrumented runtime jars
// outside Gradle's dependency cache. Maven Central rate limits shared CI IPs
// with HTTP 429. Use the same Google-hosted Central mirror preferred upstream.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    // When CI stalls at the app test task, identify the last started test without
    // changing test selection, retry behavior, or the existing workflow timeout.
    testLogging {
        events("started", "failed", "skipped")
    }
    // A CI-only positive-path test must not reuse a cache entry from an ordinary
    // local run without the pinned public manifest. The content itself is checked
    // by the workflow and Kotlin codec, and its required/optional mode is an input.
    inputs.property("coreQaPinnedManifestRequired", providers.environmentVariable("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST").orElse("0"))
    inputs.property("coreQaPinnedManifestIdentity", providers.environmentVariable("WENZHI_COREQA_PINNED_MANIFEST_SHA256").orElse("absent"))
    systemProperty(
        "robolectric.dependency.repo.url",
        "https://maven-central.storage-download.googleapis.com/maven2",
    )
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
    }
}

dependencies {
    implementation(project(":core:protocol"))
    implementation(project(":core:ble"))
    implementation(project(":core:database"))
    implementation(project(":core:ai"))
    implementation(project(":core:audio"))
    implementation(project(":core:model"))
    implementation(project(":core:transcript"))
    implementation(project(":engine:opus"))
    implementation(project(":engine:media"))
    implementation(project(":engine:playback"))
    implementation(project(":engine:sherpa"))
    implementation(project(":engine:fsmn"))
    implementation(project(":engine:local-llm"))

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-process:2.10.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")

    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation(kotlin("test-junit"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.room:room-runtime:2.8.5")
    testImplementation("androidx.room:room-ktx:2.8.5")
    testImplementation("org.robolectric:robolectric:4.17")
}
