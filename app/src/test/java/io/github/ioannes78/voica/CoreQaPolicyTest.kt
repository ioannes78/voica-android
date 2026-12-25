package io.github.ioannes78.voica

import java.io.File
import java.io.ByteArrayInputStream
import io.github.ioannes78.voica.model.ModelCatalogCodec
import org.junit.Assert.*
import org.junit.Test

class CoreQaPolicyTest {
    @Test fun exactIdentityAndDefaultExportIsolation() {
        val id = CoreQaPolicy.PACKAGE
        assertTrue(CoreQaPolicy.isCoreQa(id))
        assertEquals("WENZHI-CoreQA", CoreQaPolicy.exportDirectory(id))
        for (other in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "$id.qa", "example.coreqa")) {
            assertFalse(CoreQaPolicy.isCoreQa(other))
            assertEquals("WENZHI", CoreQaPolicy.exportDirectory(other))
        }
    }

    @Test fun coreQaNeverEntersLegacyExperimentGates() {
        val id = CoreQaPolicy.PACKAGE
        assertFalse(stage17P0LocalLlmEntryVisible(id))
        assertFalse(stage17P1LocalLlmEntryVisible(id))
        assertFalse(Stage17P2LMockContract.allowPackage(id))
        assertFalse(Stage17P2M4BContract.allowPackage(id))
        assertFalse(Stage17P2M4BContract.isLabPackage(id))
        assertFalse(Stage17P2M4BContract.IPC_ADMISSION_ENABLED)
        assertFalse(Stage17P2M4BContract.FAULT_INJECTION_ENABLED)
        assertFalse(Stage17P2LMockContract.NATIVE_EXECUTION_ENABLED)
    }

    @Test fun coreQaDeniesAutomaticUpdatesAndArbitraryExportOnlyForExactPackage() {
        assertFalse(CoreQaPolicy.allowsAutomaticModelUpdates(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsCustomExport(CoreQaPolicy.PACKAGE))
        for (id in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "example.coreqa", "${CoreQaPolicy.PACKAGE}.other")) {
            assertTrue(CoreQaPolicy.allowsAutomaticModelUpdates(id))
            assertTrue(CoreQaPolicy.allowsCustomExport(id))
        }
    }

    @Test fun prerequisiteBuildDeniesAllCoreQaNativeAndQaEntryPolicies() {
        val id = CoreQaPolicy.PACKAGE
        assertFalse(CoreQaPolicy.allowsFullModelManager(id))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(id))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(id))
        assertFalse(CoreQaPolicy.allowsOfflineQa(id))
        for (other in listOf("io.github.ioannes78.voica", "io.github.ioannes78.voica.qa",
            "io.github.ioannes78.voica.m4blab", "example.coreqa", "$id.other")) {
            assertTrue(CoreQaPolicy.allowsFullModelManager(other))
            assertTrue(CoreQaPolicy.allowsNativeModelValidation(other))
            assertTrue(CoreQaPolicy.allowsLocalLlmExecution(other))
            assertTrue(CoreQaPolicy.allowsOfflineQa(other))
        }
    }

    @Test fun localLibraryCandidateRejectsNonlocalAndNonWavAndOversizeBeforeNativePaths() {
        val id = CoreQaPolicy.PACKAGE
        assertTrue(CoreQaPolicy.allowsImportProvider(id, "content", "com.android.externalstorage.documents"))
        assertTrue(CoreQaPolicy.allowsImportProvider(id, "content", "com.android.providers.downloads.documents"))
        assertFalse(CoreQaPolicy.allowsImportProvider(id, "content", "com.google.android.apps.docs.storage"))
        assertFalse(CoreQaPolicy.allowsImportProvider(id, "file", null))
        assertFalse(CoreQaPolicy.allowsImportProvider(id, "content", "io.github.ioannes78.voica.qa.fileprovider"))
        assertTrue(CoreQaPolicy.allowsImportContainer(id, true))
        assertFalse(CoreQaPolicy.allowsImportContainer(id, false))
        assertTrue(CoreQaPolicy.allowsImportSize(id, CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES))
        assertFalse(CoreQaPolicy.allowsImportSize(id, CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES + 1))
        assertTrue(CoreQaPolicy.allowsImportProvider("io.github.ioannes78.voica.qa", "content", "other"))
        assertTrue(CoreQaPolicy.allowsImportContainer("io.github.ioannes78.voica", false))
        assertTrue(CoreQaPolicy.allowsImportSize("io.github.ioannes78.voica", Long.MAX_VALUE))
    }

    @Test fun coreQaCanonicalAdmissionNeverAllowsDeviceOrCompressedSource() {
        val imported = io.github.ioannes78.voica.database.AudioAssetRole.IMPORTED_ORIGINAL
        val device = io.github.ioannes78.voica.database.AudioAssetRole.DEVICE_OPUS
        assertTrue(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "RAW_OPUS", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "MP3", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(device, "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(io.github.ioannes78.voica.database.AudioAssetRole.DEVICE_WAV, "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource("UNKNOWN", "WAV", 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, null, 44L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "wav", 44L))
        assertTrue(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", 0L))
        assertFalse(CoreQaPolicy.allowsCanonicalSource(imported, "WAV", CoreQaPolicy.LIBRARY_MAX_IMPORT_BYTES + 1L))
    }

    @Test fun exactPublishedManifestPositivePath() {
        val file = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI must supply the exact published manifest", file)
        }
        if (file == null) return
        val source = File(file).readText(Charsets.UTF_8)
        val catalog = ModelCatalogCodec.decode(CoreQaPolicy.requirePinnedManifestText(source))
        assertSame(catalog, CoreQaPolicy.requirePinnedGemma(catalog))
        val gemma = requireNotNull(catalog.model(STAGE17_GEMMA_4_E2B_CANDIDATE_ID))
        val projected = CoreQaPinnedModelCatalog.read(File(file).inputStream())
        assertEquals(gemma.modelId, projected.modelId)
        assertEquals(CoreQaPolicy.GEMMA_REVISION, projected.revision)
        assertEquals("0.18.0", projected.runtimeVersion)
        assertEquals("gemma-4-E2B-it.litertlm", projected.fileName)
        assertEquals(CoreQaPolicy.GEMMA_BYTES, projected.bytes)
        assertEquals(CoreQaPolicy.GEMMA_SHA256, projected.sha256)
        // A one-byte same-size mutation is rejected by the runtime asset reader.
        val corrupted = File(file).readBytes()
        corrupted[0] = (corrupted[0].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaPinnedModelCatalog.read(ByteArrayInputStream(corrupted))
        }
        println("COREQA_OFFLINE_CATALOG_READER realPinnedAsset=true displayOnly=true sameSizeTamperRejected=true")
        for (mutation in listOf(
            gemma.copy(revision = 2),
            gemma.copy(runtimeVersionMax = "0.19.0"),
            gemma.copy(autoUpdateEligible = true),
            gemma.copy(packageSha256 = "a".repeat(64)),
            gemma.copy(files = gemma.files.map { it.copy(sha256 = "b".repeat(64)) }),
        )) {
            try {
                CoreQaPolicy.requirePinnedGemma(catalog.copy(models = catalog.models.map {
                    if (it.modelId == gemma.modelId) mutation else it
                }))
                fail("Mutated Gemma descriptor accepted")
            } catch (_: IllegalArgumentException) {
                // identity must be exact
            }
        }
        println("COREQA_PINNED_MANIFEST actualPublishedAsset=true identityValidated=true mutationsRejected=5")
    }

    @Test fun productInventoryUsesPinnedProductionSpeechMatrixWithoutExecution() {
        val file = System.getenv("WENZHI_COREQA_PINNED_MANIFEST")
        if (System.getenv("WENZHI_COREQA_REQUIRE_PINNED_MANIFEST") == "1") {
            assertNotNull("CI must supply the exact published manifest", file)
        }
        if (file == null) return
        val asset = File(file)
        val inventory = CoreQaPinnedModelCatalog.readProductInventory(asset.inputStream())
        val expected = setOf(
            "silero-vad-int8", "fsmn-vad-int8", "ct-transformer-zh-en-int8",
            "sensevoice-2024-int8", "funasr-nano-int8", "zipformer-small-bilingual",
            "zipformer-large-zh-ctc-int8", "pyannote-segmentation-3-int8",
            "3dspeaker-campplus-zh-cn-16k",
        )
        assertEquals(expected, inventory.speechModels.map { it.modelId }.toSet())
        assertEquals(expected.size, inventory.speechModels.size)
        assertEquals(CoreQaPolicy.GEMMA_SHA256, inventory.gemma.sha256)
        assertEquals(CoreQaPinnedModelCatalog.read(asset.inputStream()), inventory.gemma)
        assertTrue(inventory.speechModels.all { it.fileCount > 0 && it.installedSizeBytes > 0 })
        val funasr = inventory.speechModels.single { it.modelId == "funasr-nano-int8" }
        assertEquals(2L, funasr.revision)
        assertEquals(9, funasr.fileCount)
        assertEquals(1_065_214_619L, funasr.installedSizeBytes)
        val review = CoreQaPinnedModelCatalog.readSpeechInstallReviewSnapshot(asset.inputStream(), funasr.modelId)
        assertEquals(funasr.revision, review.descriptor.revision)
        assertEquals("de14e7c05aa62f29ca27e56467adb48d3351938eab35b9d76eec87eaee568e7b",
            review.descriptor.packageSha256)
        assertEquals(CoreQaPinnedModelCatalog.readInstallReviewSnapshot(asset.inputStream()).manifestDigest,
            review.manifestDigest)
        for (excluded in listOf("3dspeaker-eres2net-base-zh-cn-16k", "ten-vad-fp32",
            STAGE17_GEMMA_4_E2B_CANDIDATE_ID, "unknown")) {
            assertThrows(IllegalArgumentException::class.java) {
                CoreQaPinnedModelCatalog.readSpeechInstallReviewSnapshot(asset.inputStream(), excluded)
            }
        }
        val tampered = asset.readBytes().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaPinnedModelCatalog.readProductInventory(ByteArrayInputStream(tampered))
        }
        println("COREQA_PRODUCT_MODEL_INVENTORY pinned=true speechCount=9 funasrR2=true metadataOnly=true execution=false")
    }

    @Test fun offlineCatalogReaderRejectsTruncatedOversizedAndBadDigestAndClosesStream() {
        for (length in listOf(0, CoreQaPinnedModelCatalog.MANIFEST_BYTES - 1,
            CoreQaPinnedModelCatalog.MANIFEST_BYTES, CoreQaPinnedModelCatalog.MANIFEST_BYTES + 1)) {
            var closed = false
            val stream = object : ByteArrayInputStream(ByteArray(length)) {
                override fun close() { closed = true; super.close() }
            }
            assertThrows(IllegalArgumentException::class.java) {
                CoreQaPinnedModelCatalog.read(stream)
            }
            assertTrue("catalog stream must close", closed)
        }
    }

    @Test fun manifestTamperFailsBeforeDecode() {
        for (text in listOf("", "{}", "not pinned", CoreQaPolicy.MANIFEST_SHA256)) {
            try {
                CoreQaPolicy.requirePinnedManifestText(text)
                fail("Unpinned content accepted")
            } catch (_: IllegalArgumentException) {
                // exact asset digest is mandatory
            }
        }
    }
}
