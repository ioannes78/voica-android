package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelCatalog
import io.github.ioannes78.voica.model.ModelCatalogCodec
import io.github.ioannes78.voica.model.ModelKind
import io.github.ioannes78.voica.model.ModelSourceType
import io.github.ioannes78.voica.model.ModelDescriptor
import io.github.ioannes78.voica.model.ModelDescriptorSnapshot
import java.io.InputStream
import java.security.MessageDigest

/** Display-only projection. No download URL, environment, local model path, or install capability. */
internal data class CoreQaPinnedGemmaMetadata(
    val modelId: String,
    val revision: String,
    val runtimeVersion: String,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
)

/** Metadata only: no local paths, URLs, install state or runnable handle. */
internal data class CoreQaProductModelMetadata(
    val modelId: String,
    val displayName: String,
    val kind: ModelKind,
    val version: String,
    val revision: Long,
    val runtimeId: String,
    val runtimeVersionMin: String?,
    val runtimeVersionMax: String?,
    val installedSizeBytes: Long,
    val fileCount: Int,
    val sourceType: ModelSourceType,
)

internal data class CoreQaProductModelInventory(
    val gemma: CoreQaPinnedGemmaMetadata,
    val speechModels: List<CoreQaProductModelMetadata>,
)

/**
 * CQ6-R5: bounded reader for the exact published metadata asset embedded by the
 * CoreQA product build. No network, model storage, installer or native owner.
 * A validated catalog is NOT a validated/installed/executable model.
 */
internal object CoreQaPinnedModelCatalog {
    const val ASSET_NAME = "coreqa-pinned-model-catalog.json"
    const val MANIFEST_BYTES = 29_589

    fun read(input: InputStream): CoreQaPinnedGemmaMetadata {
        val gemma = readInstallReviewSnapshot(input).descriptor
        return projectGemma(gemma)
    }

    /**
     * Product integration A1/A2: use the SAME raw-pinned bytes and production
     * model allowlist as the existing app. This is an inventory, not availability.
     * Missing product identities deny the inventory rather than substituting models.
     */
    fun readProductInventory(input: InputStream): CoreQaProductModelInventory {
        val catalog = readPinnedCatalog(input)
        val speechIds = allowedModelIdsForManifest(productionManifestPinned = true)
        val speechModels = speechIds.map { id ->
            val model = requireProductSpeechDescriptor(catalog, id)
            CoreQaProductModelMetadata(
                modelId = model.modelId,
                displayName = model.displayName,
                kind = model.kind,
                version = model.version,
                revision = model.revision,
                runtimeId = model.runtimeId,
                runtimeVersionMin = model.runtimeVersionMin,
                runtimeVersionMax = model.runtimeVersionMax,
                installedSizeBytes = model.installedSizeBytes,
                fileCount = model.files.size,
                sourceType = model.sourceType,
            )
        }.sortedWith(compareBy({ it.kind.ordinal }, { it.modelId }))
        return CoreQaProductModelInventory(
            gemma = projectGemma(requireNotNull(catalog.model(STAGE17_GEMMA_4_E2B_CANDIDATE_ID))),
            speechModels = speechModels,
        )
    }

    /**
     * Future scoped installer input: exact existing descriptor and digest, not
     * permission to read weights, create a directory, install or activate.
     * Never accepts historical or debug-only speech models.
     */
    fun readSpeechInstallReviewSnapshot(input: InputStream, modelId: String): ModelDescriptorSnapshot {
        val catalog = readPinnedCatalog(input)
        return ModelDescriptorSnapshot(requireProductSpeechDescriptor(catalog, modelId), catalog.manifestDigest)
    }

    /** Full exact-pin snapshots for the scoped product install transaction, not authorization. */
    internal fun readProductInstallSnapshots(input: InputStream): Map<String, ModelDescriptorSnapshot> {
        val catalog = readPinnedCatalog(input)
        val speech = allowedModelIdsForManifest(productionManifestPinned = true).map { requireProductSpeechDescriptor(catalog, it) }
        val gemma = requireNotNull(catalog.model(STAGE17_GEMMA_4_E2B_CANDIDATE_ID))
        return (speech + gemma).associate { it.modelId to ModelDescriptorSnapshot(it, catalog.manifestDigest) }
    }

    private fun requireProductSpeechDescriptor(catalog: ModelCatalog, modelId: String): ModelDescriptor {
        require(modelId in allowedModelIdsForManifest(productionManifestPinned = true)) {
            "CoreQA speech model outside production allowlist"
        }
        val model = requireNotNull(catalog.model(modelId)) { "CoreQA product catalog identity missing: $modelId" }
        require(model.kind != ModelKind.LOCAL_LLM && !model.deprecated) {
            "CoreQA product speech descriptor not eligible: $modelId"
        }
        return model
    }

    private fun projectGemma(gemma: ModelDescriptor): CoreQaPinnedGemmaMetadata {
        val file = gemma.files.single()
        return CoreQaPinnedGemmaMetadata(
            modelId = gemma.modelId,
            revision = gemma.version,
            runtimeVersion = requireNotNull(gemma.runtimeVersionMin),
            fileName = file.relativePath,
            bytes = file.sizeBytes,
            sha256 = requireNotNull(file.sha256),
        )
    }

    /** Exact descriptor snapshot for offline host recovery review; never an install or download permit. */
    fun readInstallReviewSnapshot(input: InputStream): ModelDescriptorSnapshot {
        val catalog = readPinnedCatalog(input)
        val gemma = requireNotNull(catalog.model(STAGE17_GEMMA_4_E2B_CANDIDATE_ID))
        // Snapshot digest retains the existing ModelInstallBackend semantic (models payload digest).
        // The different exact raw-asset SHA below is an independent provenance requirement.
        return ModelDescriptorSnapshot(gemma, catalog.manifestDigest)
    }

    private fun readPinnedCatalog(input: InputStream): ModelCatalog {
        val raw = input.use { stream ->
            val bytes = ByteArray(MANIFEST_BYTES)
            var offset = 0
            while (offset < bytes.size) {
                val count = stream.read(bytes, offset, bytes.size - offset)
                require(count > 0) { "CoreQA catalog size mismatch" }
                offset += count
            }
            require(stream.read() == -1) { "CoreQA catalog length exceeds pin" }
            bytes
        }
        val actual = MessageDigest.getInstance("SHA-256").digest(raw)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        require(actual == CoreQaPolicy.MANIFEST_SHA256) { "CoreQA catalog raw-byte pin mismatch" }
        return CoreQaPolicy.requirePinnedGemma(
            ModelCatalogCodec.decode(CoreQaPolicy.requirePinnedManifestText(raw.toString(Charsets.UTF_8))),
        )
    }
}
