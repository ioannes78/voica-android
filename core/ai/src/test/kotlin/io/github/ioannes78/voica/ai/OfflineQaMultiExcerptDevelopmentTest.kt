package io.github.ioannes78.voica.ai

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/** R6A synthetic development only; no frozen holdout rows or model inference. */
class OfflineQaMultiExcerptDevelopmentTest {
    private data class Case(val id: String, val category: String, val question: String,
        val gold: String, val distractors: List<String>, val rationale: String)

    private val cases = listOf(
        Case("r6-01", "colloquial", "这批木料怎么还不能用", "木材含水率超标，暂缓投入加工。", listOf("木料堆放区已经腾空。", "含水率检测仪已经送校。", "加工车间照明改造完成。", "这批木料的标签已经印好。"), "含水率超标解释暂缓加工。"),
        Case("r6-02", "colloquial", "那扇门合不上是哪里出毛病", "仓库卷帘门导轨变形，关闭时卡滞。", listOf("仓库门钥匙交给夜班。", "卷帘门外部重新刷漆。", "导轨采购申请正在流转。", "门合不上这一情况已上报。"), "导轨变形解释关闭卡滞。"),
        Case("r6-03", "colloquial", "这场活动的钱谁先垫了", "志愿者活动支出由周老师先行支付。", listOf("活动场地已布置完毕。", "钱款登记表新增一列。", "志愿者名单已核对。", "垫付凭证格式已经统一。"), "先行支付者是答案。"),
        Case("r6-04", "colloquial", "老是掉线是哪个零部件惹的祸", "无线采集终端频繁断连，根因是天线接头松脱。", listOf("掉线记录已发给值班人员。", "采集终端外观无明显破损。", "备用天线已入库。", "零部件编码清单已更新。"), "天线接头松脱是根因。"),
        Case("r6-05", "unseen_domain", "谁负责把展品送回原收藏单位", "展览撤场后的藏品返还由登记员何老师统筹。", listOf("展品运输箱已清点。", "收藏单位联系方式已汇总。", "撤场通道已划定。", "返还手续模板已打印。"), "登记员统筹返还。"),
        Case("r6-06", "unseen_domain", "果园多久补一次水", "苹果园滴灌计划调整为每隔四天一次。", listOf("果园入口正在整修。", "补水管道已冲洗。", "滴灌设备说明书已领取。", "四天的天气预报已经转发。"), "滴灌间隔是答案。"),
        Case("r6-07", "unseen_domain", "合唱排练从哪一天起改到晚上", "合唱团自下周二开始，将彩排统一改到晚间。", listOf("合唱排练室灯已更换。", "晚上场馆仍可开放。", "合唱团报名资料已整理。", "下周排练签到表已打印。"), "下周二为明确起始日。"),
        Case("r6-08", "unseen_domain", "旧底片怎么保存才不发霉", "胶片档案须存于恒湿干燥柜，防止霉变。", listOf("旧底片扫描顺序已编号。", "档案保存制度正在讨论。", "干燥柜外壳已清洁。", "发霉的照片已单独登记。"), "恒湿干燥柜是防霉条件。"),
        Case("r6-09", "composition", "北区水箱的液位报警上限", "北区储水箱高液位报警设为八十五厘米。", listOf("南区水箱的液位报警上限为七十厘米。", "北区水箱排水阀已经检查。", "北区低液位报警设置为十厘米。", "液位报警记录已经存档。"), "区域、设备、高液位阈值共同约束。"),
        Case("r6-10", "composition", "夜班空压机巡检责任人", "夜班压缩空气机组的巡视检查由赵师傅承担。", listOf("白班空压机巡检由林师傅负责。", "夜班人员名单贴在门口。", "空压机巡检表已打印。", "夜班照明由许工负责。"), "班次、设备、任务共同约束。"),
        Case("r6-11", "composition", "二号冷库门禁预计什么时候修完", "第二冷库门锁故障预计周三下午修复完成。", listOf("一号冷库门禁故障已经修好。", "二号冷库温度检查定在周五。", "门禁维修申请已提交。", "冷库故障登记时间为周一。"), "预计时间不是已完成事实。"),
        Case("r6-12", "composition", "春季少年组报名截止是哪天", "春季少年组登记报名最晚到五月十二日。", listOf("春季成人组报名截止为五月九日。", "少年组报名表已经上传。", "春季报名收费标准已经公布。", "秋季少年组报名尚未启动。"), "赛季与组别共同约束。")
    )
    private val background = listOf(
        "会议室投影设备已经归还。", "茶水间水壶需要清洁。", "办公室窗帘已安装。",
        "公共通道的纸箱已经搬走。", "会议纪要归档目录已经调整。", "停车区域新增指示牌。",
        "值班室墙面完成修补。", "桌面文具完成盘点。", "打印机墨盒已经更换。",
        "楼梯扶手已经擦拭。", "公用插座检查正常。", "垃圾分类标识已经更新。",
    )
    private val snapshots = OfflineQaRankingCompetitionTest()
    private val seedRetrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
    private val production = OfflineQaRetrieval()
    private val packer = OfflineQaContextPacker()

    private enum class Probe { BASELINE, RARE_HAN, SKIP_BIGRAM }

