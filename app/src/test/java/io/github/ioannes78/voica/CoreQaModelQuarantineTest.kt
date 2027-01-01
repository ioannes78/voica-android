package io.github.ioannes78.voica

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class CoreQaModelQuarantineTest {
    private val root = Files.createTempDirectory("coreqa-quarantine-host").toFile()
    private val fixture = ByteArray(19) { (it * 7).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(fixture)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private val directory = File(root, "coreqa-model-quarantine")
    private val entry = File(directory, "candidate.quarantine")
    private fun writer(space: Long = Long.MAX_VALUE) =
        CoreQaQuarantineWriter(root, fixture.size.toLong(), sha) { space }

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun syntheticVerifiedStagingIsNeverInstalledOrTrustedAfterReopen() {
        val sentinel = File(root, "models").apply { mkdir() }.resolve("historical.txt")
        sentinel.writeText("preserve")
        val staging = writer()
        assertEquals(CoreQaQuarantinePresence.ABSENT, staging.inspect())
        assertFalse(directory.exists())
        val progress = mutableListOf<Long>()
        var closed = false
        val receipt = staging.stage({
            object : ByteArrayInputStream(fixture) {
                override fun close() { closed = true; super.close() }
            }
        }, {}, { copied, total ->
            assertEquals(fixture.size.toLong(), total)
            progress.add(copied)
        })
        assertTrue(closed)
        assertEquals(CoreQaQuarantineReceipt(fixture.size.toLong(), sha), receipt)
        assertEquals(fixture.size.toLong(), progress.last())
        assertArrayEquals(fixture, entry.readBytes())
        assertEquals(listOf("candidate.quarantine"), directory.list()!!.toList())
        val reopened = writer()
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, reopened.inspect())
        var opened = false
        assertThrows(IllegalStateException::class.java) {
            reopened.stage({ opened = true; ByteArrayInputStream(fixture) }, {})
        }
        assertFalse(opened)
        assertArrayEquals(fixture, entry.readBytes())
        reopened.discard()
        assertEquals(CoreQaQuarantinePresence.ABSENT, reopened.inspect())
        assertEquals("preserve", sentinel.readText())
        assertFalse(File(root, "model-install-journal").exists())
        println("COREQA_QUARANTINE_HOST syntheticOnly=true readbackValidated=true activation=false restartUntrusted=true")
    }

    @Test fun truncatedOversizedAndSameSizeTamperedStreamsAreClosedAndRemoved() {
        val sources = listOf(
            fixture.copyOf(fixture.size - 1),
            fixture.copyOf(fixture.size + 1),
            fixture.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() },
        )
        for (data in sources) {
            var closed = false
            assertThrows(IllegalStateException::class.java) {
                writer().stage({
                    object : ByteArrayInputStream(data) {
                        override fun close() { closed = true; super.close() }
                    }
                }, {})
            }
            assertTrue(closed)
            assertEquals(CoreQaQuarantinePresence.ABSENT, writer().inspect())
        }
    }

    @Test fun zeroProgressAndProviderReadFailureDoNotLeavePartialCandidate() {
        var closed = false
        assertThrows(IllegalStateException::class.java) {
            writer().stage({
                object : InputStream() {
                    override fun read() = 0
                    override fun read(b: ByteArray, off: Int, len: Int) = 0
                    override fun close() { closed = true }
                }
            }, {})
        }
        assertTrue(closed)
        assertFalse(entry.exists())
        assertThrows(IOException::class.java) {
            writer().stage({ throw IOException("host fixture provider failure") }, {})
        }
        assertFalse(entry.exists())
    }

    @Test fun cancellationAfterCopyAndReentrantDiscardCannotPublishCandidate() {
        var cancel = false
        val staging = writer()
        assertThrows(CancellationException::class.java) {
            staging.stage({ ByteArrayInputStream(fixture) }, {
                if (cancel) throw CancellationException("host fixture cancellation")
            }, { _, _ ->
                assertThrows(IllegalStateException::class.java) { writer().discard() }
                cancel = true
            })
        }
        assertFalse(entry.exists())
        assertEquals(CoreQaQuarantinePresence.ABSENT, staging.inspect())
        assertEquals(fixture.size.toLong(), staging.stage({ ByteArrayInputStream(fixture) }, {}).bytes)
    }

    @Test fun spaceFailureDeniesOpeningSourceAndLateSpaceLossCleansUp() {
        var opened = false
        val staging = writer(fixture.size.toLong() + 128L * 1024 * 1024 - 1L)
        assertThrows(IllegalStateException::class.java) {
            staging.stage({ opened = true; ByteArrayInputStream(fixture) }, {})
        }
        assertFalse(opened)
        assertFalse(entry.exists())
        var calls = 0
        val laterLoss = CoreQaQuarantineWriter(root, fixture.size.toLong(), sha) {
            if (calls++ == 0) Long.MAX_VALUE else 0L
        }
        assertThrows(IllegalStateException::class.java) {
            laterLoss.stage({ ByteArrayInputStream(fixture) }, {})
        }
        assertFalse(entry.exists())
    }

    @Test fun persistedReadbackTamperFailsEvenWithValidSourceDigest() {
        assertThrows(IllegalStateException::class.java) {
            writer().stage({ ByteArrayInputStream(fixture) }, {}, { copied, total ->
                if (copied == total) {
                    entry.writeBytes(fixture.copyOf().also { it[0] = 99.toByte() })
                }
            })
        }
        assertFalse(entry.exists())
    }

    @Test fun abandonedPartialFileRequiresExplicitDiscardWithoutAutomaticRecovery() {
        assertTrue(directory.mkdir())
        entry.writeBytes(byteArrayOf(1, 2))
        val staging = writer()
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, staging.inspect())
        var opened = false
        assertThrows(IllegalStateException::class.java) {
            staging.stage({ opened = true; ByteArrayInputStream(fixture) }, {})
        }
        assertFalse(opened)
        assertArrayEquals(byteArrayOf(1, 2), entry.readBytes())
        staging.discard()
        assertEquals(CoreQaQuarantinePresence.ABSENT, staging.inspect())
    }

    @Test fun unsafeDirectoryAndCandidateLinksDoNotTouchOtherRoot() {
        val outside = File(root, "unrelated").apply { mkdir() }
        val sentinel = outside.resolve("sentinel").apply { writeText("preserve") }
        Files.createSymbolicLink(directory.toPath(), outside.toPath())
        var opened = false
        assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer().inspect())
        assertThrows(IllegalStateException::class.java) {
            writer().stage({ opened = true; ByteArrayInputStream(fixture) }, {})
        }
        assertThrows(IllegalStateException::class.java) { writer().discard() }
        assertFalse(opened)
        assertEquals("preserve", sentinel.readText())
        Files.delete(directory.toPath())
        assertTrue(directory.mkdir())
        Files.createSymbolicLink(entry.toPath(), sentinel.toPath())
        assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer().inspect())
        assertThrows(IllegalStateException::class.java) {
            writer().stage({ opened = true; ByteArrayInputStream(fixture) }, {})
        }
        assertThrows(IllegalStateException::class.java) { writer().discard() }
        assertFalse(opened)
        assertEquals("preserve", sentinel.readText())
        Files.delete(entry.toPath())
    }

    @Test fun productWrapperRequiresExactPackageAndPinnedIdentityBeforeAnySourceOpen() {
        val pinned = CoreQaPinnedGemmaMetadata(
            STAGE17_GEMMA_4_E2B_CANDIDATE_ID, CoreQaPolicy.GEMMA_REVISION, "0.18.0",
            "gemma-4-E2B-it.litertlm", CoreQaPolicy.GEMMA_BYTES, CoreQaPolicy.GEMMA_SHA256,
        )
        assertThrows(IllegalArgumentException::class.java) {
            CoreQaPinnedModelQuarantine("io.github.ioannes78.voica.qa", root, pinned)
        }
        for (bad in listOf(pinned.copy(bytes = fixture.size.toLong()), pinned.copy(sha256 = sha),
            pinned.copy(fileName = "../model.bin"), pinned.copy(runtimeVersion = "0.19.0"),
            pinned.copy(revision = "other"), pinned.copy(modelId = "other"))) {
            assertThrows(IllegalArgumentException::class.java) {
                CoreQaPinnedModelQuarantine(CoreQaPolicy.PACKAGE, root, bad)
            }
        }
        assertFalse(directory.exists())
        val scoped = CoreQaPinnedModelQuarantine(CoreQaPolicy.PACKAGE, root, pinned) { 0L }
        var opened = false
        assertThrows(IllegalStateException::class.java) {
            scoped.stage({ opened = true; ByteArrayInputStream(fixture) }, {})
        }
        assertFalse(opened)
        assertFalse(entry.exists())
    }
}
