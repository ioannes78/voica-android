package io.github.ioannes78.voica

import io.github.ioannes78.voica.localllm.LiteRtLmRuntimeContract
import io.github.ioannes78.voica.model.ModelCatalog
import io.github.ioannes78.voica.model.ModelKind
import java.security.MessageDigest

/**
 * Exact package-specific contracts for the proposed independent core-product QA.
 * CQ1–CQ4 are preflight-only; none of these constants grants native execution.
 */
internal object CoreQaPolicy {
    const val PACKAGE = "io.github.ioannes78.voica.coreqa"
    const val MANIFEST_SHA256 = "58c6399afdc9898482d040abb585f74d8437b4a5eaaaf6728d471c212318614a"
    const val GEMMA_SHA256 = "ab7838cdfc8f77e54d8ca45eadceb20452d9f01e4bfade03e5dce27911b27e42"
    const val GEMMA_BYTES = 2_583_085_056L
    const val GEMMA_REVISION = "7fa1d78473894f7e736a21d920c3aa80f950c0db"

    fun isCoreQa(applicationId: String): Boolean = applicationId == PACKAGE

    fun exportDirectory(applicationId: String): String =
        if (isCoreQa(applicationId)) "WENZHI-CoreQA" else "WENZHI"

    // CQ6 must not perform automatic network checks/installs or write arbitrary SAF targets.
    // Exact package only; existing product, historical QA and lab behavior stays unchanged.
    fun allowsAutomaticModelUpdates(applicationId: String): Boolean = !isCoreQa(applicationId)
    fun allowsCustomExport(applicationId: String): Boolean = !isCoreQa(applicationId)
    const val CUSTOM_EXPORT_DENIED = "CoreQA 仅允许导出到独立默认下载目录"

    // CQ6 prerequisite build: deny before touching native owners or model state.
    // A later reviewed product build needs an explicit new admission contract.
    // Do not derive execution authorization from package presence, a clean journal,
    // a preference, a successful preflight, or a debug intent.
    // Full manager construction registers durable installers/startup recovery.
    // CoreQA must use its separate read-only catalog, not that runtime.
    fun allowsFullModelManager(applicationId: String): Boolean = !isCoreQa(applicationId)
    fun allowsNativeModelValidation(applicationId: String): Boolean = !isCoreQa(applicationId)
    fun allowsLocalLlmExecution(applicationId: String): Boolean = !isCoreQa(applicationId)
    fun allowsOfflineQa(applicationId: String): Boolean = !isCoreQa(applicationId)
    const val EXECUTION_DENIED = "CoreQA 尚未获得真机执行授权"

    // Build-time denial. A separate reviewed build and actual installation grant
    // are mandatory; a local confirmation or a fixture is not authority.
    fun allowsProductModelInstallation(applicationId: String): Boolean = isCoreQa(applicationId) && false
    fun allowsProductSpeechImport(applicationId: String): Boolean = isCoreQa(applicationId) && false
    fun allowsProductGemmaImport(applicationId: String): Boolean = isCoreQa(applicationId) && false
    fun allowsProductGemmaDiscard(applicationId: String): Boolean = isCoreQa(applicationId) && false
    /** T-A code integration is not authorization to bind or execute a CPU validator. */
    fun allowsProductCpuValidation(applicationId: String): Boolean = isCoreQa(applicationId) && false
    // Business inference is independently gated; validator evidence does not grant it.
    fun allowsProductFileInference(applicationId: String): Boolean = isCoreQa(applicationId) && false
    fun allowsProductDiarizationInference(applicationId: String): Boolean = isCoreQa(applicationId) && false
    fun allowsProductSummaryInference(applicationId: String): Boolean = isCoreQa(applicationId) && false

    // R3 library only: bounded PCM WAV from a user-selected local Android provider.
    // Provider identity is not proof of file provenance; operator must use fresh fixtures.
    const val LIBRARY_MAX_IMPORT_BYTES = 64L * 1024 * 1024
    fun allowsImportProvider(applicationId: String, scheme: String?, authority: String?): Boolean =
        !isCoreQa(applicationId) || (scheme == "content" && authority in setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
            "com.android.providers.media.documents",
        ))
    // Model selection is stricter than recording import: only exact package and
    // Android local document authorities; this is not proof of file provenance.
    fun allowsModelDocument(applicationId: String, scheme: String?, authority: String?): Boolean =
        isCoreQa(applicationId) && scheme == "content" && authority in setOf(
            "com.android.externalstorage.documents",
            "com.android.providers.downloads.documents",
        )

    fun allowsImportContainer(applicationId: String, isWav: Boolean): Boolean =
        !isCoreQa(applicationId) || isWav
    fun allowsImportSize(applicationId: String, bytes: Long): Boolean =
        !isCoreQa(applicationId) || bytes in 0..LIBRARY_MAX_IMPORT_BYTES

    // Room stores AudioAssetRole constants as strings, not an enum/object type.
    fun allowsCanonicalSource(role: String, container: String?, bytes: Long): Boolean =
        role == io.github.ioannes78.voica.database.AudioAssetRole.IMPORTED_ORIGINAL &&
            container == "WAV" && bytes in 1..LIBRARY_MAX_IMPORT_BYTES

    fun requirePinnedManifestText(text: String): String {
        val actual = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        require(actual == MANIFEST_SHA256) { "CoreQA model manifest pin mismatch" }
        return text
    }

    fun requirePinnedGemma(catalog: ModelCatalog): ModelCatalog {
        val model = catalog.models.filter { it.kind == ModelKind.LOCAL_LLM }.single()
        require(model.modelId == STAGE17_GEMMA_4_E2B_CANDIDATE_ID &&
            model.version == GEMMA_REVISION && model.revision == 1L &&
            model.runtimeId == LiteRtLmRuntimeContract.RUNTIME_ID &&
            model.runtimeVersionMin == "0.18.0" && model.runtimeVersionMax == "0.18.0" &&
            model.sourceType == io.github.ioannes78.voica.model.ModelSourceType.MANAGED_DOWNLOAD &&
            model.packageFormat == io.github.ioannes78.voica.model.ModelPackageFormat.SINGLE_FILE &&
            model.abis == setOf("arm64-v8a") && !model.autoUpdateEligible &&
            model.packageSha256 == GEMMA_SHA256 &&
            model.downloadSizeBytes == GEMMA_BYTES &&
            model.installedSizeBytes == GEMMA_BYTES) { "CoreQA Gemma identity mismatch" }
        val file = model.files.single()
        require(file.relativePath == "gemma-4-E2B-it.litertlm" &&
            file.sizeBytes == GEMMA_BYTES && file.sha256 == GEMMA_SHA256) {
            "CoreQA Gemma file mismatch"
        }
        return catalog
    }
}
