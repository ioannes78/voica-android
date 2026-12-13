package io.github.ioannes78.voica.ai

import org.junit.Assert.*
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.Locale

/** Frozen pre-R5D implementation used only as a ranking/lineage oracle in tests. */
private class ReferenceOfflineQaRetrieval(
    private val config: OfflineQaRetrievalConfig = OfflineQaRetrievalConfig(),
) {
    fun retrieve(
        request: OfflineQaRequest,
        snapshot: OfflineQaSnapshot,
        history: List<OfflineQaHistoryTurn> = emptyList(),
    ): OfflineQaContext {
        require(request.source == snapshot.source)
        require(history.all { it.result.context.request.source == snapshot.source })
        val followUp = OfflineQaFollowUp.resolve(request.question, history)
        if (followUp is OfflineQaFollowUp.Unresolved) return OfflineQaContext(request, snapshot, emptyList())
        val query = OfflineQaLexicalTokenizer.features(request.question, question = true)
        val hint = (followUp as? OfflineQaFollowUp.Resolved)?.let {
            OfflineQaLexicalTokenizer.features(it.claim.text, question = true)
        }
        val anchors = (followUp as? OfflineQaFollowUp.Resolved)?.claim?.evidenceIds.orEmpty().toSet()
        val eligible = snapshot.evidence.mapIndexedNotNull { index, evidence ->
            if (inScope(request, evidence)) IndexedEvidence(index, evidence) else null
        }
        val documents = eligible.map { OfflineQaLexicalTokenizer.features(it.evidence.excerpt) }
        val directWeights = QueryRarity.from(query, documents)
        val contextualWeights = hint?.let { QueryRarity.from(it, documents) }
        val seeds = eligible.mapIndexedNotNull { index, entry ->
            val document = documents[index]
            val direct = score(query, document, directWeights)
            val contextual = hint?.let { score(it, document, checkNotNull(contextualWeights)) } ?: 0
            val anchored = entry.evidence.anchor.ref in anchors
            val relevance = if (hint == null) direct else if (anchored || contextual > 0) {
                direct + contextual * 2 + if (anchored) 12 else 0
            } else 0
            if (relevance > 0) Scored(entry, relevance) else null
        }.sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.entry.index })
        val selected = linkedSetOf<String>()
        seeds.take(config.topK).forEach { selected.add(it.entry.evidence.anchor.ref) }
        if (config.neighborRadius > 0 && selected.size < config.topK) {
            val byIndex = eligible.associateBy { it.index }
            for (seed in seeds) {
                if (selected.size >= config.topK) break
                for (offset in listOf(-1, 1)) {
                    if (selected.size >= config.topK) break
                    val neighbor = byIndex[seed.entry.index + offset] ?: continue
                    selected.add(neighbor.evidence.anchor.ref)
                }
            }
        }
        return OfflineQaContext(request, snapshot, selected.toList())
    }

    private fun inScope(request: OfflineQaRequest, evidence: OfflineQaEvidence): Boolean {
        if (request.speakerId != null && request.speakerId != evidence.speakerId) return false
        val range = request.sampleRange ?: return true
        return evidence.anchor.startSampleIndex < range.endExclusive &&
            evidence.anchor.endSampleIndexExclusive > range.start
    }

    private fun score(
        query: OfflineQaLexicalTokenizer.Features,
        document: OfflineQaLexicalTokenizer.Features,
        rarity: QueryRarity,
    ): Int {
        val phrases = query.phrases.count { it in document.text }
        val bigrams = query.bigrams.count { it in document.bigrams }
        val words = query.words.count { it in document.words }
        val numbers = query.numbers.count { it in document.numbers }
        val concepts = query.concepts.count { it in document.concepts }
        val related = query.topicHints.count { it in document.topicHints }
        if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0 && related == 0) return 0
        if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0) return 1
        return 8 * phrases + 2 * bigrams + 4 * words + 6 * numbers + 2 * concepts +
            rarity.bonus(document)
    }

    private class QueryRarity(
        private val bigrams: Map<String, Int>,
        private val words: Map<String, Int>,
        private val concepts: Map<Int, Int>,
    ) {
        fun bonus(document: OfflineQaLexicalTokenizer.Features): Int =
            document.bigrams.sumOf { bigrams[it] ?: 0 } +
                document.words.sumOf { words[it] ?: 0 } +
                document.concepts.sumOf { concepts[it] ?: 0 }

        companion object {
            fun from(
                query: OfflineQaLexicalTokenizer.Features,
                documents: List<OfflineQaLexicalTokenizer.Features>,
            ): QueryRarity {
                fun <T> weights(terms: Set<T>, extract: (OfflineQaLexicalTokenizer.Features) -> Set<T>): Map<T, Int> {
                    val counts = mutableMapOf<T, Int>()
                    for (document in documents) {
                        for (term in extract(document)) {
                            if (term in terms) counts[term] = (counts[term] ?: 0) + 1
                        }
                    }
                    val total = documents.size.toLong()
                    return counts.mapValues { (_, count) ->
                        val df = count.toLong()
                        when {
                            df * 4 <= total -> 2
                            df * 2 <= total -> 1
                            else -> 0
                        }
                    }
                }
                return QueryRarity(
                    weights(query.bigrams) { it.bigrams },
                    weights(query.words) { it.words },
                    weights(query.concepts) { it.concepts },
                )
            }
        }
    }

    private data class IndexedEvidence(val index: Int, val evidence: OfflineQaEvidence)
    private data class Scored(val entry: IndexedEvidence, val score: Int)
}