    private data class Metrics(
        var runs: Int = 0, var isolated: Int = 0, var seed1: Int = 0,
        var seed3: Int = 0, var seed12: Int = 0, var retrieved: Int = 0,
        var packed: Int = 0, var negatives: Int = 0, var negativeEmpty: Int = 0,
        var negativeCandidates: Int = 0, var budgetFailures: Int = 0,
        var lexicalGap: Int = 0, var neighborRescue: Int = 0, var seedCapLoss: Int = 0,
        var rankingLoss: Int = 0, var packingLoss: Int = 0,
    ) {
        fun report(category: String) {
            fun ratio(n: Int, d: Int) = if (d == 0) "NA" else "%.4f".format(Locale.ROOT, n.toDouble() / d)
            println("QA_R6 category=$category runs=$runs isolatedHit=$isolated seed1=$seed1 " +
                "seed3=$seed3 seed12=$seed12 retrieved=$retrieved packed=$packed " +
                "recall=" + ratio(retrieved, runs) + " packingRecall=" + ratio(packed, runs) +
                " negatives=$negatives negativeEmpty=$negativeEmpty negativeCandidates=$negativeCandidates " +
                "budgetFailures=$budgetFailures lexicalGap=$lexicalGap neighborRescue=$neighborRescue " +
                "seedCapLoss=$seedCapLoss rankingLoss=$rankingLoss packingLoss=$packingLoss")
        }
    }

    @Test fun exactTextDevelopmentOverlapGuard() {
        val fixed = OfflineQaRetrievalBenchmarkTest().fixtures.filter {
            it.split == "development" && it.invalid.isEmpty()
        }
        val r2 = OfflineQaRetrievalGeneralizationTest().cases
        val oldQuestions = fixed.map { it.question }.toSet() + r2.map { it.question }
        val oldExcerpts = fixed.flatMap { it.excerpts }.toSet() + r2.map { it.excerpt }
        assertEquals(12, cases.size)
        assertEquals(12, cases.map { it.id }.distinct().size)
        assertEquals(12, cases.map { it.question }.distinct().size)
        assertEquals(12, cases.map { it.gold }.distinct().size)
        assertEquals(3, cases.groupBy { it.category }.size)
        assertTrue(cases.groupBy { it.category }.values.all { it.size == 4 })
        assertTrue(cases.none { it.question in oldQuestions || it.gold in oldExcerpts })
        cases.forEach { c ->
            assertTrue(c.id, c.rationale.isNotBlank())
            val texts = c.distractors + background + c.gold
            assertEquals(c.id, 17, texts.size)
            assertEquals(c.id, texts.size, texts.distinct().size)
        }
    }

