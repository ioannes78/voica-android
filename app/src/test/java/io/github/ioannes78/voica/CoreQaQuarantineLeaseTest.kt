package io.github.ioannes78.voica

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Synthetic bytes only; the subprocess is a Java file-lock fixture, not an Android/native model owner. */
class CoreQaQuarantineLeaseTest {
    private val root = Files.createTempDirectory("coreqa-lease-host").toFile()
    private val fixture = ByteArray(31) { (it * 11).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(fixture)
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private val directory = File(root, "coreqa-model-quarantine")
    private val candidate = File(directory, "candidate.quarantine")
    private val lock = File(root, "coreqa-quarantine.lock")
    private fun writer() = CoreQaQuarantineWriter(root, fixture.size.toLong(), sha) { Long.MAX_VALUE }
    private fun stage() = writer().stage({ ByteArrayInputStream(fixture) }, {})

    @After fun cleanup() { root.deleteRecursively() }

    @Test fun readOnlyInspectionAndReverifyNeverCreateReadiness() {
        assertEquals(CoreQaQuarantinePresence.ABSENT, writer().inspect())
        assertFalse(lock.exists())
        assertFalse(directory.exists())
        val first = stage()
        assertTrue(lock.isFile)
        assertEquals(0L, lock.length())
        val checked = mutableListOf<Long>()
        val second = writer().reverify({}, { bytes, total ->
            assertEquals(fixture.size.toLong(), total)
            checked += bytes
        })
        assertEquals(first, second)
        assertEquals(fixture.size.toLong(), checked.last())
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, writer().inspect())
        assertArrayEquals(fixture, candidate.readBytes())
        assertEquals(listOf("candidate.quarantine"), directory.list()!!.toList())
        assertFalse(File(root, "models").exists())
        assertFalse(File(root, "model-install-journal").exists())
        assertFalse(CoreQaPolicy.allowsFullModelManager(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsNativeModelValidation(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsLocalLlmExecution(CoreQaPolicy.PACKAGE))
        assertFalse(CoreQaPolicy.allowsOfflineQa(CoreQaPolicy.PACKAGE))
        writer().discard()
        assertEquals(CoreQaQuarantinePresence.ABSENT, writer().inspect())
        assertTrue(lock.isFile)
        assertEquals(0L, lock.length())
    }

    @Test fun legacyCandidateRequiresFullReverifyAndFailedReadbackRetainsBytes() {
        assertTrue(directory.mkdir())
        candidate.writeBytes(fixture)
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, writer().inspect())
        assertFalse(lock.exists())
        assertEquals(CoreQaQuarantineReceipt(fixture.size.toLong(), sha), writer().reverify({}))
        assertTrue(lock.isFile)
        for (invalid in listOf(fixture.copyOf(fixture.size - 1), fixture.copyOf(fixture.size + 1),
            fixture.copyOf().also { it[0] = 99.toByte() })) {
            candidate.writeBytes(invalid)
            assertThrows(IllegalStateException::class.java) { writer().reverify({}) }
            assertArrayEquals(invalid, candidate.readBytes())
            assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, writer().inspect())
        }
    }

    @Test fun reverifyCancellationAndReentrantMutationRetainCandidateAndReleaseLease() {
        stage()
        var cancel = false
        assertThrows(CancellationException::class.java) {
            writer().reverify({
                if (cancel) throw CancellationException("synthetic cancellation")
            }, { _, _ ->
                assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer().inspect())
                assertThrows(IllegalStateException::class.java) { writer().discard() }
                cancel = true
            })
        }
        assertArrayEquals(fixture, candidate.readBytes())
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, writer().inspect())
        assertEquals(sha, writer().reverify({}).sha256)
        writer().discard()
        assertFalse(candidate.exists())
    }

    @Test fun unsafeLockLeafDeniesSourceAndPreservesUnrelatedData() {
        val sentinel = File(root, "unrelated.txt").apply { writeText("preserve") }
        Files.createSymbolicLink(lock.toPath(), sentinel.toPath())
        var opened = false
        fun deny() {
            assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer().inspect())
            assertThrows(IllegalStateException::class.java) {
                writer().stage({ opened = true; ByteArrayInputStream(fixture) }, {})
            }
            assertThrows(IllegalStateException::class.java) { writer().reverify({}) }
            assertThrows(IllegalStateException::class.java) { writer().discard() }
            assertFalse(opened)
            assertFalse(directory.exists())
            assertEquals("preserve", sentinel.readText())
        }
        deny()
        Files.delete(lock.toPath())
        lock.writeText("unexpected lock contents")
        deny()
        assertEquals("unexpected lock contents", lock.readText())
    }

    @Test(timeout = 40000) fun independentJvmLockDeniesAllCandidateOperationsUntilRelease() {
        stage()
        val helper = File(root, "QuarantineLockFixture.java").apply {
            writeText("""
                import java.nio.channels.FileChannel;
                import java.nio.channels.FileLock;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.nio.file.StandardOpenOption;
                class QuarantineLockFixture {
                    public static void main(String[] args) throws Exception {
                        try (FileChannel channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE);
                             FileLock lock = channel.lock()) {
                            Files.createFile(Path.of(args[1]));
                            System.in.read();
                        }
                    }
                }
            """.trimIndent())
        }
        val ready = File(root, "child-ready")
        val java = File(System.getProperty("java.home"), "bin/java")
        val child = ProcessBuilder(java.absolutePath, helper.absolutePath, lock.absolutePath, ready.absolutePath)
            .redirectErrorStream(true).start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (!ready.exists() && child.isAlive && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue("Independent JVM did not acquire the synthetic lock", ready.exists() && child.isAlive)
            assertEquals(CoreQaQuarantinePresence.UNSAFE_ENTRY, writer().inspect())
            var opened = false
            var read = false
            val stageDenied = assertThrows(IllegalStateException::class.java) {
                writer().stage({ opened = true; ByteArrayInputStream(fixture) }, {})
            }
            assertTrue(stageDenied.message.orEmpty().contains("lock busy"))
            val verifyDenied = assertThrows(IllegalStateException::class.java) {
                writer().reverify({}, { _, _ -> read = true })
            }
            assertTrue(verifyDenied.message.orEmpty().contains("lock busy"))
            val discardDenied = assertThrows(IllegalStateException::class.java) { writer().discard() }
            assertTrue(discardDenied.message.orEmpty().contains("lock busy"))
            assertFalse(opened)
            assertFalse(read)
            assertArrayEquals(fixture, candidate.readBytes())
        } finally {
            runCatching { child.outputStream.close() }
            if (!child.waitFor(5, TimeUnit.SECONDS)) {
                child.destroyForcibly()
                assertTrue("Independent fixture did not exit", child.waitFor(5, TimeUnit.SECONDS))
            }
        }
        assertEquals(0, child.exitValue())
        assertEquals(CoreQaQuarantinePresence.UNTRUSTED_BYTES_PRESENT, writer().inspect())
        assertEquals(sha, writer().reverify({}).sha256)
        writer().discard()
        assertFalse(candidate.exists())
        assertTrue(lock.isFile)
        println("COREQA_QUARANTINE_LEASE_HOST syntheticOnly=true independentJvmContention=true readbackOnly=true activation=false")
    }
}
