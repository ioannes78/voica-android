package io.github.ioannes78.voica

import io.github.ioannes78.voica.model.ModelCatalogCodec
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
        val catalog = CoreQaPolicy.requirePinnedGemma(
            ModelCatalogCodec.decode(CoreQaPolicy.requirePinnedManifestText(raw.toString(Charsets.UTF_8))),
        )
        val gemma = requireNotNull(catalog.model(STAGE17_GEMMA_4_E2B_CANDIDATE_ID))
        // Snapshot digest retains the existing ModelInstallBackend semantic (models payload digest).
        // The different exact raw-asset SHA above is an independent provenance requirement.
        return ModelDescriptorSnapshot(gemma, catalog.manifestDigest)
    }
}
