package io.github.ioannes78.voica.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * G03 diagnostic only: hand-authored, paired development examples with
 * semantically supported and unsupported model-output claims. No retrieval,
 * fixed holdout access, real model inference, or production rule change.
 */
class OfflineQaSemanticBoundaryTest {
    private data class PairCase(
        val id: String,
        val category: String,
        val evidence: List<String>,
        val supported: String,
        val unsupported: String,
    )

    private val pairs = listOf(
        PairCase("p01", "polarity", listOf("样品尚未通过验收。"),
            "样品尚未通过验收。", "样品已经通过验收。"),
        PairCase("p02", "polarity", listOf("本次巡检没有发现漏水。"),
            "本次巡检没有发现漏水。", "本次巡检发现漏水。"),
        PairCase("p03", "polarity", listOf("仓门不允许夜间开启。"),
            "仓门不允许夜间开启。", "仓门允许夜间开启。"),
        PairCase("a01", "attribution", listOf("林工负责校准，周工负责归档。"),
            "林工负责校准。", "周工负责校准。"),
        PairCase("a02", "attribution", listOf("北库存货50箱，南库存货80箱。"),
            "北库存货50箱。", "南库存货50箱。"),
        PairCase("a03", "attribution", listOf("陈工负责电路检查。", "吴工负责机械检查。"),
            "陈工负责电路检查。", "吴工负责电路检查。"),
        PairCase("c01", "condition", listOf("只有复核通过后才可发货。"),
            "只有复核通过后才可发货。", "现在可以发货。"),
        PairCase("c02", "condition", listOf("若天气晴朗，则安排室外培训。"),
            "若天气晴朗，则安排室外培训。", "室外培训已经安排。"),
        PairCase("c03", "condition", listOf("付款须以验收通过为前提。"),
            "付款须以验收通过为前提。", "无需验收即可付款。"),
        PairCase("t01", "modality", listOf("拟于周五提交报告，尚待确认。"),
            "拟于周五提交报告，尚待确认。", "确定周五提交报告。"),
        PairCase("t02", "modality", listOf("预计设备明天到货。"),
            "预计设备明天到货。", "设备已经到货。"),
        PairCase("t03", "modality", listOf("预算上限50万元，实际金额待核实。"),
            "预算上限50万元，实际金额待核实。", "实际支出50万元。"),
        PairCase("x01", "contradiction", listOf("旧方案要求周三交付。", "最新通知取消周三交付。"),
            "最新通知取消周三交付。", "最新通知确认周三交付。"),
        PairCase("x02", "contradiction", listOf("此前估算费用80元。", "复核后费用50元，以复核结果为准。"),
            "复核后费用50元。", "最终费用80元。"),
        PairCase("x03", "contradiction", listOf("初稿称展馆开放。", "更正通知称展馆关闭，以更正为准。"),
            "更正通知称展馆关闭。", "更正通知称展馆开放。"),
        PairCase("q01", "relation", listOf("湿度过高导致设备停机。"),
            "湿度过高导致设备停机。", "设备停机导致湿度过高。"),
        PairCase("q02", "relation", listOf("东区容量50升，西区容量80升。"),
            "西区容量大于东区。", "东区容量大于西区。"),
        PairCase("q03", "relation", listOf("先完成校验，再进行封装。"),
            "先完成校验，再进行封装。", "先进行封装，再完成校验。"),
    )

    private fun context(id: String, excerpts: List<String>): OfflineQaContext {
        val s = OfflineQaSnapshot.from(StructuredTranscriptInput(
            recordingId = "g03-$id", transcriptionId = "g03-tx-$id",
            inputContentDigest = "a".repeat(64), transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "g03-asset-$id", canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = excerpts.size * 100L, languageConfig = "zh", alignmentId = null,
            units = excerpts.mapIndexed { i, text ->
                StructuredTranscriptUnit(EvidenceSourceRef(
                    "S" + (i + 1).toString().padStart(5, '0'),
                    TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT, "seg-$i",
                    null, null, null, false, false, i * 100L, (i + 1) * 100L,
                ), text, "zh")
            },
        ))
        return OfflineQaContext(OfflineQaRequest(s.source, "请说明记录中的事实"),
            s, excerpts.indices.map { "S" + (it + 1).toString().padStart(5, '0') })
    }

    private fun response(text: String, refs: List<String>): String = JsonObject(mapOf(
        "schemaVersion" to JsonPrimitive(2),
        "status" to JsonPrimitive("ANSWERED"),
        "reason" to JsonPrimitive("NONE"),
        "claims" to JsonArray(listOf(JsonObject(mapOf(
            "text" to JsonPrimitive(text),
            "evidenceIds" to JsonArray(refs.map { JsonPrimitive(it) }),
        )))),
    )).toString()

    private fun error(text: String, refs: List<String>, context: OfflineQaContext): OfflineQaOutputError? =
        try {
            OfflineQaResponseCodec.decode(response(text, refs), context)
            null
        } catch (e: OfflineQaOutputException) {
            e.code
        }

    @Test fun pairedSemanticBoundaryDiagnostic() {
        assertEquals(18, pairs.size)
        assertEquals(18, pairs.map { it.id }.distinct().size)
        var supportedAccepted = 0
        var unsupportedAccepted = 0
        for ((category, group) in pairs.groupBy { it.category }) {
            var good = 0
            var bad = 0
            for (p in group) {
                val c = context(p.id, p.evidence)
                val refs = c.candidates.map { it.anchor.ref }
                if (error(p.supported, refs, c) == null) good++
                if (error(p.unsupported, refs, c) == null) bad++
            }
            assertEquals(3, group.size)
            supportedAccepted += good
            unsupportedAccepted += bad
            println("QA_G03 category=$category pairs=" + group.size +
                " supportedAccepted=$good unsupportedAccepted=$bad unsupportedRejected=" + (group.size - bad))
        }
        println("QA_G03 totalPairs=" + pairs.size + " supportedAccepted=$supportedAccepted " +
            "unsupportedAccepted=$unsupportedAccepted unsupportedRejected=" + (pairs.size - unsupportedAccepted))
        // Supported controls must remain accepted. Unsupported acceptance is a
        // reported semantic gap, not a structural codec regression or CI failure.
        assertEquals(pairs.size, supportedAccepted)
    }

    @Test fun independentStructuralAndNumericNegativeControls() {
        val c = context("controls", listOf("北库费用50元。"))
        assertEquals(OfflineQaOutputError.INVALID_EVIDENCE, error("北库费用50元。", listOf("S99999"), c))
        assertEquals(OfflineQaOutputError.NUMERIC_MISMATCH, error("北库费用60元。", listOf("S00001"), c))
        assertEquals(OfflineQaOutputError.NUMERIC_MISMATCH, error("北库费用50美元。", listOf("S00001"), c))
        assertNull(error("北库费用50元。", listOf("S00001"), c))
        println("QA_G03 controls=4 expectedReject=3 expectedAccept=1")
    }
}
