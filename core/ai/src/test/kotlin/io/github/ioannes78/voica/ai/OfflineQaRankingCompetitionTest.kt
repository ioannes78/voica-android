package io.github.ioannes78.voica.ai

import org.junit.Assert.*
import org.junit.Test

/** Development-only ranking diagnostics; no frozen holdout examples used. */
class OfflineQaRankingCompetitionTest {
    internal data class Case(val id: String, val question: String, val gold: String,
        val distractors: List<String>, val rationale: String)

    internal val cases = listOf(
        Case("rank-01", "消防水泵压力", "消防水泵压力为六百千帕",
            listOf("消防通道畅通", "水泵外壳清洁", "压力表已登记"), "完整设备与属性匹配"),
        Case("rank-02", "冷却液浓度", "冷却液浓度保持百分之八",
            listOf("冷却液包装完好", "浓度仪器已送检", "冷却系统检查完毕"), "对象与测量属性"),
        Case("rank-03", "展厅照明功率", "展厅照明功率为120瓦",
            listOf("展厅布局已经确定", "照明线路已布置", "电机功率120瓦"), "数字相同但对象不同"),
        Case("rank-04", "冷链运输温度", "冷链运输温度为零下十八度",
            listOf("冷链车辆已登记", "运输路线已确认", "室内温度适宜"), "组合主题"),
        Case("rank-05", "包装密封检验", "包装密封检验结果合格",
            listOf("包装设计已完成", "密封材料已到货", "原料检验正在进行"), "组合对象和动作"),
        Case("rank-06", "实验室通风频率", "实验室通风频率为每小时六次",
            listOf("实验室已经清洁", "通风设备正常", "巡检频率为每天一次"), "对象属性区别"),
        Case("rank-07", "PLC通信地址", "PLC通信地址为192.168.1.20",
            listOf("PLC电源正常", "通信线路已检查", "办公地址已更新"), "混合英文及中文"),
        Case("rank-08", "档案保管期限", "档案保管期限为十年",
            listOf("档案已经整理", "保管柜更换门锁", "合同期限为三年"), "对象期限区别"),
        Case("rank-09", "电梯制动距离", "电梯制动距离为三十厘米",
            listOf("电梯轿厢清洁", "制动器已采购", "运输距离三十公里"), "不同对象单位"),
        Case("rank-10", "滤芯更换周期", "滤芯更换周期为三个月",
            listOf("滤芯型号已登记", "灯具更换完成", "巡检周期为两周"), "对象与周期"),
        Case("rank-11", "供应商报价", "供货商报盘为每件18元",
            listOf("供应商通讯录更新", "零售价格已经公示", "供应商正在登记"), "同义概念竞争"),
        Case("rank-12", "机器什么时候恢复", "机器恢复运行时间为周四",
            listOf("停机检修两天", "设备检修正在进行", "机器外壳已经清洁"), "直接证据与方向性主题竞争"),
    )

    private fun ref(i: Int) = "S" + (i + 1).toString().padStart(5, '0')

    internal fun snapshot(id: String, texts: List<String>): OfflineQaSnapshot =
        OfflineQaSnapshot.from(StructuredTranscriptInput(
            recordingId = id, transcriptionId = "tx-$id",
            inputContentDigest = "a".repeat(64), transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "asset-$id", canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = texts.size * 16000L, languageConfig = "zh", alignmentId = null,
            units = texts.mapIndexed { i, text -> StructuredTranscriptUnit(
                EvidenceSourceRef(ref(i), TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT,
                    "segment-$i", if (i % 2 == 0) "a" else "b", null, null, false, false,
                    i * 16000L, (i + 1) * 16000L), text, "zh") }
        ))

    @Test fun competitionAcrossPositionsAndCandidateCaps() {
        assertEquals(12, cases.size)
        assertEquals(cases.size, cases.map { it.id }.distinct().size)
        var runs = 0
        var top1 = 0
        var top3 = 0
        var top12 = 0
        var packedHits = 0
        var budgetFailures = 0
        var omitted = 0
        var reciprocalRank = 0.0
        for (c in cases) {
            assertTrue(c.rationale.isNotBlank())
            val distractors = List(18) { i -> c.distractors[i % c.distractors.size] + "。记录编号" + (i + 1) }
            for (position in listOf(0, 9, 18)) {
                val texts = distractors.toMutableList().apply { add(position, c.gold) }
                val s = snapshot(c.id + "-" + position, texts)
                val request = OfflineQaRequest(s.source, c.question)
                val gold = ref(position)
                val seedRanking = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = 12, neighborRadius = 0))
                    .retrieve(request, s)
                val result = OfflineQaRetrieval().retrieve(request, s)
                val order = result.candidates.map { it.anchor.ref }
                val rank = order.indexOf(gold) + 1
                val one = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = 1, neighborRadius = 0)).retrieve(request, s)
                val three = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = 3, neighborRadius = 0)).retrieve(request, s)
                assertEquals(c.id, seedRanking.candidates.take(1), one.candidates)
                assertEquals(c.id, seedRanking.candidates.take(3), three.candidates)
                assertEquals(c.id, seedRanking.candidates, result.candidates.take(seedRanking.candidates.size))
                assertEquals(c.id, order, OfflineQaRetrieval().retrieve(request, s).candidates.map { it.anchor.ref })
                assertTrue(c.id, order.size <= 12)
                assertEquals(c.id, order.size, order.distinct().size)
                result.candidates.forEach { assertEquals(c.id, s.resolve(it.anchor.ref), it) }
                if (rank == 1) top1++
                if (gold in three.allowedRefs) top3++
                if (rank > 0) { top12++; reciprocalRank += 1.0 / rank }
                val packed = OfflineQaContextPacker().pack(s, result)
                val ready = packed as? OfflineQaPackingResult.Ready
                val refs = ready?.context?.allowedRefs.orEmpty()
                if (gold in refs) packedHits++
                if (packed == OfflineQaPackingResult.BudgetExceeded) budgetFailures++
                omitted += order.size - refs.size
                if (ready != null) {
                    assertEquals(c.id, result.candidates.take(refs.size), ready.context.candidates)
                    assertEquals(c.id, OfflineQaResponseFormat.jsonSchema(refs), ready.responseJsonSchema)
                    assertTrue(c.id, ready.estimatedInputTokens <= OfflineQaPromptContract.MAX_ESTIMATED_INPUT)
                }
                if (rank != 1 || gold !in refs) println("QA_RANK_CASE id=${c.id} position=$position rank=$rank packed=${gold in refs}")
                runs++
            }
        }
        assertEquals(36, runs)
        println("QA_RANK runs=$runs top1=$top1 top3Seeds=$top3 top12=$top12 packed=$packedHits " +
            "mrr12=" + "%.4f".format(java.util.Locale.ROOT, reciprocalRank / runs) +
            " omitted=$omitted budgetFailures=$budgetFailures")
        // Ranking quality remains diagnostic until the baseline is measured.
    }

    @Test fun halfOpenScopeAndSpeakerExcludeEvenExactMatches() {
        val s = snapshot("scope", listOf("冷却液浓度为8%", "冷却液浓度为9%", "冷却液浓度为10%", "冷却液浓度为11%"))
        val request = OfflineQaRequest(s.source, "冷却液浓度", speakerId = "a",
            sampleRange = OfflineQaSampleRange(16000, 48000))
        val result = OfflineQaRetrieval().retrieve(request, s)
        assertEquals(listOf("S00003"), result.candidates.map { it.anchor.ref })
        assertEquals(s.resolve("S00003"), result.candidates.single())
    }
}
