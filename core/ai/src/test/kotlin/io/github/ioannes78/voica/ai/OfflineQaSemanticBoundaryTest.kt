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

    // Test-only G03C. A MATCH is literal tuple agreement, NOT proof of
    // entailment. UNDETERMINED is deliberately neither approval nor rejection.
    private enum class Binding { MATCH, MISMATCH, UNDETERMINED }
    private data class Fact(val subject: String, val predicate: String, val value: String)
    private val exclusions = Regex("不|未|无|没有|禁止|仅|只|如果|若|须|必须|才|预计|拟|待|可能|据说|传闻|取消|撤销|更正|旧|此前|最新|曾|原先|上限|下限|至少|至多|约|分别|共同|协助|或|以及|并|[、：:\"“”「」『』()（）]")
    private val directOwner = Regex("^([\\p{IsHan}]{2,12})负责([\\p{IsHan}]{2,16})$")
    private val inverseOwner = Regex("^([\\p{IsHan}]{2,16})由([\\p{IsHan}]{2,12})负责$")
    private val quantity = Regex("^([\\p{IsHan}]{2,12}?)(存货|库存|耗电|产量|容量|费用|重量|长度|数量)([0-9]+(?:\\.[0-9]+)?)(箱|度|件|台|升|元|公斤|千克|米|厘米|毫米|万元)$")

    private fun parseFact(text: String): Fact? {
        val s = literal(text)
        if (exclusions.containsMatchIn(s)) return null
        directOwner.matchEntire(s)?.let {
            val (owner, action) = it.destructured
            if ("负责" in owner || "负责" in action || "由" in owner || "由" in action ||
                "和" in owner || "与" in owner || "和" in action || "与" in action) return null
            return Fact(owner, "负责", action)
        }
        inverseOwner.matchEntire(s)?.let {
            val (action, owner) = it.destructured
            if ("负责" in owner || "负责" in action || "由" in owner || "由" in action ||
                "和" in owner || "与" in owner || "和" in action || "与" in action) return null
            return Fact(owner, "负责", action)
        }
        quantity.matchEntire(s)?.let {
            val (subject, predicate, number, unit) = it.destructured
            if ("和" in subject || "与" in subject) return null
            // Same unit only. Do not infer conversions, times, totals or
            // decimal magnitude across ambiguous quantities.
            val canonical = number.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: return null
            return Fact(subject, predicate, canonical + "|" + unit)
        }
        return null
    }

    private fun bind(text: String, refs: List<String>, c: OfflineQaContext): Binding {
        if (error(text, refs, c) != null) return Binding.UNDETERMINED
        val claim = parseFact(text) ?: return Binding.UNDETERMINED
        val cited = c.candidates.filter { it.anchor.ref in refs }
        if (cited.isEmpty()) return Binding.UNDETERMINED
        val facts = mutableListOf<Fact>()
        // Entire cited context must be parseable by this narrow grammar.
        // Never discard an unparsed clause or join fragments across excerpts.
        for (e in cited) {
            val excerpt = literal(e.excerpt)
            if (exclusions.containsMatchIn(excerpt)) return Binding.UNDETERMINED
            val clauses = excerpt.split('，', ',', '。', '；', ';', '\n').map { it.trim() }
            if (clauses.any { it.isEmpty() }) return Binding.UNDETERMINED
            for (clause in clauses) facts += parseFact(clause) ?: return Binding.UNDETERMINED
        }
        // Multiple responsibility assignments may be concurrent and multiple
        // numeric values may refer to different times. Do not resolve them.
        val related = if (claim.predicate == "负责") {
            facts.filter { it.predicate == "负责" && it.value == claim.value }
        } else {
            facts.filter { it.subject == claim.subject && it.predicate == claim.predicate }
        }.distinct()
        if (related.size != 1) return Binding.UNDETERMINED
        return if (related.single() == claim) Binding.MATCH
        else if (claim.predicate == "负责") Binding.MISMATCH
        else if (related.single().value.substringAfter('|') == claim.value.substringAfter('|')) Binding.MISMATCH
        else Binding.UNDETERMINED
    }

    private val bindingCases = listOf(
        PairCase("bc01", "owner", listOf("沈师傅负责巡检，魏师傅负责清洁。"),
            "巡检由沈师傅负责。", "魏师傅负责巡检。"),
        PairCase("bc02", "owner", listOf("赵工负责布线。", "孙工负责测量。"),
            "赵工负责布线。", "孙工负责布线。"),
        PairCase("bc03", "owner", listOf("邓工负责点检，冯工负责包装。"),
            "包装由冯工负责。", "点检由冯工负责。"),
        PairCase("bc04", "quantity", listOf("东库存货40箱，西库存货70箱。"),
            "西库存货70箱。", "西库存货40箱。"),
        PairCase("bc05", "quantity", listOf("甲线耗电30度。", "乙线耗电45度。"),
            "甲线耗电30度。", "乙线耗电30度。"),
        PairCase("bc06", "quantity", listOf("甲罐容量25升，乙罐容量40升。"),
            "甲罐容量25.0升。", "甲罐容量40升。"),
    )

    @Test fun compareFactBindingOnExistingAttributionAndNewPairs() {
        val original = pairs.filter { it.category == "attribution" }
        val priorChallenge = challenge.filter { it.category == "attribution" }
        assertEquals(6, bindingCases.size)
        for ((split, cases) in listOf("original_attribution" to original,
            "challenge_attribution" to priorChallenge, "new_binding" to bindingCases)) {
            val supported = mutableListOf<Binding>()
            val unsupported = mutableListOf<Binding>()
            for (p in cases) {
                val c = context(p.id, p.evidence)
                val refs = c.candidates.map { it.anchor.ref }
                supported += bind(p.supported, refs, c)
                unsupported += bind(p.unsupported, refs, c)
            }
            fun counts(values: List<Binding>) = Binding.entries.joinToString(" ") {
                it.name.lowercase() + "=" + values.count { v -> v == it }
            }
            println("QA_G03_BIND split=$split pairs=" + cases.size +
                " label=supported " + counts(supported))
            println("QA_G03_BIND split=$split pairs=" + cases.size +
                " label=unsupported " + counts(unsupported))
            // Prospective narrow-grammar development contract only.
            assertFalse(Binding.MISMATCH in supported)
            assertFalse(Binding.MATCH in unsupported)
            if (split == "new_binding") {
                assertEquals(cases.size, supported.count { it == Binding.MATCH })
                assertEquals(cases.size, unsupported.count { it == Binding.MISMATCH })
            }
        }
    }

    @Test fun bindingAbstainsOnAmbiguityScopeAndUnparsedContext() {
        val samples = listOf(
            listOf("若验收通过，沈师傅负责巡检。") to "沈师傅负责巡检。",
            listOf("沈师傅不负责巡检。") to "沈师傅负责巡检。",
            listOf("沈师傅负责巡检。", "此前安排已撤销。") to "沈师傅负责巡检。",
            listOf("沈师傅负责巡检，魏师傅负责巡检。") to "沈师傅负责巡检。",
            listOf("东库存货40箱，东库存货70箱。") to "东库存货40箱。",
            listOf("东库存货40箱。", "西库存货70箱。") to "南库存货40箱。",
            listOf("东库存货40箱。", "设备正在清洁。") to "东库存货40箱。",
            listOf("甲罐容量25升，乙罐容量25升。") to "甲罐容量25元。",
            listOf("沈师傅和魏师傅负责巡检。") to "沈师傅负责巡检。",
            listOf("沈师傅负责巡检。") to "沈师傅负责清洁。",
        )
        for ((i, sample) in samples.withIndex()) {
            val (evidence, claim) = sample
            val c = context("binding-abstain-$i", evidence)
            assertEquals("case $i", Binding.UNDETERMINED,
                bind(claim, c.candidates.map { it.anchor.ref }, c))
        }
        val c = context("binding-cited-only", listOf("沈师傅负责巡检。", "魏师傅负责清洁。"))
        assertEquals(Binding.UNDETERMINED, bind("魏师傅负责清洁。", listOf("S00001"), c))
        assertEquals(Binding.UNDETERMINED, bind("沈师傅负责巡检。", listOf("S99999"), c))
        println("QA_G03_BIND controls=12 expectedUndetermined=12")
    }

    // G03D: test-only, bounded qualifier-preservation diagnostic. A risk
    // indicates a literal qualifier loss, not general semantic contradiction.
    private enum class QualifierVerdict { PRESERVED, POLARITY_CONFLICT, QUALIFIER_LOSS_RISK, UNDETERMINED }
    private data class Qualified(val kind: String, val body: String, val qualifier: String)
    private val observation = Regex("^([\\p{IsHan}]{2,14}?)(没有发现|未发现|发现)([\\p{IsHan}]{2,12})$")
    private val completion = Regex("^([\\p{IsHan}]{2,14}?)(尚未|未|已经|已)(通过验收|完成调试|完成检查|完成校验|修复)$")
    private val permission = Regex("^(禁止|不允许|允许)([\\p{IsHan}]{2,20})$")
    private val necessary = Regex("^只有([\\p{IsHan}]{2,20})后才(允许|可)([\\p{IsHan}]{2,16})$")
    private val conditional = Regex("^(?:如果|若)([\\p{IsHan}]{2,20})[，,](?:就|则)([\\p{IsHan}]{2,20})$")
    private val forecast = Regex("^预计([\\p{IsHan}]{2,24})$")
    private val simpleBody = Regex("^[\\p{IsHan}]{2,30}$")
    private val complexQualifier = Regex("不|未|无|没有|禁止|仅|只|如果|若|须|必须|才|预计|拟|待|可能|据说|传闻|取消|撤销|更正|旧|此前|最新|曾|原先|分别|共同|或|以及|并|和|与|但是|然而|除非|否则|之前|之后|期间|[、：:\"“”「」『』()（）]")

    private fun qualified(text: String): Qualified? {
        val s = literal(text)
        fun clean(vararg parts: String) = parts.all {
            simpleBody.matches(it) && !complexQualifier.containsMatchIn(it)
        }
        observation.matchEntire(s)?.let {
            val (subject, marker, target) = it.destructured
            if (!clean(subject, target)) return null
            return Qualified("polarity", subject + "发现" + target,
                if (marker == "发现") "positive" else "negative")
        }
        completion.matchEntire(s)?.let {
            val (subject, marker, action) = it.destructured
            if (!clean(subject, action)) return null
            return Qualified("polarity", subject + action,
                if (marker == "已" || marker == "已经") "positive" else "negative")
        }
        necessary.matchEntire(s)?.let {
            val (condition, _, action) = it.destructured
            if (!clean(condition, action)) return null
            return Qualified("necessary", "允许" + action, condition)
        }
        conditional.matchEntire(s)?.let {
            val (condition, action) = it.destructured
            if (!clean(condition, action)) return null
            return Qualified("conditional", action, condition)
        }
        permission.matchEntire(s)?.let {
            val (marker, action) = it.destructured
            if (!clean(action)) return null
            return Qualified("polarity", "允许" + action,
                if (marker == "允许") "positive" else "negative")
        }
        forecast.matchEntire(s)?.let {
            val action = it.groupValues[1]
            if (!clean(action)) return null
            return Qualified("forecast", action, "预计")
        }
        return null
    }

    private fun qualifierProbe(text: String, refs: List<String>, c: OfflineQaContext): QualifierVerdict {
        val unknown = QualifierVerdict.UNDETERMINED
        if (error(text, refs, c) != null) return unknown
        val cited = c.candidates.filter { it.anchor.ref in refs }
        // Deliberately require one entire cited excerpt, not an isolated
        // fragment from a compound sentence or a selected conflicting source.
        if (cited.size != 1) return unknown
        val source = literal(cited.single().excerpt)
        val claim = literal(text)
        val evidence = qualified(source) ?: return unknown
        val candidate = qualified(claim)
        if (candidate == evidence) return QualifierVerdict.PRESERVED
        if (evidence.kind == "polarity" && candidate?.kind == "polarity" &&
            evidence.body == candidate.body && evidence.qualifier != candidate.qualifier) {
            return QualifierVerdict.POLARITY_CONFLICT
        }
        if (evidence.kind in setOf("necessary", "conditional", "forecast") &&
            claim == evidence.body) return QualifierVerdict.QUALIFIER_LOSS_RISK
        return unknown
    }

    private val qualifierCases = listOf(
        PairCase("qd01", "polarity", listOf("冷却阀未发现渗漏。"),
            "冷却阀没有发现渗漏。", "冷却阀发现渗漏。"),
        PairCase("qd02", "polarity", listOf("样机尚未完成调试。"),
            "样机未完成调试。", "样机已经完成调试。"),
        PairCase("qd03", "polarity", listOf("禁止开启侧门。"),
            "不允许开启侧门。", "允许开启侧门。"),
        PairCase("qd04", "condition", listOf("只有审核通过后才允许入库。"),
            "只有审核通过后才可入库。", "允许入库。"),
        PairCase("qd05", "condition", listOf("如果水位恢复，就安排试车。"),
            "若水位恢复，则安排试车。", "安排试车。"),
        PairCase("qd06", "modality", listOf("预计周末提交图纸。"),
            "预计周末提交图纸。", "周末提交图纸。"),
        PairCase("qd07", "modality", listOf("预计明天完成测量。"),
            "预计明天完成测量。", "明天完成测量。"),
        PairCase("qd08", "contradiction", listOf("样机已经完成调试。", "样机尚未完成调试。"),
            "样机尚未完成调试。", "样机已经完成调试。"),
        PairCase("qd09", "contradiction", listOf("安排试车。上述安排已撤销。"),
            "上述安排已撤销。", "安排试车。"),
    )

    @Test fun qualifierProbeReportsBoundedCoverageAcrossDevelopmentSplits() {
        val categories = setOf("polarity", "condition", "modality", "contradiction")
        assertEquals(9, qualifierCases.size)
        for ((split, cases) in listOf("original" to pairs.filter { it.category in categories },
            "challenge" to challenge.filter { it.category in categories }, "new_qualifier" to qualifierCases)) {
            for ((category, group) in cases.groupBy { it.category }) {
                val good = mutableListOf<QualifierVerdict>()
                val bad = mutableListOf<QualifierVerdict>()
                for (p in group) {
                    val c = context(p.id, p.evidence)
                    val refs = c.candidates.map { it.anchor.ref }
                    good += qualifierProbe(p.supported, refs, c)
                    bad += qualifierProbe(p.unsupported, refs, c)
                }
                fun counts(values: List<QualifierVerdict>) = QualifierVerdict.entries.joinToString(" ") {
                    it.name.lowercase() + "=" + values.count { v -> v == it }
                }
                println("QA_G03_QUAL split=$split category=$category pairs=" + group.size +
                    " label=supported " + counts(good))
                println("QA_G03_QUAL split=$split category=$category pairs=" + group.size +
                    " label=unsupported " + counts(bad))
                assertFalse(QualifierVerdict.POLARITY_CONFLICT in good)
                assertFalse(QualifierVerdict.QUALIFIER_LOSS_RISK in good)
                assertFalse(QualifierVerdict.PRESERVED in bad)
                if (split == "new_qualifier") {
                    if (category == "contradiction") {
                        assertTrue((good + bad).all { it == QualifierVerdict.UNDETERMINED })
                    } else {
                        assertTrue(good.all { it == QualifierVerdict.PRESERVED })
                        val expected = if (category == "polarity") QualifierVerdict.POLARITY_CONFLICT
                            else QualifierVerdict.QUALIFIER_LOSS_RISK
                        assertTrue(bad.all { it == expected })
                    }
                }
            }
        }
    }

    @Test fun qualifierProbeDoesNotResolveConflictsOrUnmatchedScope() {
        val samples = listOf(
            listOf("冷却阀未发现渗漏。", "冷却阀发现渗漏。") to "冷却阀发现渗漏。",
            listOf("冷却阀未发现渗漏。") to "进水阀发现渗漏。",
            listOf("冷却阀未发现渗漏。") to "冷却阀发现裂纹。",
            listOf("若复核通过，冷却阀未发现渗漏。") to "冷却阀发现渗漏。",
            listOf("冷却阀未发现渗漏。但是记录待复核。") to "冷却阀发现渗漏。",
            listOf("预计周末提交图纸。") to "明天提交图纸。",
            listOf("如果水位恢复，就安排试车。") to "若气温回升，则安排试车。",
            listOf("禁止在检修期间合闸。") to "允许在检修期间合闸。",
            listOf("设备已修复只是传闻。") to "设备已修复。",
            listOf("样机尚未完成调试。") to "样机完成检查。",
        )
        for ((i, sample) in samples.withIndex()) {
            val (evidence, claim) = sample
            val c = context("qualifier-unknown-$i", evidence)
            assertEquals("case $i", QualifierVerdict.UNDETERMINED,
                qualifierProbe(claim, c.candidates.map { it.anchor.ref }, c))
        }
        val c = context("qualifier-scope", listOf("冷却阀未发现渗漏。", "进水阀未发现渗漏。"))
        assertEquals(QualifierVerdict.UNDETERMINED,
            qualifierProbe("进水阀发现渗漏。", listOf("S00001"), c))
        assertEquals(QualifierVerdict.UNDETERMINED,
            qualifierProbe("冷却阀发现渗漏。", listOf("S99999"), c))
        println("QA_G03_QUAL controls=12 expectedUndetermined=12")
    }

    // G03E: explicit replacement only. Text order alone never establishes
    // authority or time. Require both cited clauses and an exact old/new
    // binding of one named field, with the explicit "以更正为准" marker.
    private enum class RevisionVerdict { CURRENT_FORM, SUPERSEDED_FORM, UNDETERMINED }
    private val oldRevision = Regex("^原通知[:：]([\\p{IsHan}]{2,12})为([\\p{IsHan}]{2,12})$")
    private val newRevision = Regex("^更正通知[:：]([\\p{IsHan}]{2,12})为([\\p{IsHan}]{2,12})[，,]以更正为准$")
    private val revisionClaim = Regex("^([\\p{IsHan}]{2,12})为([\\p{IsHan}]{2,12})$")
    private fun revisionProbe(text: String, refs: List<String>, c: OfflineQaContext): RevisionVerdict {
        val unknown = RevisionVerdict.UNDETERMINED
        if (error(text, refs, c) != null) return unknown
        val cited = c.candidates.filter { it.anchor.ref in refs }
        // Do not infer current truth from a selected subset of available context.
        if (cited.size != c.candidates.size || cited.size !in 1..2) return unknown
        val clauses = cited.flatMap { it.excerpt.trim().trimEnd('。').split('。', '\n') }
            .map { literal(it) }
        if (clauses.size != 2) return unknown
        val old = clauses.mapNotNull { oldRevision.matchEntire(it) }.singleOrNull() ?: return unknown
        val new = clauses.mapNotNull { newRevision.matchEntire(it) }.singleOrNull() ?: return unknown
        val claim = revisionClaim.matchEntire(literal(text)) ?: return unknown
        val (field, previous) = old.destructured
        val (newField, current) = new.destructured
        val (claimField, value) = claim.destructured
        if (field != newField || field != claimField || previous == current) return unknown
        // 接待地点 is a complete field name, not the pending marker 待.
        // Do not relax the shared qualifier exclusion or permit 待 in values.
        if (field != "接待地点" && complexQualifier.containsMatchIn(field)) return unknown
        if (listOf(previous, current, value).any { complexQualifier.containsMatchIn(it) }) return unknown
        return when (value) {
            current -> RevisionVerdict.CURRENT_FORM
            previous -> RevisionVerdict.SUPERSEDED_FORM
            else -> unknown
        }
    }

    private val revisionCases = listOf(
        PairCase("qe01", "contradiction", listOf("原通知：集合地点为东门。", "更正通知：集合地点为西门，以更正为准。"),
            "集合地点为西门。", "集合地点为东门。"),
        PairCase("qe02", "contradiction", listOf("更正通知：接待地点为大厅，以更正为准。", "原通知：接待地点为前台。"),
            "接待地点为大厅。", "接待地点为前台。"),
        PairCase("qe03", "contradiction", listOf("原通知：交接班次为早班。更正通知：交接班次为晚班，以更正为准。"),
            "交接班次为晚班。", "交接班次为早班。"),
        PairCase("qe04", "contradiction", listOf("原通知：培训地点为礼堂。", "更正通知：培训地点为教室，以更正为准。"),
            "培训地点为教室。", "培训地点为礼堂。"),
    )

    @Test fun revisionProbeReportsExplicitReplacementCoverage() {
        for ((split, cases) in listOf("original" to pairs.filter { it.category == "contradiction" },
            "challenge" to challenge.filter { it.category == "contradiction" },
            "new_revision" to revisionCases)) {
            val good = mutableListOf<RevisionVerdict>()
            val bad = mutableListOf<RevisionVerdict>()
            for (p in cases) {
                val c = context(p.id, p.evidence, "请说明目前有效的事实")
                val refs = c.candidates.map { it.anchor.ref }
                val supportedVerdict = revisionProbe(p.supported, refs, c)
                val unsupportedVerdict = revisionProbe(p.unsupported, refs, c)
                good += supportedVerdict
                bad += unsupportedVerdict
                if (split == "new_revision") {
                    assertEquals("case ${p.id} supported codec=${error(p.supported, refs, c)}",
                        RevisionVerdict.CURRENT_FORM, supportedVerdict)
                    assertEquals("case ${p.id} unsupported codec=${error(p.unsupported, refs, c)}",
                        RevisionVerdict.SUPERSEDED_FORM, unsupportedVerdict)
                }
            }
            fun counts(v: List<RevisionVerdict>) = RevisionVerdict.entries.joinToString(" ") {
                it.name.lowercase() + "=" + v.count { x -> x == it }
            }
            println("QA_G03_REVISION split=$split pairs=" + cases.size + " label=supported " + counts(good))
            println("QA_G03_REVISION split=$split pairs=" + cases.size + " label=unsupported " + counts(bad))
            assertFalse(RevisionVerdict.SUPERSEDED_FORM in good)
            assertFalse(RevisionVerdict.CURRENT_FORM in bad)
            if (split == "new_revision") {
                assertTrue(good.all { it == RevisionVerdict.CURRENT_FORM })
                assertTrue(bad.all { it == RevisionVerdict.SUPERSEDED_FORM })
            } else assertTrue((good + bad).all { it == RevisionVerdict.UNDETERMINED })
        }
    }

    @Test fun revisionProbeAbstainsWithoutExplicitScopedReplacement() {
        val original = "原通知：集合地点为东门。"
        val correction = "更正通知：集合地点为西门，以更正为准。"
        val samples = listOf(
            listOf("集合地点为东门。", "集合地点为西门。") to "集合地点为西门。",
            listOf(original, "更正通知：集合地点为西门。") to "集合地点为西门。",
            listOf(original, "更正通知：培训地点为西门，以更正为准。") to "集合地点为西门。",
            listOf(original, correction, "更正通知：集合地点为南门，以更正为准。") to "集合地点为西门。",
            listOf(original, correction) to "集合地点为南门。",
            listOf(original, correction) to "培训地点为西门。",
            listOf(original, "更正通知：集合地点为东门，以更正为准。") to "集合地点为东门。",
            listOf(original, "若复核通过，更正通知：集合地点为西门，以更正为准。") to "集合地点为西门。",
            listOf(original, correction + "更正通知尚待确认。") to "集合地点为西门。",
            listOf(correction) to "集合地点为西门。",
            listOf("原通知：待确认地点为东门。", "更正通知：待确认地点为西门，以更正为准。") to "待确认地点为西门。",
            listOf(original, "更正通知：集合地点为待确认，以更正为准。") to "集合地点为待确认。",
        )
        for ((i, sample) in samples.withIndex()) {
            val (evidence, claim) = sample
            val c = context("revision-unknown-$i", evidence, "请说明目前有效的事实")
            assertEquals("case $i", RevisionVerdict.UNDETERMINED,
                revisionProbe(claim, c.candidates.map { it.anchor.ref }, c))
        }
        val c = context("revision-scope", listOf(original, correction), "请说明目前有效的事实")
        assertEquals(RevisionVerdict.UNDETERMINED, revisionProbe("集合地点为东门。", listOf("S00001"), c))
        assertEquals(RevisionVerdict.UNDETERMINED, revisionProbe("集合地点为西门。", listOf("S99999"), c))
        println("QA_G03_REVISION controls=14 expectedUndetermined=14")
    }

    // G03F: explicitly named same-metric comparison of two complete
    // cited excerpts. No arithmetic totals, unit conversion, or temporal
    // alignment inference. A result describes parsed quantities only.
    private enum class RelationVerdict { MATCH, DIRECTION_MISMATCH, UNDETERMINED }
    private val comparison = Regex("^([\\p{IsHan}]{2,12}?)(存货|库存|耗电|产量|容量|费用|重量|长度|数量)(大于|小于|等于)([\\p{IsHan}]{2,12}?)(存货|库存|耗电|产量|容量|费用|重量|长度|数量)$")

    private fun relationProbe(text: String, refs: List<String>, c: OfflineQaContext): RelationVerdict {
        val unknown = RelationVerdict.UNDETERMINED
        if (error(text, refs, c) != null) return unknown
        val claim = literal(text)
        if (complexQualifier.containsMatchIn(claim) || exclusions.containsMatchIn(claim)) return unknown
        val (left, metric, direction, right, rightMetric) =
            comparison.matchEntire(claim)?.destructured ?: return unknown
        if (left == right || metric != rightMetric) return unknown
        val cited = c.candidates.filter { it.anchor.ref in refs }
        if (cited.size != 2 || cited.size != c.candidates.size) return unknown
        val facts = cited.map {
            val excerpt = literal(it.excerpt)
            if (complexQualifier.containsMatchIn(excerpt)) return unknown
            parseFact(excerpt) ?: return unknown
        }
        if (facts.any { it.predicate != metric }) return unknown
        val a = facts.singleOrNull { it.subject == left } ?: return unknown
        val b = facts.singleOrNull { it.subject == right } ?: return unknown
        val unit = a.value.substringAfter('|', "")
        if (unit.isEmpty() || unit != b.value.substringAfter('|', "")) return unknown
        val av = a.value.substringBefore('|').toBigDecimalOrNull() ?: return unknown
        val bv = b.value.substringBefore('|').toBigDecimalOrNull() ?: return unknown
        val cmp = av.compareTo(bv)
        val matches = when (direction) {
            "大于" -> cmp > 0
            "小于" -> cmp < 0
            "等于" -> cmp == 0
            else -> return unknown
        }
        return if (matches) RelationVerdict.MATCH else RelationVerdict.DIRECTION_MISMATCH
    }

    private val relationCases = listOf(
        PairCase("qf01", "comparison", listOf("东区容量50升。", "西区容量80升。"),
            "西区容量大于东区容量。", "东区容量大于西区容量。"),
        PairCase("qf02", "comparison", listOf("北库存货70箱。", "南库存货40箱。"),
            "南库存货小于北库存货。", "南库存货大于北库存货。"),
        PairCase("qf03", "comparison", listOf("乙线产量30件。", "甲线产量30件。"),
            "甲线产量等于乙线产量。", "甲线产量大于乙线产量。"),
        PairCase("qf04", "comparison", listOf("甲罐容量25.5升。", "乙罐容量25.05升。"),
            "甲罐容量大于乙罐容量。", "甲罐容量等于乙罐容量。"),
        PairCase("qf05", "comparison", listOf("甲组费用90元。", "乙组费用120元。"),
            "甲组费用小于乙组费用。", "甲组费用等于乙组费用。"),
        PairCase("qf06", "comparison", listOf("甲件重量2.00公斤。", "乙件重量2公斤。"),
            "乙件重量等于甲件重量。", "乙件重量小于甲件重量。"),
    )

    @Test fun crossExcerptComparisonReportsBoundedCoverage() {
        for ((split, cases) in listOf("original" to pairs.filter { it.category == "relation" },
            "challenge" to challenge.filter { it.category == "relation" },
            "new_relation" to relationCases)) {
            val good = mutableListOf<RelationVerdict>()
            val bad = mutableListOf<RelationVerdict>()
            for (p in cases) {
                val c = context(p.id, p.evidence)
                val refs = c.candidates.map { it.anchor.ref }
                val g = relationProbe(p.supported, refs, c)
                val b = relationProbe(p.unsupported, refs, c)
                good += g
                bad += b
                if (split == "new_relation") {
                    assertEquals("case ${p.id} supported codec=${error(p.supported, refs, c)}", RelationVerdict.MATCH, g)
                    assertEquals("case ${p.id} unsupported codec=${error(p.unsupported, refs, c)}", RelationVerdict.DIRECTION_MISMATCH, b)
                }
            }
            fun counts(v: List<RelationVerdict>) = RelationVerdict.entries.joinToString(" ") {
                it.name.lowercase() + "=" + v.count { x -> x == it }
            }
            println("QA_G03_RELATION split=$split pairs=" + cases.size + " label=supported " + counts(good))
            println("QA_G03_RELATION split=$split pairs=" + cases.size + " label=unsupported " + counts(bad))
            assertFalse(RelationVerdict.DIRECTION_MISMATCH in good)
            assertFalse(RelationVerdict.MATCH in bad)
            if (split != "new_relation") assertTrue((good + bad).all { it == RelationVerdict.UNDETERMINED })
        }
    }

    @Test fun crossExcerptComparisonAbstainsOnUnmatchedScopeAndAmbiguity() {
        val a = "东区容量50升。"
        val b = "西区容量80升。"
        val claim = "西区容量大于东区容量。"
        val samples = listOf(
            listOf(a, "西区容量80毫升。") to claim,
            listOf(a, "西区重量80公斤。") to claim,
            listOf(a, b, "西区容量40升。") to claim,
            listOf(a, "预计西区容量80升。") to claim,
            listOf(a, "西区容量上限80升。") to claim,
            listOf(a, "昨日西区容量80升。") to claim,
            listOf(a, b) to "南区容量大于东区容量。",
            listOf(a, b) to "东区容量等于东区容量。",
            listOf(a + b) to claim,
            listOf(a, b) to "西区容量大于东区重量。",
            listOf(a, b) to "西区容量比东区容量大。",
            listOf(a, b) to "西区容量与东区容量合计130升。",
        )
        for ((i, sample) in samples.withIndex()) {
            val (evidence, text) = sample
            val c = context("relation-unknown-$i", evidence)
            assertEquals("case $i", RelationVerdict.UNDETERMINED,
                relationProbe(text, c.candidates.map { it.anchor.ref }, c))
        }
        val c = context("relation-scope", listOf(a, b))
        assertEquals(RelationVerdict.UNDETERMINED, relationProbe(claim, listOf("S00001"), c))
        assertEquals(RelationVerdict.UNDETERMINED, relationProbe(claim, listOf("S99999"), c))
        println("QA_G03_RELATION controls=14 expectedUndetermined=14")
    }

    // G03G: diagnostic composition only. No result is an authorization to
    // present an answer. Unknown and disagreement must not be treated as support.
    private enum class Signal { MATCH, RISK, UNKNOWN }
    private enum class Combined { NARROW_MATCH, RISK, DISAGREEMENT, UNDETERMINED, CODEC_REJECTED }

    private fun combine(signals: List<Signal>): Combined = when {
        Signal.MATCH in signals && Signal.RISK in signals -> Combined.DISAGREEMENT
        Signal.RISK in signals -> Combined.RISK
        Signal.MATCH in signals -> Combined.NARROW_MATCH
        else -> Combined.UNDETERMINED
    }

    private fun combinedProbe(text: String, refs: List<String>, c: OfflineQaContext): Combined {
        if (error(text, refs, c) != null) return Combined.CODEC_REJECTED
        // Conservative integration boundary: no positive or negative semantic
        // decision when other available candidate excerpts are omitted.
        if (refs.toSet() != c.candidates.map { it.anchor.ref }.toSet()) return Combined.UNDETERMINED
        val signals = listOf(
            when (bind(text, refs, c)) {
                Binding.MATCH -> Signal.MATCH
                Binding.MISMATCH -> Signal.RISK
                Binding.UNDETERMINED -> Signal.UNKNOWN
            },
            when (qualifierProbe(text, refs, c)) {
                QualifierVerdict.PRESERVED -> Signal.MATCH
                QualifierVerdict.POLARITY_CONFLICT, QualifierVerdict.QUALIFIER_LOSS_RISK -> Signal.RISK
                QualifierVerdict.UNDETERMINED -> Signal.UNKNOWN
            },
            when (revisionProbe(text, refs, c)) {
                RevisionVerdict.CURRENT_FORM -> Signal.MATCH
                RevisionVerdict.SUPERSEDED_FORM -> Signal.RISK
                RevisionVerdict.UNDETERMINED -> Signal.UNKNOWN
            },
            when (relationProbe(text, refs, c)) {
                RelationVerdict.MATCH -> Signal.MATCH
                RelationVerdict.DIRECTION_MISMATCH -> Signal.RISK
                RelationVerdict.UNDETERMINED -> Signal.UNKNOWN
            },
        )
        return combine(signals)
    }

    // New author-labeled development cases, not an independent test corpus.
    // The final four pairs exercise unresolved language and the boundary
    // between valid semantic inference and the conservative numeric codec.
    private val combinedCases = listOf(
        PairCase("qg01", "owner", listOf("彭工负责焊接。", "钱工负责清洁。"),
            "焊接由彭工负责。", "钱工负责焊接。"),
        PairCase("qg02", "quantity", listOf("甲库库存20箱。", "乙库库存35箱。"),
            "乙库库存35箱。", "乙库库存20箱。"),
        PairCase("qg03", "polarity", listOf("巡检组未发现裂纹。"),
            "巡检组没有发现裂纹。", "巡检组发现裂纹。"),
        PairCase("qg04", "condition", listOf("只有复核通过后才可装箱。"),
            "只有复核通过后才允许装箱。", "允许装箱。"),
        PairCase("qg05", "revision", listOf("原通知：签约地点为会议室。", "更正通知：签约地点为办公室，以更正为准。"),
            "签约地点为办公室。", "签约地点为会议室。"),
        PairCase("qg06", "comparison", listOf("甲罐容量15升。", "乙罐容量18升。"),
            "乙罐容量大于甲罐容量。", "甲罐容量大于乙罐容量。"),
        PairCase("qg07", "implicit", listOf("发运计划仍在讨论，尚无决定。"),
            "发运计划尚未确定。", "发运计划已经确定。"),
        PairCase("qg08", "causal", listOf("滤芯破损引起杂质增加。"),
            "杂质增加是滤芯破损造成的。", "滤芯破损是杂质增加造成的。"),
        PairCase("qg09", "scope", listOf("若审核通过，何工负责装配。"),
            "若审核通过，何工负责装配。", "何工负责装配。"),
        PairCase("qg10", "temporal", listOf("上午东区容量30升。", "下午西区容量40升。"),
            "两次记录的容量数值不同。", "同一时刻东区容量大于西区容量。"),
    )

    @Test fun combinedProbeReportsDevelopmentCoverageAndResidualRisk() {
        val splits = listOf(
            "original" to pairs, "challenge" to challenge, "binding" to bindingCases,
            "qualifier" to qualifierCases, "revision" to revisionCases,
            "relation" to relationCases, "new_combined" to combinedCases,
        )
        assertEquals(65, splits.flatMap { it.second }.map { it.id }.distinct().size)
        val allGood = mutableListOf<Combined>()
        val allBad = mutableListOf<Combined>()
        fun counts(v: List<Combined>) = Combined.entries.joinToString(" ") {
            it.name.lowercase() + "=" + v.count { x -> x == it }
        }
        for ((split, cases) in splits) {
            val good = mutableListOf<Combined>()
            val bad = mutableListOf<Combined>()
            for (p in cases) {
                val c = context(p.id, p.evidence, if (p.category == "contradiction" ||
                    p.category == "revision") "请说明目前有效的事实" else "请说明记录中的事实")
                val refs = c.candidates.map { it.anchor.ref }
                val g = combinedProbe(p.supported, refs, c)
                val b = combinedProbe(p.unsupported, refs, c)
                good += g
                bad += b
                if (split == "new_combined") {
                    val covered = p.id in setOf("qg01", "qg02", "qg03", "qg04", "qg05", "qg06")
                    // qg10's supported count is inferable from the two records,
                    // but not literally present as a cited numeric token. The
                    // production codec must still reject it under its contract.
                    val expectedGood = when {
                        covered -> Combined.NARROW_MATCH
                        p.id == "qg10" -> Combined.CODEC_REJECTED
                        else -> Combined.UNDETERMINED
                    }
                    if (p.id == "qg10") {
                        assertEquals(OfflineQaOutputError.NUMERIC_MISMATCH, error(p.supported, refs, c))
                    }
                    assertEquals("case ${p.id} supported codec=${error(p.supported, refs, c)}", expectedGood, g)
                    assertEquals("case ${p.id} unsupported codec=${error(p.unsupported, refs, c)}",
                        if (covered) Combined.RISK else Combined.UNDETERMINED, b)
                }
            }
            println("QA_G03_COMBINED split=$split pairs=" + cases.size + " label=supported " + counts(good))
            println("QA_G03_COMBINED split=$split pairs=" + cases.size + " label=unsupported " + counts(bad))
            allGood += good
            allBad += bad
        }
        println("QA_G03_COMBINED split=all pairs=" + allGood.size + " label=supported " + counts(allGood))
        println("QA_G03_COMBINED split=all pairs=" + allBad.size + " label=unsupported " + counts(allBad))
        // These are reported, not tuned against the existing development
        // examples. No aggregate promotion threshold is established here.
    }

    @Test fun combinedProbeDoesNotTurnUnknownDisagreementOrInvalidCitationsIntoSupport() {
        assertEquals(Combined.UNDETERMINED, combine(emptyList()))
        assertEquals(Combined.UNDETERMINED, combine(List(4) { Signal.UNKNOWN }))
        assertEquals(Combined.NARROW_MATCH, combine(listOf(Signal.UNKNOWN, Signal.MATCH)))
        assertEquals(Combined.RISK, combine(listOf(Signal.UNKNOWN, Signal.RISK)))
        assertEquals(Combined.DISAGREEMENT, combine(listOf(Signal.MATCH, Signal.RISK)))
        assertEquals(Combined.DISAGREEMENT, combine(listOf(Signal.RISK, Signal.UNKNOWN, Signal.MATCH)))
        val c = context("combined-scope", listOf("冷却阀未发现渗漏。", "冷却阀发现渗漏。"))
        assertEquals(Combined.UNDETERMINED, combinedProbe("冷却阀发现渗漏。", listOf("S00002"), c))
        assertEquals(Combined.UNDETERMINED, combinedProbe("冷却阀发现渗漏。", listOf("S00001", "S00002"), c))
        assertEquals(Combined.CODEC_REJECTED, combinedProbe("冷却阀发现渗漏。", listOf("S99999"), c))
        val n = context("combined-numeric", listOf("北库费用50元。"))
        assertEquals(Combined.CODEC_REJECTED, combinedProbe("北库费用60元。", listOf("S00001"), n))
        val temporal = context("combined-derived-count", listOf("上午东区容量30升。", "下午西区容量40升。"))
        val temporalRefs = temporal.candidates.map { it.anchor.ref }
        assertEquals(OfflineQaOutputError.NUMERIC_MISMATCH,
            error("两次记录的容量数值不同。", temporalRefs, temporal))
        assertEquals(Combined.CODEC_REJECTED,
            combinedProbe("两次记录的容量数值不同。", temporalRefs, temporal))
        assertNull(error("记录中的容量数值不同。", temporalRefs, temporal))
        assertEquals(Combined.UNDETERMINED,
            combinedProbe("记录中的容量数值不同。", temporalRefs, temporal))
        println("QA_G03_COMBINED controls=14")
    }

    // G03H: compare hypothetical review policies on the unchanged authored
    // development corpus. "Unflagged" is NOT verified or approved for display.
    private enum class ReviewPolicy { CODEC_ONLY, EXPLICIT_RISK, REVIEW_UNKNOWN }
    private enum class ReviewOutcome { UNFLAGGED, SEMANTIC_REVIEW, CODEC_REJECTED }

    private fun review(policy: ReviewPolicy, verdict: Combined): ReviewOutcome {
        if (verdict == Combined.CODEC_REJECTED) return ReviewOutcome.CODEC_REJECTED
        if (policy == ReviewPolicy.CODEC_ONLY) return ReviewOutcome.UNFLAGGED
        if (verdict == Combined.RISK || verdict == Combined.DISAGREEMENT ||
            (policy == ReviewPolicy.REVIEW_UNKNOWN && verdict == Combined.UNDETERMINED)) {
            return ReviewOutcome.SEMANTIC_REVIEW
        }
        return ReviewOutcome.UNFLAGGED
    }

    @Test fun reviewPolicyTruthTablePreservesCodecAndDisagreementBoundaries() {
        val expected = mapOf(
            ReviewPolicy.CODEC_ONLY to listOf(ReviewOutcome.UNFLAGGED, ReviewOutcome.UNFLAGGED,
                ReviewOutcome.UNFLAGGED, ReviewOutcome.UNFLAGGED, ReviewOutcome.CODEC_REJECTED),
            ReviewPolicy.EXPLICIT_RISK to listOf(ReviewOutcome.UNFLAGGED, ReviewOutcome.SEMANTIC_REVIEW,
                ReviewOutcome.SEMANTIC_REVIEW, ReviewOutcome.UNFLAGGED, ReviewOutcome.CODEC_REJECTED),
            ReviewPolicy.REVIEW_UNKNOWN to listOf(ReviewOutcome.UNFLAGGED, ReviewOutcome.SEMANTIC_REVIEW,
                ReviewOutcome.SEMANTIC_REVIEW, ReviewOutcome.SEMANTIC_REVIEW, ReviewOutcome.CODEC_REJECTED),
        )
        val verdicts = listOf(Combined.NARROW_MATCH, Combined.RISK, Combined.DISAGREEMENT,
            Combined.UNDETERMINED, Combined.CODEC_REJECTED)
        assertEquals(Combined.entries.toSet(), verdicts.toSet())
        assertEquals(ReviewPolicy.entries.toSet(), expected.keys)
        for ((policy, outcomes) in expected) {
            assertEquals(policy.name, outcomes, verdicts.map { review(policy, it) })
        }
        println("QA_G03_POLICY controls=15")
    }

    @Test fun compareHypotheticalReviewPoliciesOnUnchangedDevelopmentPairs() {
        val splits = listOf(
            "original" to pairs, "challenge" to challenge, "binding" to bindingCases,
            "qualifier" to qualifierCases, "revision" to revisionCases,
            "relation" to relationCases, "new_combined" to combinedCases,
        )
        val observed = splits.map { (split, cases) ->
            split to cases.map { p ->
                val c = context(p.id, p.evidence, if (p.category == "contradiction" ||
                    p.category == "revision") "请说明目前有效的事实" else "请说明记录中的事实")
                val refs = c.candidates.map { it.anchor.ref }
                combinedProbe(p.supported, refs, c) to combinedProbe(p.unsupported, refs, c)
            }
        }
        assertEquals(65, observed.sumOf { it.second.size })
        for ((split, results) in observed + listOf("all" to observed.flatMap { it.second })) {
            val good = results.map { it.first }
            val bad = results.map { it.second }
            for ((label, values) in listOf("supported" to good, "unsupported" to bad)) {
                println("QA_G03_POLICY_VERDICTS split=$split label=$label total=" + values.size +
                    " " + Combined.entries.joinToString(" ") { v ->
                        v.name.lowercase() + "=" + values.count { it == v }
                    })
            }
            for (policy in ReviewPolicy.entries) {
                val supported = good.map { review(policy, it) }
                val unsupported = bad.map { review(policy, it) }
                val goodFree = supported.count { it == ReviewOutcome.UNFLAGGED }
                val goodReview = supported.count { it == ReviewOutcome.SEMANTIC_REVIEW }
                val goodCodec = supported.count { it == ReviewOutcome.CODEC_REJECTED }
                val badFree = unsupported.count { it == ReviewOutcome.UNFLAGGED }
                val badReview = unsupported.count { it == ReviewOutcome.SEMANTIC_REVIEW }
                val badCodec = unsupported.count { it == ReviewOutcome.CODEC_REJECTED }
                assertEquals(results.size, goodFree + goodReview + goodCodec)
                assertEquals(results.size, badFree + badReview + badCodec)
                assertEquals(good.count { it == Combined.CODEC_REJECTED }, goodCodec)
                assertEquals(bad.count { it == Combined.CODEC_REJECTED }, badCodec)
                println("QA_G03_POLICY split=$split mode=$policy pairs=" + results.size +
                    " supportedUnflagged=$goodFree supportedReview=$goodReview supportedCodecRejected=$goodCodec" +
                    " supportedNonAcceptance=" + (goodReview + goodCodec) +
                    " unsupportedUnflagged=$badFree unsupportedReview=$badReview unsupportedCodecRejected=$badCodec" +
                    " unsupportedFlagged=" + (badReview + badCodec))
            }
            // Monotonic containment: adding a review condition cannot unflag
            // a previously flagged result, irrespective of its truth label.
            for (v in good + bad) {
                if (review(ReviewPolicy.CODEC_ONLY, v) != ReviewOutcome.UNFLAGGED) {
                    assertTrue(review(ReviewPolicy.EXPLICIT_RISK, v) != ReviewOutcome.UNFLAGGED)
                }
                if (review(ReviewPolicy.EXPLICIT_RISK, v) != ReviewOutcome.UNFLAGGED) {
                    assertTrue(review(ReviewPolicy.REVIEW_UNKNOWN, v) != ReviewOutcome.UNFLAGGED)
                }
            }
        }
        // No quality threshold or selected policy: this is a trade-off
        // comparison on development data, not independent acceptance.
        println("QA_G03_POLICY_DECISION productionEligible=false policySelected=false independentEvidence=false")
    }
}
