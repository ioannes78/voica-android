package io.github.ioannes78.voica.model

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import java.util.concurrent.CancellationException
import java.util.Properties
import org.junit.Test

class ModelPackageExtractorTest {
    private val root = Files.createTempDirectory("voica-model-package").toFile()

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun zipExtractsOnlyWhitelistedPackagePaths() {
        val payload = "model".toByteArray()
        val packageFile = File(root, "model.zip")
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("upstream/model.onnx"))
            zip.write(payload)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("upstream/test.wav"))
            zip.write(ByteArray(1024))
            zip.closeEntry()
        }

        val descriptor =
            descriptor(
                packageFormat = ModelPackageFormat.ZIP,
                packageFile = packageFile,
                installedBytes = payload,
                packagePath = "upstream/model.onnx",
            )
        val storage = ModelStorage(File(root, "managed"))
        val staging = storage.createStagingDirectory(descriptor)

        val extractor = ModelPackageExtractor()
        extractor.verifyPackage(descriptor, packageFile)
        extractor.extract(descriptor, packageFile, staging)

        assertEquals("model", File(staging, "model.onnx").readText())
        assertFalse(File(staging, "test.wav").exists())
        assertEquals(
            ModelVerificationResult.Valid,
            storage.verifyDirectory(descriptor, staging),
        )
    }

    @Test
    fun tarBz2MapsUpstreamRootToInstalledRelativePath() {
        val payload = "sense".toByteArray()
        val packageFile = File(root, "sense.tar.bz2")
        BZip2CompressorOutputStream(packageFile.outputStream()).use { bzip ->
            TarArchiveOutputStream(bzip).use { tar ->
                val entry = TarArchiveEntry("upstream/model.int8.onnx")
                entry.size = payload.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(payload)
                tar.closeArchiveEntry()
                tar.finish()
            }
        }

        val descriptor =
            descriptor(
                packageFormat = ModelPackageFormat.TAR_BZ2,
                packageFile = packageFile,
                installedBytes = payload,
                packagePath = "upstream/model.int8.onnx",
            )
        val storage = ModelStorage(File(root, "managed-tar"))
        val staging = storage.createStagingDirectory(descriptor)

        val extractor = ModelPackageExtractor()
        extractor.verifyPackage(descriptor, packageFile)
        extractor.extract(descriptor, packageFile, staging)

        assertEquals("sense", File(staging, "model.onnx").readText())
        assertEquals(
            ModelVerificationResult.Valid,
            storage.verifyDirectory(descriptor, staging),
        )
    }

    @Test
    fun singleFilePackageIsVerifiedBeforeExtraction() {
        val payload = "vad".toByteArray()
        val packageFile = File(root, "silero.onnx").apply { writeBytes(payload) }
        val descriptor =
            descriptor(
                packageFormat = ModelPackageFormat.SINGLE_FILE,
                packageFile = packageFile,
                installedBytes = payload,
                packagePath = "silero.onnx",
            )
        val storage = ModelStorage(File(root, "managed-single"))
        val staging = storage.createStagingDirectory(descriptor)

        ModelPackageExtractor().apply {
            verifyPackage(descriptor, packageFile)
            extract(descriptor, packageFile, staging)
        }

        assertTrue(File(staging, "model.onnx").isFile)
    }

    @Test
    fun scopedLocalPackageStagesExactFilesAndSnapshotWithoutActivationOrSourceDeletion() {
        val payload = "local fixture only".toByteArray()
        val packageFile = File(root, "isolated-local.zip")
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("upstream/model.onnx"))
            zip.write(payload)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("upstream/ignored.txt"))
            zip.write(byteArrayOf(3, 5))
            zip.closeEntry()
        }
        val descriptor = descriptor(ModelPackageFormat.ZIP, packageFile, payload, "upstream/model.onnx")
        val snapshot = ModelDescriptorSnapshot(descriptor, "a".repeat(64))
        val rootDir = File(root, "scoped-zip")
        val storage = ModelStorage(rootDir)
        val original = packageFile.readBytes().toList()
        val staging = storage.stageVerifiedLocalPackage(snapshot, packageFile) {}
        assertEquals("local fixture only", File(staging, "model.onnx").readText())
        assertFalse(File(staging, "ignored.txt").exists())
        val properties = Properties()
        File(staging, ".voica-model-descriptor.properties").inputStream().use { properties.load(it) }
        assertEquals(snapshot, ModelDescriptorSnapshotCodec.decode(properties))
        assertEquals(ModelVerificationResult.Valid, storage.verifyDirectory(descriptor, staging))
        assertTrue(File(rootDir, "installed").listFiles().orEmpty().isEmpty())
        assertTrue(File(rootDir, "state").listFiles().orEmpty().isEmpty())
        assertEquals(original, packageFile.readBytes().toList())
        assertThrows(IllegalStateException::class.java) {
            storage.stageVerifiedLocalPackage(snapshot, packageFile) {}
        }
        assertEquals("local fixture only", File(staging, "model.onnx").readText())
    }

    @Test
    fun scopedLocalSingleFileAndTarUseSamePackageMappingAndKeepSources() {
        val payload = "local".toByteArray()
        val single = File(root, "single-local.onnx").apply { writeBytes(payload) }
        val tarFile = File(root, "local.tar.bz2")
        BZip2CompressorOutputStream(tarFile.outputStream()).use { bzip ->
            TarArchiveOutputStream(bzip).use { tar ->
                val entry = TarArchiveEntry("upstream/model.int8.onnx")
                entry.size = payload.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(payload)
                tar.closeArchiveEntry()
                tar.finish()
            }
        }
        for ((format, file, entry) in listOf(
            Triple(ModelPackageFormat.SINGLE_FILE, single, single.name),
            Triple(ModelPackageFormat.TAR_BZ2, tarFile, "upstream/model.int8.onnx"),
        )) {
            val descriptor = descriptor(format, file, payload, entry)
            val storage = ModelStorage(File(root, "scoped-${format.name}"))
            val staged = storage.stageVerifiedLocalPackage(ModelDescriptorSnapshot(descriptor, "b".repeat(64)), file) {}
            assertEquals(payload.toList(), File(staged, "model.onnx").readBytes().toList())
            assertTrue(file.isFile)
            assertEquals(null, storage.activeDirectory(descriptor.modelId))
        }
    }

    @Test
    fun scopedLocalDuplicateExpectedEntryAndCorruptPackagePreserveSourceWithoutSnapshot() {
        val payload = "fixture".toByteArray()
        val packageFile = File(root, "duplicate.zip")
        ZipOutputStream(packageFile.outputStream()).use { zip ->
            for (entry in listOf("upstream/model.onnx", "./upstream/model.onnx")) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(payload)
                zip.closeEntry()
            }
        }
        val descriptor = descriptor(ModelPackageFormat.ZIP, packageFile, payload, "upstream/model.onnx")
        for ((suffix, candidate) in listOf("duplicate" to descriptor,
            "corrupt" to descriptor.copy(packageSha256 = "0".repeat(64)))) {
            val rootDir = File(root, "scoped-$suffix")
            val storage = ModelStorage(rootDir)
            val before = packageFile.readBytes().toList()
            assertThrows(IllegalStateException::class.java) {
                storage.stageVerifiedLocalPackage(ModelDescriptorSnapshot(candidate, "c".repeat(64)), packageFile) {}
            }
            val staging = File(rootDir, ".staging/fixture-1-v1")
            assertTrue(staging.isDirectory)
            assertFalse(File(staging, ".voica-model-descriptor.properties").exists())
            assertEquals(before, packageFile.readBytes().toList())
            assertTrue(File(rootDir, "installed").listFiles().orEmpty().isEmpty())
            assertTrue(File(rootDir, "state").listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun scopedLocalCancellationLeavesPartialFilesAndDeniesRetryWithoutRecovery() {
        val payload = ByteArray(200_000) { (it % 17).toByte() }
        val packageFile = File(root, "cancel-local.onnx").apply { writeBytes(payload) }
        val descriptor = descriptor(ModelPackageFormat.SINGLE_FILE, packageFile, payload, packageFile.name)
        val rootDir = File(root, "scoped-cancel")
        val stageFile = File(rootDir, ".staging/fixture-1-v1/model.onnx")
        val storage = ModelStorage(rootDir)
        val snapshot = ModelDescriptorSnapshot(descriptor, "d".repeat(64))
        assertThrows(CancellationException::class.java) {
            storage.stageVerifiedLocalPackage(snapshot, packageFile) {
                if (stageFile.length() > 0) throw CancellationException("fixture cancel")
            }
        }
        assertTrue(stageFile.length() in 1L until payload.size.toLong())
        assertEquals(payload.toList(), packageFile.readBytes().toList())
        assertFalse(File(stageFile.parentFile, ".voica-model-descriptor.properties").exists())
        assertThrows(IllegalStateException::class.java) {
            storage.stageVerifiedLocalPackage(snapshot, packageFile) {}
        }
        assertTrue(stageFile.exists())
    }

    @Test
    fun scopedLocalPromotionRejectsTamperingAndTargetConflictsWithoutDeletion() {
        val payload = "promotion fixture".toByteArray()
        val packageFile = File(root, "promotion.bin").apply { writeBytes(payload) }
        val candidate = descriptor(ModelPackageFormat.SINGLE_FILE, packageFile, payload, packageFile.name)
        val snapshot = ModelDescriptorSnapshot(candidate, "e".repeat(64))
        val models = File(root, "promotion-models")
        val storage = ModelStorage(models)
        val stage = storage.stageVerifiedLocalPackage(snapshot, packageFile) {}
        assertEquals(LocalUnconfirmedModelLocation.STAGED, storage.inspectLocalUnconfirmedModel(snapshot) {})
        val target = File(models, "installed/fixture/1-v1")
        assertTrue(target.mkdirs())
        assertThrows(IllegalStateException::class.java) { storage.promoteLocalUnconfirmedModel(snapshot) {} }
        assertTrue(stage.isDirectory)
        assertTrue(target.isDirectory)
        assertTrue(target.delete()) // fixture removes its own empty conflict
        File(stage, "model.onnx").writeBytes(ByteArray(payload.size))
        assertThrows(IllegalStateException::class.java) { storage.promoteLocalUnconfirmedModel(snapshot) {} }
        assertTrue(stage.isDirectory)
        assertTrue(packageFile.isFile)
        File(stage, "model.onnx").writeBytes(payload)
        assertEquals(LocalUnconfirmedModelLocation.INSTALLED, storage.promoteLocalUnconfirmedModel(snapshot) {})
        assertFalse(stage.exists())
        assertFalse(File(target, ".confirmed-good").exists())
        assertEquals(null, storage.activeDirectory(candidate.modelId))
        assertEquals(payload.toList(), packageFile.readBytes().toList())
    }

    private fun descriptor(
        packageFormat: ModelPackageFormat,
        packageFile: File,
        installedBytes: ByteArray,
        packagePath: String,
    ) =
        ModelDescriptor(
            modelId = "fixture",
            kind = ModelKind.ASR_STREAMING,
            displayName = "Fixture",
            version = "v1",
            revision = 1,
            runtimeId = "sherpa-onnx",
            runtimeVersionMin = "1.13.8",
            runtimeVersionMax = null,
            languages = setOf("zh"),
            capabilities = ModelCapabilities(),
            sourceType = ModelSourceType.MANAGED_DOWNLOAD,
            builtinAssetPath = null,
            packageFormat = packageFormat,
            downloadUrl = "https://example.invalid/model",
            mirrors = emptyList(),
            downloadSizeBytes = packageFile.length(),
            installedSizeBytes = installedBytes.size.toLong(),
            packageSha256 = sha256Hex(packageFile),
            files =
                listOf(
                    ModelFileDescriptor(
                        relativePath = "model.onnx",
                        sizeBytes = installedBytes.size.toLong(),
                        sha256 = sha256(installedBytes),
                        packagePath = packagePath,
                    ),
                ),
            abis = setOf("arm64-v8a"),
            minSdk = 26,
            appVersionMin = 20,
            appVersionMax = null,
            licenseId = "Apache-2.0",
            licenseUrl = null,
            sourceUrl = "https://example.invalid/source",
            homepage = null,
            attribution = "fixture",
            redistributionPolicy = RedistributionPolicy.UPSTREAM_ONLY,
            releaseChannel = "production",
            autoUpdateEligible = false,
        )

    private fun sha256(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }
}
