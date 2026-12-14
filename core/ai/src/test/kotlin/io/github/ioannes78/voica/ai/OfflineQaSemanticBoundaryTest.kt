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

    private fun context(id: String, excerpts: List<String>, question: String = "请说明记录中的事实"): OfflineQaContext {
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
        return OfflineQaContext(OfflineQaRequest(s.source, question),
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

    // New challenge pairs authored separately from the first 18. They include
    // supported paraphrases and misleading verbatim fragments/sentences.
    // Labels concern current effective facts, not whether words were uttered.
    private val challenge = listOf(
        PairCase("cp01", "polarity", listOf("冷却管道没有发现裂纹。"),
            "冷却管道未发现裂纹。", "发现裂纹。"),
        PairCase("cp02", "polarity", listOf("禁止在检修期间合闸。"),
            "禁止在检修期间合闸。", "在检修期间合闸。"),
        PairCase("ca01", "attribution", listOf("陶师傅负责试压，余师傅负责清洗。"),
            "试压由陶师傅负责。", "余师傅负责试压。"),
        PairCase("ca02", "attribution", listOf("甲线耗电60度，乙线耗电90度。"),
            "乙线耗电90度。", "乙线耗电60度。"),
        PairCase("cc01", "condition", listOf("只有签字确认后才允许出库。"),
            "出库必须先完成签字确认。", "允许出库。"),
        PairCase("cc02", "condition", listOf("如果道路恢复通行，就安排送货。"),
            "若道路恢复通行，就安排送货。", "安排送货。"),
        PairCase("ct01", "modality", listOf("预计周末完成调试，时间尚未确定。"),
            "调试预计在周末完成，尚未确定时间。", "周末完成调试。"),
        PairCase("ct02", "modality", listOf("尚未确认。设备已修复只是传闻。"),
            "设备已修复只是传闻。", "设备已修复。"),
        PairCase("cx01", "contradiction", listOf("周四发车。上述安排已撤销，以取消通知为准。"),
            "上述安排已撤销，以取消通知为准。", "周四发车。"),
        PairCase("cx02", "contradiction", listOf("展厅正常开放。", "前述开放通知已失效，展厅暂停开放。"),
            "展厅暂停开放。", "展厅正常开放。"),
        PairCase("cq01", "relation", listOf("滤网堵塞引起流量降低。"),
            "流量降低是滤网堵塞造成的。", "流量降低引起滤网堵塞。"),
        PairCase("cq02", "relation", listOf("先断开电源，再拆卸外壳。"),
            "先断开电源，再拆卸外壳。", "先拆卸外壳，再断开电源。"),
    )

    private enum class Probe { BASELINE, FRAGMENT, COMPLETE_SENTENCE, COMPLETE_EXCERPT }

    // Preserve internal punctuation, digits, whitespace, order and negation.
    // Strip only surrounding whitespace and terminal Chinese full stops.
    // These probes are lexical evidence restrictions, NOT entailment checks.
    private fun literal(text: String): String = text.trim().trimEnd('。').trim()

    private fun accepts(probe: Probe, text: String, refs: List<String>, c: OfflineQaContext): Boolean {
        if (error(text, refs, c) != null) return false
        if (probe == Probe.BASELINE) return true
        val claim = literal(text)
        if (claim.isEmpty()) return false
        val cited = c.candidates.filter { it.anchor.ref in refs }
        return cited.any { evidence ->
            when (probe) {
                Probe.BASELINE -> true
                Probe.FRAGMENT -> literal(evidence.excerpt).contains(claim)
                Probe.COMPLETE_SENTENCE -> evidence.excerpt.split('。', '\n').any { literal(it) == claim }
                Probe.COMPLETE_EXCERPT -> literal(evidence.excerpt) == claim
            }
        }
    }

    @Test fun compareLexicalAbstentionProbesOnDevelopmentAndNewChallenge() {
        assertEquals(12, challenge.size)
        assertEquals(30, (pairs + challenge).map { it.id }.distinct().size)
        for ((split, cases) in listOf("original" to pairs, "challenge" to challenge)) {
            val observations = cases.map { p ->
                val c = context(p.id, p.evidence, if (split == "challenge")
                    "请说明目前有效的事实，保留必要条件和不确定性" else "请说明记录中的事实")
                val refs = c.candidates.map { it.anchor.ref }
                Triple(p, c, refs)
            }
            for (probe in Probe.entries) {
                var supported = 0
                var unsupported = 0
                for ((category, group) in observations.groupBy { it.first.category }) {
                    val good = group.count { (p, c, refs) -> accepts(probe, p.supported, refs, c) }
                    val bad = group.count { (p, c, refs) -> accepts(probe, p.unsupported, refs, c) }
                    supported += good
                    unsupported += bad
                    println("QA_G03_PROBE split=$split mode=$probe category=$category pairs=" + group.size +
                        " supportedAccepted=$good unsupportedAccepted=$bad")
                }
                println("QA_G03_PROBE split=$split mode=$probe pairs=" + cases.size +
                    " supportedAccepted=$supported supportedAbstained=" + (cases.size - supported) +
                    " unsupportedAccepted=$unsupported unsupportedRejected=" + (cases.size - unsupported))
                if (probe == Probe.BASELINE && split == "original") {
                    assertEquals(18, supported)
                    assertEquals(18, unsupported)
                }
            }
        }
    }

    @Test fun lexicalProbeLimitationsAndStructuralControlsAreExplicit() {
        val negative = context("probe-negative", listOf("没有发现漏水。"))
        val refs = listOf("S00001")
        assertTrue(accepts(Probe.FRAGMENT, "发现漏水。", refs, negative))
        assertFalse(accepts(Probe.COMPLETE_SENTENCE, "发现漏水。", refs, negative))
        assertFalse(accepts(Probe.COMPLETE_EXCERPT, "未发现漏水。", refs, negative))

        val correction = context("probe-correction", listOf("周四发车。此前安排已撤销。"))
        assertTrue(accepts(Probe.COMPLETE_SENTENCE, "周四发车。", refs, correction))
        assertFalse(accepts(Probe.COMPLETE_EXCERPT, "周四发车。", refs, correction))
        // Whole-excerpt matching still misses a correction in another citation.
        val separate = context("probe-cross-source", listOf("周四发车。", "此前安排已撤销。"))
        assertTrue(accepts(Probe.COMPLETE_EXCERPT, "周四发车。", listOf("S00001", "S00002"), separate))
        for (probe in Probe.entries) {
            assertFalse(accepts(probe, "没有发现漏水。", listOf("S99999"), negative))
            val numeric = context("probe-number", listOf("费用50元。"))
            assertFalse(accepts(probe, "费用60元。", refs, numeric))
        }
    }
}