    @Test fun baselineSeparatesCoverageCompetitionAndPacking() {
        val all = Metrics()
        val categories = cases.map { it.category }.distinct().associateWith { Metrics() }
        for (c in cases) {
            val metrics = listOf(all, categories.getValue(c.category))
            val alone = snapshots.snapshot(c.id + "-alone", listOf(c.gold))
            val isolated = "S00001" in seedRetrieval.retrieve(OfflineQaRequest(alone.source, c.question), alone).allowedRefs
            val distractors = c.distractors + background
            for (position in listOf(0, 8, 16)) {
                val texts = distractors.toMutableList().apply { add(position, c.gold) }
                val snapshot = snapshots.snapshot(c.id + "-$position", texts)
                val request = OfflineQaRequest(snapshot.source, c.question)
                val gold = snapshot.evidence[position].anchor.ref
                val seeds = seedRetrieval.retrieve(request, snapshot).candidates.map { it.anchor.ref }
                val result = production.retrieve(request, snapshot)
                val refs = result.candidates.map { it.anchor.ref }
                assertEquals(c.id, seeds, refs.take(seeds.size))
                assertEquals(c.id, refs, production.retrieve(request, snapshot).candidates.map { it.anchor.ref })
                assertTrue(c.id, refs.size <= 12)
                assertEquals(c.id, refs.size, refs.distinct().size)
                result.candidates.forEach { assertEquals(c.id, snapshot.resolve(it.anchor.ref), it) }
                val packed = packer.pack(snapshot, result)
                val kept = (packed as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                assertTrue(c.id, result.allowedRefs.containsAll(kept))
                metrics.forEach { m ->
                    m.runs++
                    if (isolated) m.isolated++ else m.lexicalGap++
                    if (gold !in seeds && gold in refs) m.neighborRescue++
                    if (isolated && gold !in seeds) m.seedCapLoss++
                    if (gold in seeds && seeds.firstOrNull() != gold) m.rankingLoss++
                    if (gold in refs && gold !in kept) m.packingLoss++
                    if (seeds.firstOrNull() == gold) m.seed1++
                    if (gold in seeds.take(3)) m.seed3++
                    if (gold in seeds) m.seed12++
                    if (gold in refs) m.retrieved++
                    if (gold in kept) m.packed++
                    if (packed == OfflineQaPackingResult.BudgetExceeded) m.budgetFailures++
                }
                if (gold !in kept || seeds.firstOrNull() != gold) {
                    println("QA_R6_CASE id=" + c.id + " position=$position isolated=$isolated " +
                        "seedRank=" + (seeds.indexOf(gold) + 1) + " retrieved=" + (gold in refs) + " packed=" + (gold in kept))
                }
            }
            // Paired negative: remove only answer-bearing excerpt. Topical retrieval is not hallucination.
            val negative = snapshots.snapshot(c.id + "-negative", distractors)
            val request = OfflineQaRequest(negative.source, c.question)
            val result = production.retrieve(request, negative)
            val refs = result.candidates.map { it.anchor.ref }
            assertEquals(c.id, refs, production.retrieve(request, negative).candidates.map { it.anchor.ref })
            val packed = packer.pack(negative, result)
            metrics.forEach { m ->
                m.negatives++
                if (refs.isEmpty()) m.negativeEmpty++
                m.negativeCandidates += refs.size
                if (packed == OfflineQaPackingResult.BudgetExceeded) m.budgetFailures++
            }
        }
        assertEquals(36, all.runs)
        assertEquals(12, all.negatives)
        assertEquals(0, all.budgetFailures)
        assertTrue(all.packed <= all.retrieved)
        all.report("all")
        categories.forEach { (category, metrics) -> metrics.report(category) }
        // Quality numbers remain diagnostic; do not lower the fixed P7B gate.
    }

    // Test-only bounded seed backoff. Original seeds always precede additional
    // candidates. No learned weights, evidence-text rewriting or answer tokens.
    // A single character or numeric-only query cannot create a fallback seed.
    private val ignoredHan = "零〇一二两三四五六七八九十百千万亿点负正的了是有在和与及为个这那吗呢么如何谁哪什么请问"
        .codePoints().toArray().toSet()

    private fun hanRuns(text: String): List<IntArray> =
        Regex("\\p{IsHan}+").findAll(OfflineQaLexicalTokenizer.normalize(text))
            .map { it.value.codePoints().toArray() }.toList()

    private fun rareTerms(text: String, probe: Probe): Set<String> = buildSet {
        for (run in hanRuns(text)) {
            if (probe == Probe.RARE_HAN) {
                for (cp in run) if (cp !in ignoredHan) add(String(intArrayOf(cp), 0, 1))
            } else if (probe == Probe.SKIP_BIGRAM) {
                for (i in 0 until run.size - 2) {
                    val a = run[i]
                    val b = run[i + 2]
                    if (a !in ignoredHan && b !in ignoredHan && a != b) {
                        add(String(intArrayOf(a, b), 0, 2))
                    }
                }
            }
        }
    }

    private fun seedProbe(request: OfflineQaRequest, snapshot: OfflineQaSnapshot, probe: Probe): List<String> {
        val base = seedRetrieval.retrieve(request, snapshot).candidates.map { it.anchor.ref }
        if (probe == Probe.BASELINE || base.size >= 12) return base
        // Do not introduce fallback on unresolved or resolved history turns:
        // this experimental entry is only called with standalone development queries.
        val query = rareTerms(request.question, probe)
        if (query.isEmpty()) return base
        val eligible = snapshot.evidence.filter { e ->
            val range = request.sampleRange
            (request.speakerId == null || request.speakerId == e.speakerId) &&
                (range == null || (e.anchor.startSampleIndex < range.endExclusive &&
                    e.anchor.endSampleIndexExclusive > range.start))
        }
        val overlaps = eligible.map { rareTerms(it.excerpt, probe).intersect(query) }
        val df = query.associateWith { term -> overlaps.count { term in it } }
        val ranked = eligible.indices.mapNotNull { i ->
            val ref = eligible[i].anchor.ref
            val terms = overlaps[i]
            val rare = terms.count { 2L * df.getValue(it) <= eligible.size || eligible.size == 1 }
            val eligibleMatch = when (probe) {
                Probe.RARE_HAN -> terms.size >= 2 && rare >= 1
                Probe.SKIP_BIGRAM -> terms.isNotEmpty() && rare >= 1
                Probe.BASELINE -> false
            }
            if (!eligibleMatch || ref in base) null
            else Triple(i, ref, terms.size + rare)
        }.sortedWith(compareByDescending<Triple<Int, String, Int>> { it.third }.thenBy { it.first })
        return base + ranked.take(12 - base.size).map { it.second }
    }

    @Test fun boundedBackoffComparisonDevelopmentOnly() {
        for (probe in Probe.entries) {
            var total = 0
            var hits = 0
            var top1 = 0
            var packedHits = 0
            var added = 0
            var negativeCandidates = 0
            var negativeAdded = 0
            var budgetFailures = 0
            for (c in cases) {
                val distractors = c.distractors + background
                for (position in listOf(0, 8, 16)) {
                    val texts = distractors.toMutableList().apply { add(position, c.gold) }
                    val s = snapshots.snapshot(c.id + "-probe-" + position, texts)
                    val q = OfflineQaRequest(s.source, c.question)
                    val base = seedProbe(q, s, Probe.BASELINE)
                    val refs = seedProbe(q, s, probe)
                    val gold = s.evidence[position].anchor.ref
                    assertEquals(c.id, base, refs.take(base.size))
                    assertEquals(c.id, refs, seedProbe(q, s, probe))
                    assertTrue(c.id, refs.size <= 12 && refs.distinct().size == refs.size)
                    val context = OfflineQaContext(q, s, refs)
                    val packed = packer.pack(s, context)
                    val kept = (packed as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                    assertTrue(c.id, refs.containsAll(kept))
                    total++
                    if (gold in refs) hits++
                    if (refs.firstOrNull() == gold) top1++
                    if (gold in kept) packedHits++
                    added += refs.size - base.size
                    if (packed == OfflineQaPackingResult.BudgetExceeded) budgetFailures++
                }
                val s = snapshots.snapshot(c.id + "-probe-negative", distractors)
                val q = OfflineQaRequest(s.source, c.question)
                val base = seedProbe(q, s, Probe.BASELINE)
                val refs = seedProbe(q, s, probe)
                assertEquals(c.id, base, refs.take(base.size))
                negativeCandidates += refs.size
                negativeAdded += refs.size - base.size
            }
            assertEquals(36, total)
            assertEquals(0, budgetFailures)
            assertTrue(packedHits <= hits)
            println("QA_R6_PROBE algorithm=$probe runs=$total seedHits=$hits top1=$top1 packed=$packedHits " +
                "addedCandidates=$added negatives=12 negativeCandidates=$negativeCandidates " +
                "negativeAdded=$negativeAdded budgetFailures=$budgetFailures")
        }
    }

    @Test fun backoffRespectsNumericOnlyAndScope() {
        val s = snapshots.snapshot("r6-probe-scope", listOf(
            "紫藤枝条需要修剪", "紫藤枝条完成修剪", "紫藤枝条尚未修剪",
        ))
        for (probe in Probe.entries) {
            assertTrue(seedProbe(OfflineQaRequest(s.source, "123"), s, probe).isEmpty())
            assertTrue(seedProbe(OfflineQaRequest(s.source, "三十二"), s, probe).isEmpty())
            val scoped = OfflineQaRequest(s.source, "紫藤修剪", speakerId = "a",
                sampleRange = OfflineQaSampleRange(16000, 48000))
            assertEquals(listOf("S00003"), seedProbe(scoped, s, probe))
        }
    }

    private enum class Placement { PRODUCTION, AFTER_NEIGHBORS, BEFORE_NEIGHBORS }
    private data class DevCase(val id: String, val request: OfflineQaRequest,
        val snapshot: OfflineQaSnapshot, val gold: Set<String>)

    private fun broaderDevelopment(): Map<String, List<DevCase>> {
        val benchmark = OfflineQaRetrievalBenchmarkTest()
        val fixed = benchmark.fixtures.filter { it.split == "development" && it.invalid.isEmpty() }.map { f ->
            val s = benchmark.snapshot(f)
            val q = OfflineQaRequest(s.source, f.question,
                speakerId = if (f.category == "speaker") "b" else null,
                sampleRange = if (f.category == "time") OfflineQaSampleRange(16001, 31999) else null)
            val offset = if (f.category == "long") 16 else 0
            DevCase(f.id, q, s, f.gold.map { "S" + (it + offset).toString().padStart(5, '0') }.toSet())
        }
        val r2Source = OfflineQaRetrievalGeneralizationTest()
        val r2 = r2Source.cases.map { c ->
            val s = r2Source.snapshot(c)
            DevCase(c.id, OfflineQaRequest(s.source, c.question), s,
                if (c.answerable) setOf("S00001") else emptySet())
        }
        val r6 = buildList {
            for (c in cases) {
                val distractors = c.distractors + background
                for (position in listOf(0, 8, 16)) {
                    val s = snapshots.snapshot(c.id + "-r6c-" + position,
                        distractors.toMutableList().apply { add(position, c.gold) })
                    add(DevCase(c.id + "-" + position, OfflineQaRequest(s.source, c.question), s,
                        setOf(s.evidence[position].anchor.ref)))
                }
                val s = snapshots.snapshot(c.id + "-r6c-negative", distractors)
                add(DevCase(c.id + "-negative", OfflineQaRequest(s.source, c.question), s, emptySet()))
            }
        }
        assertEquals(119, fixed.size)
        assertEquals(100, r2.size)
        assertEquals(48, r6.size)
        return linkedMapOf("fixed_development" to fixed, "r2_development" to r2, "r6_development" to r6)
    }

    // Stricter backoff-only admission; never reinterpret an unresolved reference,
    // or make a numeral/counter-only expression into a new lexical seed.
    private val numericAndCounter = Regex(
        "[0-9０-９零〇一二两兩三四五六七八九十百千万亿萬億壹贰貳叁參肆伍陆陸柒捌玖拾佰仟点點负負正年月日时時分秒个個项項件台臺次人元块塊吨噸米克度倍%％.,，。:+\\-−/\\s]+"
    )

    private fun eligibleBackoff(request: OfflineQaRequest): Boolean =
        OfflineQaFollowUp.resolve(request.question, emptyList()) == OfflineQaFollowUp.Standalone &&
            !numericAndCounter.matches(OfflineQaLexicalTokenizer.normalize(request.question).trim())

    private fun inScope(request: OfflineQaRequest, evidence: OfflineQaEvidence): Boolean {
        val range = request.sampleRange
        return (request.speakerId == null || request.speakerId == evidence.speakerId) &&
            (range == null || (evidence.anchor.startSampleIndex < range.endExclusive &&
                evidence.anchor.endSampleIndexExclusive > range.start))
    }

    private fun placementRefs(c: DevCase, placement: Placement): List<String> {
        val q = c.request
        val s = c.snapshot
        val base = production.retrieve(q, s).candidates.map { it.anchor.ref }
        if (placement == Placement.PRODUCTION || !eligibleBackoff(q)) return base
        val seeds = seedProbe(q, s, Probe.BASELINE)
        val expanded = seedProbe(q, s, Probe.RARE_HAN)
        val additions = expanded.drop(seeds.size)
        // AFTER preserves all production candidates and ordering. BEFORE gives
        // rare matches priority over the already-selected production neighbors;
        // it deliberately does not expand neighbors around speculative seeds.
        val selected = when (placement) {
            Placement.AFTER_NEIGHBORS -> base + additions.filterNot { it in base }
            Placement.BEFORE_NEIGHBORS -> seeds + additions + base.filterNot { it in expanded }
            Placement.PRODUCTION -> base
        }.take(12)
        assertEquals(c.id, selected.size, selected.distinct().size)
        assertTrue(c.id, selected.all { ref -> s.resolve(ref)?.let { inScope(q, it) } == true })
        if (placement == Placement.AFTER_NEIGHBORS) assertEquals(c.id, base, selected.take(base.size))
        else assertEquals(c.id, seeds, selected.take(seeds.size))
        return selected
    }

    @Test fun compareRareHanPlacementOnBroaderDevelopment() {
        for ((dataset, cases) in broaderDevelopment()) {
            for (placement in Placement.entries) {
                var gold = 0
                var hits = 0
                var packedHits = 0
                var top1 = 0
                var gained = 0
                var lost = 0
                var packedGained = 0
                var packedLost = 0
                var negativeCount = 0
                var negativeEmpty = 0
                var negativeEmptyLost = 0
                var negativeAdded = 0
                var negativeRemoved = 0
                var candidatesAdded = 0
                var candidatesRemoved = 0
                var budgetFailures = 0
                for (c in cases) {
                    val base = placementRefs(c, Placement.PRODUCTION)
                    val selected = placementRefs(c, placement)
                    assertEquals(c.id, selected, placementRefs(c, placement))
                    assertTrue(c.id, selected.size <= 12)
                    val packed = packer.pack(c.snapshot, OfflineQaContext(c.request, c.snapshot, selected))
                    val kept = (packed as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                    val basePacked = packer.pack(c.snapshot, OfflineQaContext(c.request, c.snapshot, base))
                    val baseKept = (basePacked as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                    assertTrue(c.id, selected.containsAll(kept))
                    if (packed == OfflineQaPackingResult.BudgetExceeded) budgetFailures++
                    val added = selected.toSet() - base.toSet()
                    val removed = base.toSet() - selected.toSet()
                    candidatesAdded += added.size
                    candidatesRemoved += removed.size
                    if (c.gold.isEmpty()) {
                        negativeCount++
                        if (selected.isEmpty()) negativeEmpty++
                        if (base.isEmpty() && selected.isNotEmpty()) negativeEmptyLost++
                        negativeAdded += added.size
                        negativeRemoved += removed.size
                    } else {
                        gold += c.gold.size
                        hits += c.gold.count { it in selected }
                        packedHits += c.gold.count { it in kept }
                        if (selected.firstOrNull() in c.gold) top1++
                        gained += c.gold.count { it in selected && it !in base }
                        lost += c.gold.count { it in base && it !in selected }
                        packedGained += c.gold.count { it in kept && it !in baseKept }
                        packedLost += c.gold.count { it in baseKept && it !in kept }
                    }
                }
                assertEquals(0, budgetFailures)
                assertTrue(packedHits <= hits)
                println("QA_R6_PLACEMENT dataset=$dataset placement=$placement cases=" + cases.size +
                    " gold=$gold hits=$hits packed=$packedHits top1=$top1 gained=$gained lost=$lost " +
                    "packedGained=$packedGained packedLost=$packedLost negatives=$negativeCount " +
                    "negativeEmpty=$negativeEmpty negativeEmptyLost=$negativeEmptyLost " +
                    "negativeAdded=$negativeAdded negativeRemoved=$negativeRemoved " +
                    "candidatesAdded=$candidatesAdded candidatesRemoved=$candidatesRemoved budgetFailures=$budgetFailures")
            }
        }
    }

    @Test fun placementBackoffAdmissionAndScope() {
        val s = snapshots.snapshot("r6c-admission", listOf(
            "紫藤枝条需要修剪", "紫藤枝条完成修剪", "紫藤枝条尚未修剪",
            "金额伍拾万元", "费用贰佰元"))
        for (query in listOf("123", "三十二", "伍拾万元", "贰佰元", "那项什么时候完成", "第六项费用")) {
            val c = DevCase("guard", OfflineQaRequest(s.source, query), s, emptySet())
            assertFalse(query, eligibleBackoff(c.request))
            for (p in Placement.entries) assertEquals(query,
                placementRefs(c, Placement.PRODUCTION), placementRefs(c, p))
        }
        val q = OfflineQaRequest(s.source, "紫藤修剪", speakerId = "a",
            sampleRange = OfflineQaSampleRange(16000, 48000))
        val c = DevCase("scope", q, s, setOf("S00003"))
        for (p in Placement.entries) assertEquals(listOf("S00003"), placementRefs(c, p))
    }

    @Test fun productionCandidateMatchesAfterNeighborsOracleOnDevelopment() {
        val candidate = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true))
        for ((dataset, cases) in broaderDevelopment()) {
            var gained = 0
            var lost = 0
            for (c in cases) {
                val base = placementRefs(c, Placement.PRODUCTION)
                val expected = placementRefs(c, Placement.AFTER_NEIGHBORS)
                val actual = candidate.retrieve(c.request, c.snapshot)
                val refs = actual.candidates.map { it.anchor.ref }
                assertEquals(c.id, expected, refs)
                assertEquals(c.id, base, refs.take(base.size))
                assertEquals(c.id, refs, candidate.retrieve(c.request, c.snapshot).candidates.map { it.anchor.ref })
                actual.candidates.forEach { assertEquals(c.id, c.snapshot.resolve(it.anchor.ref), it) }
                val packed = packer.pack(c.snapshot, actual)
                val kept = (packed as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                assertTrue(c.id, refs.containsAll(kept))
                assertTrue(c.id, packed != OfflineQaPackingResult.BudgetExceeded)
                gained += c.gold.count { it in refs && it !in base }
                lost += c.gold.count { it in base && it !in refs }
            }
            assertEquals(0, lost)
            println("QA_R6_PLACEMENT dataset=$dataset placement=IMPLEMENTED_AFTER_NEIGHBORS cases=" +
                cases.size + " exactOrder=true gained=$gained lost=$lost")
        }
    }

    @Test fun candidateUsesOnlySpareCapacityAndStableTieOrder() {
        val s = snapshots.snapshot("r6c-real-candidate", listOf(
            "松柏例行记录", "松柏木材检查", "松木柏树记录", "松枝柏叶清点",
            "无关事项", "松木柏叶维护"))
        val request = OfflineQaRequest(s.source, "松柏")
        for (cap in listOf(1, 2, 4, 12)) {
            val base = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = cap))
                .retrieve(request, s).candidates.map { it.anchor.ref }
            val candidate = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = cap, rareHanBackoff = true))
            val refs = candidate.retrieve(request, s).candidates.map { it.anchor.ref }
            assertEquals(base, refs.take(base.size))
            assertTrue(refs.size <= cap && refs.distinct().size == refs.size)
            assertEquals(refs, candidate.retrieve(request, s).candidates.map { it.anchor.ref })
        }
        // Two separated Han characters match without a contiguous bigram.
        // Numeric-only and unresolved references must not activate the new path.
        val isolated = snapshots.snapshot("r6c-real-backoff", listOf("松木柏树记录"))
        val q = OfflineQaRequest(isolated.source, "松柏")
        assertTrue(production.retrieve(q, isolated).candidates.isEmpty())
        val enabled = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true))
        assertEquals(listOf("S00001"), enabled.retrieve(q, isolated).candidates.map { it.anchor.ref })
        for (query in listOf("123", "三十二", "伍拾万元", "贰佰元", "那项什么时候完成", "第六项费用")) {
            val guarded = OfflineQaRequest(s.source, query)
            assertEquals(query, production.retrieve(guarded, s).candidates, enabled.retrieve(guarded, s).candidates)
        }
        val scope = OfflineQaRequest(s.source, "松柏", speakerId = "a", sampleRange = OfflineQaSampleRange(16000, 48000))
        assertTrue(enabled.retrieve(scope, s).candidates.all { it.anchor.ref == "S00003" })
    }

    // R6D test-only intent-shape reranking. Cues do not establish entailment.
    private enum class Intent { DATE, DURATION, PERSON, CAUSE, UPPER, LOWER }
    private enum class RankProbe(val boost: Int) { BASELINE(0), CUE_BUMP_2(2), CUE_BUMP_4(4) }
    private val intentQueries = linkedMapOf(
        Intent.DATE to Regex("何时|什么时候|哪(?:一)?[天日]|日期|截止|几点"),
        Intent.DURATION to Regex("多久|多长时间|几天|几小时|周期|间隔|频率|几次|多少次"),
        Intent.PERSON to Regex("谁|责任人|负责人|哪位|何人"),
        Intent.CAUSE to Regex("为什么|为何|原因|怎么会"),
        Intent.UPPER to Regex("上限|最高|最大值"),
        Intent.LOWER to Regex("下限|最低|最小值"),
    )
    private val amount = "[0-9零〇一二两三四五六七八九十百千万亿]+(?:[.点][0-9零〇一二三四五六七八九]+)?"
    private val intentEvidence = mapOf(
        Intent.DATE to Regex("(?:周|星期|礼拜)[一二三四五六七日天1-7]|${amount}月(?:$amount[日号])?|$amount[日号]|$amount[点时](?:${amount}分)?"),
        Intent.DURATION to Regex("$amount(?:个)?(?:小时|分钟|秒|天|周|月|年|次)|(?:每隔|每)$amount"),
        Intent.PERSON to Regex("由[^，。；！？\\n]{1,18}(?:负责|承担|统筹|执行|管理|处理|办理|支付)|(?:负责人|责任人)(?:为|是|[:：])[^，。；！？\\n]{1,18}"),
        Intent.CAUSE to Regex("(?:原因|根因)(?:是|为|[:：])[^，。；！？\\n]{2,}|因为[^，。；！？\\n]{2,}|由于[^，。；！？\\n]{2,}|[^，。；！？\\n]{2,}(?:导致|造成)"),
        Intent.UPPER to Regex("(?:上限|最高|最大值|高液位)[^，。；！？\\n]{0,12}$amount"),
        Intent.LOWER to Regex("(?:下限|最低|最小值|低液位)[^，。；！？\\n]{0,12}$amount"),
    )
    private val unknownCue = Regex("待查|待定|待确认|待核实|尚未确定|暂未确定|另行通知|未知|不详|(?:谁|何时|什么时候)[？?]")

    private fun questionIntent(question: String): Intent? {
        val normalized = OfflineQaLexicalTokenizer.normalize(question)
        // Multi-intent queries stay unchanged rather than guessing a priority.
        return intentQueries.filterValues { it.containsMatchIn(normalized) }.keys.singleOrNull()
    }

    // Strip intent words and generic relation/administrative verbs from the
    // query only. A shared "安排" must not boost a different subject's date.
    // Keep separators so deletion cannot manufacture cross-boundary bigrams.
    private val genericCueWords = Regex("安排|计划|时间|日期|负责|责任|原因|根因|完成|进行|处理|情况|具体|有关|相关|明确|确定|预计|是否|如何|什么")

    private fun topicQuery(question: String): OfflineQaLexicalTokenizer.Features {
        var subject = OfflineQaLexicalTokenizer.normalize(question)
        for (pattern in intentQueries.values) subject = pattern.replace(subject, " ")
        subject = genericCueWords.replace(subject, " ")
        return OfflineQaLexicalTokenizer.features(subject, question = true)
    }

    private fun hasIntentCue(query: OfflineQaLexicalTokenizer.Features, intent: Intent, excerpt: String): Boolean {
        val normalized = OfflineQaLexicalTokenizer.normalize(excerpt)
        if (unknownCue.containsMatchIn(normalized) || !intentEvidence.getValue(intent).containsMatchIn(normalized)) return false
        // Do not promote a merely adjacent unrelated excerpt for its number/date/person shape.
        val match = OfflineQaLexicalTokenizer.project(excerpt, query)
        // Directional hints are not sufficient subject identity for promotion.
        return match.bigrams.isNotEmpty() || match.words.isNotEmpty() ||
            match.concepts.isNotEmpty()
    }

    private fun rerank(c: DevCase, refs: List<String>, probe: RankProbe): List<String> {
        if (probe.boost == 0 || refs.size < 2 || !eligibleBackoff(c.request)) return refs
        val intent = questionIntent(c.request.question) ?: return refs
        val query = topicQuery(c.request.question)
        if (query.bigrams.isEmpty() && query.words.isEmpty() && query.concepts.isEmpty()) return refs
        return refs.withIndex().map { (index, ref) ->
            val evidence = checkNotNull(c.snapshot.resolve(ref))
            val bonus = if (hasIntentCue(query, intent, evidence.excerpt)) probe.boost else 0
            Triple(index, ref, index - bonus)
        }.sortedWith(compareBy<Triple<Int, String, Int>> { it.third }.thenBy { it.first })
            .map { it.second }
    }

    @Test fun intentRerankingComparisonOnDevelopmentOnly() {
        val candidate = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true))
        for ((dataset, cases) in broaderDevelopment()) {
            for (probe in RankProbe.entries) {
                var positives = 0
                var top1 = 0
                var top3 = 0
                var top1Gained = 0
                var top1Lost = 0
                var packedGold = 0
                var packedGained = 0
                var packedLost = 0
                var changed = 0
                var negativeChanged = 0
                var budgetFailures = 0
                var rr = 0.0
                for (c in cases) {
                    val base = candidate.retrieve(c.request, c.snapshot).candidates.map { it.anchor.ref }
                    val refs = rerank(c, base, probe)
                    assertEquals(c.id, base.toSet(), refs.toSet())
                    assertEquals(c.id, base.size, refs.size)
                    assertEquals(c.id, refs, rerank(c, base, probe))
                    if (base != refs) changed++
                    val packed = packer.pack(c.snapshot, OfflineQaContext(c.request, c.snapshot, refs))
                    val kept = (packed as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                    val baselinePacked = packer.pack(c.snapshot, OfflineQaContext(c.request, c.snapshot, base))
                    val baselineKept = (baselinePacked as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                    assertTrue(c.id, refs.containsAll(kept))
                    if (packed == OfflineQaPackingResult.BudgetExceeded) budgetFailures++
                    if (c.gold.isEmpty()) {
                        if (base != refs) negativeChanged++
                        continue
                    }
                    positives++
                    val before = base.firstOrNull() in c.gold
                    val after = refs.firstOrNull() in c.gold
                    if (after) top1++
                    if (!before && after) top1Gained++
                    if (before && !after) top1Lost++
                    if (refs.take(3).any { it in c.gold }) top3++
                    val rank = refs.indexOfFirst { it in c.gold }
                    if (rank >= 0) rr += 1.0 / (rank + 1)
                    packedGold += c.gold.count { it in kept }
                    packedGained += c.gold.count { it in kept && it !in baselineKept }
                    packedLost += c.gold.count { it in baselineKept && it !in kept }
                }
                assertEquals(0, budgetFailures)
                val mrr = "%.4f".format(Locale.ROOT, rr / positives)
                println("QA_R6_RANK dataset=$dataset probe=$probe positives=$positives top1=$top1 top3=$top3 " +
                    "mrr=$mrr top1Gained=$top1Gained top1Lost=$top1Lost packedGold=$packedGold " +
                    "packedGained=$packedGained packedLost=$packedLost reordered=$changed " +
                    "negativeReordered=$negativeChanged budgetFailures=$budgetFailures")
            }
        }
    }

    @Test fun intentRerankingDoesNotInventOrPromoteUnrelatedEvidence() {
        val s = snapshots.snapshot("r6d-intent", listOf(
            "苗圃灌溉计划待确认", "苗圃灌溉安排在周三", "仓库搬迁安排在周五"))
        val q = OfflineQaRequest(s.source, "苗圃灌溉什么时候安排")
        val c = DevCase("intent", q, s, setOf("S00002"))
        val refs = listOf("S00001", "S00002", "S00003")
        assertEquals(listOf("S00002", "S00001", "S00003"), rerank(c, refs, RankProbe.CUE_BUMP_2))
        assertEquals(emptyList<String>(), rerank(c, emptyList(), RankProbe.CUE_BUMP_4))
        assertEquals(listOf("S00001", "S00003"), rerank(c, listOf("S00001", "S00003"), RankProbe.CUE_BUMP_4))
        val generic = c.copy(request = OfflineQaRequest(s.source, "什么时候安排"))
        assertEquals(refs, rerank(generic, refs, RankProbe.CUE_BUMP_4))
        val ambiguous = c.copy(request = OfflineQaRequest(s.source, "谁负责苗圃灌溉以及什么时候安排"))
        assertEquals(refs, rerank(ambiguous, refs, RankProbe.CUE_BUMP_4))
        val followUp = c.copy(request = OfflineQaRequest(s.source, "那项什么时候完成"))
        assertEquals(refs, rerank(followUp, refs, RankProbe.CUE_BUMP_4))
    }

    @Test fun dateCueRecognizesChineseMonthAndMinuteExpressions() {
        val date = intentEvidence.getValue(Intent.DATE)
        assertTrue(date.containsMatchIn("展览开放时间为五月十二日"))
        assertTrue(date.containsMatchIn("展览开放时间为9时30分"))
        assertTrue(date.containsMatchIn("展览开放时间为周三"))
        assertFalse(date.containsMatchIn("展览开放时间尚未确定"))
        val topic = topicQuery("展览什么时候安排")
        assertTrue(hasIntentCue(topic, Intent.DATE, "展览安排在五月十二日"))
        assertFalse(hasIntentCue(topic, Intent.DATE, "停车场安排在五月十二日"))
        assertFalse(hasIntentCue(topic, Intent.DATE, "展览安排在五月十二日，日期待确认"))
    }

    @Test fun implementedIntentRerankerMatchesProbeOnDevelopment() {
        val baseline = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true))
        val enabled = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true, intentReranking = true))
        for ((dataset, cases) in broaderDevelopment()) {
            var reordered = 0
            var top1Gained = 0
            var top1Lost = 0
            var packedLost = 0
            for (c in cases) {
                val base = baseline.retrieve(c.request, c.snapshot)
                val expected = rerank(c, base.candidates.map { it.anchor.ref }, RankProbe.CUE_BUMP_4)
                val result = enabled.retrieve(c.request, c.snapshot)
                val refs = result.candidates.map { it.anchor.ref }
                assertEquals(c.id, expected, refs)
                assertEquals(c.id, base.allowedRefs, result.allowedRefs)
                assertEquals(c.id, refs, enabled.retrieve(c.request, c.snapshot).candidates.map { it.anchor.ref })
                result.candidates.forEach { assertEquals(c.id, c.snapshot.resolve(it.anchor.ref), it) }
                if (base.candidates != result.candidates) reordered++
                if (base.candidates.firstOrNull()?.anchor?.ref !in c.gold && refs.firstOrNull() in c.gold) top1Gained++
                if (base.candidates.firstOrNull()?.anchor?.ref in c.gold && refs.firstOrNull() !in c.gold) top1Lost++
                val before = packer.pack(c.snapshot, base)
                val after = packer.pack(c.snapshot, result)
                assertTrue(c.id, after != OfflineQaPackingResult.BudgetExceeded)
                val beforeRefs = (before as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                val afterRefs = (after as? OfflineQaPackingResult.Ready)?.context?.allowedRefs.orEmpty()
                packedLost += c.gold.count { it in beforeRefs && it !in afterRefs }
            }
            assertEquals(0, top1Lost)
            assertEquals(0, packedLost)
            println("QA_R6_RANK dataset=$dataset probe=IMPLEMENTED_CUE_BUMP_4 cases=" + cases.size +
                " exactOrder=true reordered=$reordered top1Gained=$top1Gained top1Lost=$top1Lost packedLost=$packedLost")
        }
    }

    @Test fun intentCandidatePreservesResolvedHistoryScopeAndDefault() {
        val helper = OfflineQaRetrievalTest()
        val s = helper.snapshot("苗圃灌溉计划待确认", "苗圃灌溉安排在周三",
            "苗圃灌溉安排在周四", "仓库搬迁安排在周五")
        val h = helper.history(s, OfflineQaClaim("苗圃灌溉", listOf("S00001")))
        val baseline = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true))
        val enabled = OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true, intentReranking = true))
        for (query in listOf("那项什么时候完成", "第一项什么时候安排", "第五项什么时候安排")) {
            val q = OfflineQaRequest(s.source, query)
            assertEquals(query, baseline.retrieve(q, s, h).candidates, enabled.retrieve(q, s, h).candidates)
            assertEquals(query, baseline.retrieve(q, s).candidates, enabled.retrieve(q, s).candidates)
        }
        val scoped = OfflineQaRequest(s.source, "苗圃灌溉什么时候安排", speakerId = "a",
            sampleRange = OfflineQaSampleRange(0, 300))
        assertEquals(setOf("S00001", "S00003"), enabled.retrieve(scoped, s).allowedRefs)
        assertEquals("S00003", enabled.retrieve(scoped, s).candidates.first().anchor.ref)
        val q = OfflineQaRequest(s.source, "苗圃灌溉什么时候安排")
        assertEquals(OfflineQaRetrieval().retrieve(q, s).candidates,
            OfflineQaRetrieval(OfflineQaRetrievalConfig(intentReranking = false)).retrieve(q, s).candidates)
    }
}