class OfflineQaRetrievalResourceOptimizationTest {
    private val configs = listOf(1, 3, 12).flatMap { top ->
        listOf(0, 1).map { radius -> OfflineQaRetrievalConfig(topK = top, neighborRadius = radius) }
    }

    private fun assertParity(
        request: OfflineQaRequest,
        snapshot: OfflineQaSnapshot,
        history: List<OfflineQaHistoryTurn> = emptyList(),
    ) {
        for (config in configs) {
            val expected = ReferenceOfflineQaRetrieval(config).retrieve(request, snapshot, history)
                .candidates.map { it.anchor.ref }
            val actual = OfflineQaRetrieval(config).retrieve(request, snapshot, history)
                .candidates.map { it.anchor.ref }
            assertEquals("config=$config question=${request.question}", expected, actual)
        }
    }

    @Test fun exactParityAcrossDevelopmentCorporaAndScope() {
        val benchmark = OfflineQaRetrievalBenchmarkTest()
        val fixtures = benchmark.fixtures.filter { it.split == "development" && it.invalid.isEmpty() }
        assertEquals(119, fixtures.size)
        fixtures.forEach { f ->
            val snapshot = benchmark.snapshot(f)
            val request = OfflineQaRequest(snapshot.source, f.question,
                speakerId = if (f.category == "speaker") "b" else null,
                sampleRange = if (f.category == "time") OfflineQaSampleRange(16001, 31999) else null)
            assertParity(request, snapshot)
        }

        val independent = OfflineQaRetrievalGeneralizationTest()
        assertEquals(100, independent.cases.size)
        independent.cases.forEach { c ->
            val snapshot = independent.snapshot(c)
            assertParity(OfflineQaRequest(snapshot.source, c.question), snapshot)
        }
    }

    @Test fun exactParityAcrossRankingCompetitionAndFollowUpHistory() {
        val ranking = OfflineQaRankingCompetitionTest()
        ranking.cases.forEach { c ->
            val distractors = List(18) { i -> c.distractors[i % c.distractors.size] + "。记录编号" + (i + 1) }
            for (position in listOf(0, 9, 18)) {
                val texts = distractors.toMutableList().apply { add(position, c.gold) }
                val snapshot = ranking.snapshot(c.id + "-" + position, texts)
                assertParity(OfflineQaRequest(snapshot.source, c.question), snapshot)
            }
        }

        val retrievalTests = OfflineQaRetrievalTest()
        val snapshot = retrievalTests.snapshot(
            "设备采购由李明负责", "提交项目预算由张华负责",
            "生产线验收由王工负责", "项目预算审批由财务负责",
        )
        val history = retrievalTests.history(snapshot,
            OfflineQaClaim("设备采购", listOf("S00001")),
            OfflineQaClaim("提交项目预算", listOf("S00002")))
        assertParity(OfflineQaRequest(snapshot.source, "第二项由谁负责？"), snapshot, history)
        assertParity(OfflineQaRequest(snapshot.source, "设备采购"), snapshot, history)
        assertParity(OfflineQaRequest(snapshot.source, "多少钱？", speakerId = "b"), snapshot, history)
        assertParity(OfflineQaRequest(snapshot.source, "多少钱？",
            sampleRange = OfflineQaSampleRange(100, 200)), snapshot, history)
    }

    private data class Measurement(val medianMs: Double, val medianAllocatedBytes: Long?)
    private val allocationBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean

    private fun allocatedBytes(): Long? {
        val bean = allocationBean ?: return null
        if (!bean.isThreadAllocatedMemorySupported) return null
        if (!bean.isThreadAllocatedMemoryEnabled) {
            runCatching { bean.setThreadAllocatedMemoryEnabled(true) }
        }
        if (!bean.isThreadAllocatedMemoryEnabled) return null
        return bean.getThreadAllocatedBytes(Thread.currentThread().id).takeIf { it >= 0L }
    }

    private fun measure(block: () -> Unit): Measurement {
        repeat(2) { block() }
        val times = mutableListOf<Long>()
        val allocations = mutableListOf<Long>()
        repeat(5) {
            val beforeAllocated = allocatedBytes()
            val start = System.nanoTime()
            block()
            times += System.nanoTime() - start
            val afterAllocated = allocatedBytes()
            if (beforeAllocated != null && afterAllocated != null) {
                allocations += afterAllocated - beforeAllocated
            }
        }
        return Measurement(
            medianMs = times.sorted()[times.size / 2] / 1_000_000.0,
            medianAllocatedBytes = allocations.takeIf { it.isNotEmpty() }?.sorted()?.get(allocations.size / 2),
        )
    }

