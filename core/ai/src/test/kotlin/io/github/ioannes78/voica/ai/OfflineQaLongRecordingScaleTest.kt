package io.github.ioannes78.voica.ai

import java.lang.management.ManagementFactory
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** Host-JVM synthetic scale diagnostics. No model, device, network or audio I/O. */
class OfflineQaLongRecordingScaleTest {
    private fun ref(index: Int) = "S" + (index + 1).toString().padStart(5, '0')
    private val question = "冷却循环泵出口压力"
    private val gold = "冷却循环泵出口压力为六百千帕。"
    private val distractors = listOf(
        "冷却循环泵外壳已经清洁，维护人员记录了设备运行状态。",
        "出口通道已经清理，现场人员确认物料摆放位置。",
        "压力表外观检查已经结束，记录待归档。",
        "循环水箱液位正常，值班人员填写了巡检表。",
        "行政人员登记访客，食堂准备午餐。",
        "仓库门窗已经关闭，保洁人员完成地面清洁。",
    )
    internal fun snapshot(size: Int): OfflineQaSnapshot = OfflineQaSnapshot.from(
        StructuredTranscriptInput(
            recordingId = "scale-$size", transcriptionId = "tx-scale-$size",
            inputContentDigest = "a".repeat(64), transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "asset-scale-$size", canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = size * 80000L, languageConfig = "zh", alignmentId = null,
            units = List(size) { i ->
                val text = if (i == size - 1) gold else distractors[i % distractors.size] + "记录编号" + (i + 1)
                StructuredTranscriptUnit(EvidenceSourceRef(ref(i),
                    TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT, "segment-$i",
                    if (i % 2 == 0) "a" else "b", null, null, false, false,
                    i * 80000L, (i + 1) * 80000L), text, "zh")
            },
        ),
    )

    private fun usedHeap(): Long = ManagementFactory.getMemoryMXBean().heapMemoryUsage.used
    private fun millis(ns: Long): String = "%.3f".format(Locale.ROOT, ns / 1_000_000.0)

    @Test fun retrievalAndPackingAtIncreasingTranscriptSizes() {
        val retrieval = OfflineQaRetrieval()
        val packer = OfflineQaContextPacker()
        val cpu = ManagementFactory.getThreadMXBean()
        // CPU measurement is optional; wall clock is always recorded.
        val cpuAvailable = cpu.isCurrentThreadCpuTimeSupported && cpu.isThreadCpuTimeEnabled
        for (size in listOf(100, 500, 1000, 5000, 10000)) {
            val beforeSnapshot = System.nanoTime()
            val s = snapshot(size)
            val snapshotNs = System.nanoTime() - beforeSnapshot
            assertEquals(size, s.evidence.size)
            val expected = ref(size - 1)
            val q = OfflineQaRequest(s.source, question)
            val warm = retrieval.retrieve(q, s)
            assertEquals(expected, warm.candidates.firstOrNull()?.anchor?.ref)
            val expectedOrder = warm.candidates.map { it.anchor.ref }
            val elapsed = mutableListOf<Long>()
            val packing = mutableListOf<Long>()
            val cpuTimes = mutableListOf<Long>()
            val heapDeltas = mutableListOf<Long>()
            var omitted = 0
            repeat(5) {
                val heapBefore = usedHeap()
                val cpuBefore = if (cpuAvailable) cpu.currentThreadCpuTime else -1L
                val start = System.nanoTime()
                val result = retrieval.retrieve(q, s)
                elapsed += System.nanoTime() - start
                if (cpuAvailable) cpuTimes += cpu.currentThreadCpuTime - cpuBefore
                heapDeltas += usedHeap() - heapBefore
                assertEquals(expectedOrder, result.candidates.map { it.anchor.ref })
                assertTrue(result.candidates.size <= 12)
                assertEquals(result.candidates.size, result.allowedRefs.size)
                result.candidates.forEach { assertEquals(s.resolve(it.anchor.ref), it) }
                val packStart = System.nanoTime()
                val packed = packer.pack(s, result)
                packing += System.nanoTime() - packStart
                assertTrue("size=$size", packed is OfflineQaPackingResult.Ready)
                val ready = packed as OfflineQaPackingResult.Ready
                assertTrue(expected in ready.context.allowedRefs)
                assertEquals(result.candidates.take(ready.context.candidates.size), ready.context.candidates)
                assertEquals(OfflineQaResponseFormat.jsonSchema(ready.context.allowedRefs), ready.responseJsonSchema)
                assertTrue(ready.estimatedInputTokens <= OfflineQaPromptContract.MAX_ESTIMATED_INPUT)
                omitted = ready.omittedCandidates
            }
            val scoped = retrieval.retrieve(OfflineQaRequest(s.source, question, speakerId = "b",
                sampleRange = OfflineQaSampleRange((size - 2) * 80000L, size * 80000L)), s)
            assertEquals(listOf(expected), scoped.candidates.map { it.anchor.ref })
            val numericOnly = retrieval.retrieve(OfflineQaRequest(s.source, "600"), s)
            assertTrue(numericOnly.candidates.isEmpty())
            fun median(values: List<Long>) = values.sorted()[values.size / 2]
            println("QA_SCALE units=$size samples=5 snapshotMs=${millis(snapshotNs)} " +
                "retrieveMedianMs=${millis(median(elapsed))} retrieveMaxMs=${millis(elapsed.maxOrNull()!!)} " +
                "threadCpuMedianMs=${if (cpuTimes.isEmpty()) "NA" else millis(median(cpuTimes))} " +
                "packMedianMs=${millis(median(packing))} packMaxMs=${millis(packing.maxOrNull()!!)} " +
                "heapDeltaMedianBytes=${median(heapDeltas)} heapDeltaMaxBytes=${heapDeltas.maxOrNull()} " +
                "top1=5/5 packedGold=5/5 candidates=${expectedOrder.size} omitted=$omitted")
        }
        // No flaky host timing or heap threshold; device targets require device measurement.
    }
}