    @Test fun longRecordingParityAndAllocationDiagnostics() {
        val scale = OfflineQaLongRecordingScaleTest()
        val question = "冷却循环泵出口压力"
        for (size in listOf(100, 500, 1000, 5000, 10000)) {
            val snapshot = scale.snapshot(size)
            val request = OfflineQaRequest(snapshot.source, question)
            val reference = ReferenceOfflineQaRetrieval()
            val optimized = OfflineQaRetrieval()
            val expected = reference.retrieve(request, snapshot).candidates.map { it.anchor.ref }
            val actual = optimized.retrieve(request, snapshot).candidates.map { it.anchor.ref }
            assertEquals("size=$size", expected, actual)
            var sink: List<String> = emptyList()
            val before = measure {
                sink = reference.retrieve(request, snapshot).candidates.map { it.anchor.ref }
            }
            val after = measure {
                sink = optimized.retrieve(request, snapshot).candidates.map { it.anchor.ref }
            }
            assertEquals("size=$size", expected, sink)
            fun bytes(value: Long?) = value?.toString() ?: "NA"
            println(
                "QA_R5D_SCALE units=$size samples=5 exactOrder=true " +
                    "referenceMedianMs=${"%.3f".format(Locale.ROOT, before.medianMs)} " +
                    "optimizedMedianMs=${"%.3f".format(Locale.ROOT, after.medianMs)} " +
                    "referenceAllocatedMedianBytes=${bytes(before.medianAllocatedBytes)} " +
                    "optimizedAllocatedMedianBytes=${bytes(after.medianAllocatedBytes)}",
            )
        }
    }

    @Test fun optionalCandidateResourceDiagnostics() {
        val helper = OfflineQaRankingCompetitionTest()
        val packer = OfflineQaContextPacker()
        val modes = linkedMapOf(
            "baseline" to OfflineQaRetrieval(),
            "rare_han" to OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true)),
            "both" to OfflineQaRetrieval(OfflineQaRetrievalConfig(rareHanBackoff = true, intentReranking = true)),
        )
        for (size in listOf(100, 1000, 10000)) {
            for (scenario in listOf("spare", "saturated")) {
                val texts = List(size) { i ->
                    when {
                        i == 0 -> "苗圃灌溉计划待确认"
                        i == 2 -> "苗圃灌溉安排在周三"
                        i == size - 1 -> "苗木圃地灌水溉渠记录"
                        scenario == "saturated" -> "苗圃灌溉记录编号" + i
                        else -> "办公区域桌椅清点记录编号" + i
                    }
                }
                val snapshot = helper.snapshot("r6e-$scenario-$size", texts)
                val q = OfflineQaRequest(snapshot.source, "苗圃灌溉什么时候")
                val original = modes.getValue("baseline").retrieve(q, snapshot)
                val rare = modes.getValue("rare_han").retrieve(q, snapshot)
                val both = modes.getValue("both").retrieve(q, snapshot)
                val baseRefs = original.candidates.map { it.anchor.ref }
                val rareRefs = rare.candidates.map { it.anchor.ref }
                assertEquals(baseRefs, rareRefs.take(baseRefs.size))
                assertEquals(rare.allowedRefs, both.allowedRefs)
                if (scenario == "spare") {
                    val added = snapshot.evidence.last().anchor.ref
                    assertTrue(added !in original.allowedRefs)
                    assertTrue(added in rare.allowedRefs)
                } else assertEquals(12, baseRefs.size)
                for ((mode, retrieval) in modes) {
                    val expected = retrieval.retrieve(q, snapshot).candidates.map { it.anchor.ref }
                    var sink: List<String> = emptyList()
                    val measured = measure { sink = retrieval.retrieve(q, snapshot).candidates.map { it.anchor.ref } }
                    assertEquals(expected, sink)
                    assertTrue(expected.size <= 12)
                    val result = retrieval.retrieve(q, snapshot)
                    val packed = packer.pack(snapshot, result)
                    assertTrue(packed is OfflineQaPackingResult.Ready)
                    val ready = packed as OfflineQaPackingResult.Ready
                    assertTrue(result.allowedRefs.containsAll(ready.context.allowedRefs))
                    println("QA_R6_SCALE units=$size scenario=$scenario mode=$mode samples=5 " +
                        "medianMs=" + "%.3f".format(Locale.ROOT, measured.medianMs) +
                        " allocatedMedianBytes=" + (measured.medianAllocatedBytes?.toString() ?: "NA") +
                        " candidates=" + expected.size + " packed=" + ready.context.allowedRefs.size)
                }
            }
        }
        // Host JVM diagnostics only, not a physical-device timing or peak memory gate.
    }
}
