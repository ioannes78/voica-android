package io.github.ioannes78.voica.ai

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ln

/**
 * R5C test-only algorithm comparison. Uses development fixtures only.
 * R2 is a de-overlapped synthetic development stress set, not external/blind validation.
 * BM25 variants operate on binary tokenizer features; no production behavior changes.
 */
class OfflineQaAlgorithmComparisonTest {
    private enum class Algorithm { PRODUCTION, BM25_BINARY, HYBRID_BINARY }
    private data class EvaluationCase(
        val id: String,
        val category: String,
        val request: OfflineQaRequest,
        val snapshot: OfflineQaSnapshot,
        val gold: Set<String>,
    )
    private data class Indexed(val index: Int, val evidence: OfflineQaEvidence)
    private data class Ranked(val item: Indexed, val score: Double)
    private data class Observation(
        val id: String,
        val category: String,
        val gold: Set<String>,
        val refs: List<String>,
        val packed: Set<String>,
        val budgetFailure: Boolean,
    )

    private val topK = 12
    private val k1 = 1.2
    private val b = 0.75
    private val packer = OfflineQaContextPacker()

    private fun benchmarkDevelopment(): List<EvaluationCase> {
        val source = OfflineQaRetrievalBenchmarkTest()
        return source.fixtures.filter { it.split == "development" && it.invalid.isEmpty() }.map { f ->
            val snapshot = source.snapshot(f)
            val request = OfflineQaRequest(
                source = snapshot.source,
                question = f.question,
                speakerId = if (f.category == "speaker") "b" else null,
                sampleRange = if (f.category == "time") OfflineQaSampleRange(16001, 31999) else null,
            )
            val offset = if (f.category == "long") 16 else 0
            EvaluationCase(f.id, f.category, request, snapshot,
                f.gold.map { "S" + (it + offset).toString().padStart(5, '0') }.toSet())
        }
    }

    private fun r2Development(): List<EvaluationCase> {
        val source = OfflineQaRetrievalGeneralizationTest()
        return source.cases.map { c ->
            val snapshot = source.snapshot(c)
            EvaluationCase(c.id, c.category, OfflineQaRequest(snapshot.source, c.question),
                snapshot, if (c.answerable) setOf("S00001") else emptySet())
        }
    }

    private fun termWeights(
        features: OfflineQaLexicalTokenizer.Features,
        includeHints: Boolean,
    ): Map<String, Double> = buildMap {
        features.phrases.forEach { put("p:$it", 2.0) }
        features.bigrams.forEach { put("b:$it", 1.0) }
        features.words.forEach { put("w:$it", 1.5) }
        if (includeHints) {
            features.concepts.forEach { put("c:$it", 1.25) }
            features.topicHints.forEach { put("t:$it", 0.75) }
        }
    }

    private fun bm25(
        query: Map<String, Double>,
        document: Map<String, Double>,
        documentFrequency: Map<String, Int>,
        documentCount: Int,
        averageLength: Double,
    ): Double {
        val length = document.values.sum()
        var score = 0.0
        for ((term, queryWeight) in query) {
            val tf = document[term] ?: continue
            val df = documentFrequency[term] ?: continue
            val idf = ln(1.0 + (documentCount - df + 0.5) / (df + 0.5))
            val denominator = tf + k1 * (1.0 - b + b * length / averageLength)
            score += queryWeight * idf * tf * (k1 + 1.0) / denominator
        }
        return score
    }

    private fun alternativeRanking(
        request: OfflineQaRequest,
        snapshot: OfflineQaSnapshot,
        algorithm: Algorithm,
    ): List<String> {
        val includeHints = algorithm == Algorithm.HYBRID_BINARY
        val eligible = snapshot.evidence.mapIndexedNotNull { index, evidence ->
            val range = request.sampleRange
            val inRange = range == null ||
                (evidence.anchor.startSampleIndex < range.endExclusive &&
                    evidence.anchor.endSampleIndexExclusive > range.start)
            if ((request.speakerId == null || request.speakerId == evidence.speakerId) && inRange) {
                Indexed(index, evidence)
            } else null
        }
        if (eligible.isEmpty()) return emptyList()

        val queryFeatures = OfflineQaLexicalTokenizer.features(request.question, question = true)
        val queryTerms = termWeights(queryFeatures, includeHints)
        if (queryTerms.isEmpty()) return emptyList()
        val documentFeatures = eligible.map { OfflineQaLexicalTokenizer.features(it.evidence.excerpt) }
        val documentTerms = documentFeatures.map { termWeights(it, includeHints) }
        val documentFrequency = mutableMapOf<String, Int>()
        documentTerms.forEach { terms ->
            terms.keys.forEach { term -> documentFrequency[term] = (documentFrequency[term] ?: 0) + 1 }
        }
        val averageLength = (documentTerms.sumOf { terms -> terms.values.sum() } /
            documentTerms.size.toDouble()).coerceAtLeast(1.0)
        val ranked = eligible.mapIndexedNotNull { index, item ->
            val lexicalScore = bm25(queryTerms, documentTerms[index], documentFrequency,
                eligible.size, averageLength)
            // Numeric overlap may refine a lexical/hybrid hit but can never seed by itself.
            val numericBoost = if (algorithm == Algorithm.HYBRID_BINARY && lexicalScore > 0.0) {
                2.0 * queryFeatures.numbers.intersect(documentFeatures[index].numbers).size
            } else 0.0
            val score = lexicalScore + numericBoost
            if (score > 0.0) Ranked(item, score) else null
        }.sortedWith(compareByDescending<Ranked> { it.score }.thenBy { it.item.index })

        val selected = linkedSetOf<String>()
        ranked.take(topK).forEach { selected.add(it.item.evidence.anchor.ref) }
        if (selected.size < topK) {
            val byIndex = eligible.associateBy { it.index }
            for (seed in ranked) {
                if (selected.size >= topK) break
                for (offset in listOf(-1, 1)) {
                    if (selected.size >= topK) break
                    val neighbor = byIndex[seed.item.index + offset] ?: continue
                    selected.add(neighbor.evidence.anchor.ref)
                }
            }
        }
        return selected.toList()
    }

    private fun refs(
        algorithm: Algorithm,
        request: OfflineQaRequest,
        snapshot: OfflineQaSnapshot,
    ): List<String> = when (algorithm) {
        Algorithm.PRODUCTION -> OfflineQaRetrieval().retrieve(request, snapshot).candidates.map { it.anchor.ref }
        Algorithm.BM25_BINARY, Algorithm.HYBRID_BINARY -> alternativeRanking(request, snapshot, algorithm)
    }

    private fun evaluate(
        data: List<EvaluationCase>,
        algorithm: Algorithm,
    ): List<Observation> = data.map { c ->
        val selected = refs(algorithm, c.request, c.snapshot)
        assertTrue(c.id, selected.size <= topK)
        assertEquals(c.id, selected.size, selected.distinct().size)
        val context = OfflineQaContext(c.request, c.snapshot, selected)
        context.candidates.forEach { evidence ->
            assertEquals(c.id, c.snapshot.resolve(evidence.anchor.ref), evidence)
            assertEquals(c.id, c.snapshot.source, evidence.source)
        }
        val packed = packer.pack(c.snapshot, context)
        val packedRefs = when (packed) {
            is OfflineQaPackingResult.Ready -> {
                assertTrue(c.id, selected.containsAll(packed.context.allowedRefs))
                assertTrue(c.id, packed.estimatedInputTokens <= OfflineQaPromptContract.MAX_ESTIMATED_INPUT)
                packed.context.allowedRefs
            }
            OfflineQaPackingResult.NoCandidates -> emptySet()
            OfflineQaPackingResult.BudgetExceeded -> emptySet()
        }
        val repeated = refs(algorithm, c.request, c.snapshot)
        assertEquals(c.id, selected, repeated)
        Observation(c.id, c.category, c.gold, selected, packedRefs,
            packed == OfflineQaPackingResult.BudgetExceeded)
    }

    private fun report(dataset: String, algorithm: Algorithm, rows: List<Observation>) {
        val positive = rows.filter { it.gold.isNotEmpty() }
        val negative = rows.filter { it.gold.isEmpty() }
        val gold = positive.sumOf { it.gold.size }
        val hits = positive.sumOf { it.gold.intersect(it.refs.toSet()).size }
        val packedHits = positive.sumOf { it.gold.intersect(it.packed).size }
        val retrievedGold = positive.sumOf { it.gold.intersect(it.refs.toSet()).size }
        val candidates = rows.sumOf { it.refs.size }
        val macro = positive.map { row ->
            row.gold.intersect(row.refs.toSet()).size.toDouble() / row.gold.size
        }.average().takeIf { positive.isNotEmpty() } ?: 0.0
        val mrr = positive.map { row ->
            val rank = row.refs.indexOfFirst { it in row.gold }
            if (rank < 0) 0.0 else 1.0 / (rank + 1)
        }.average().takeIf { positive.isNotEmpty() } ?: 0.0
        fun ratio(n: Int, d: Int) = if (d == 0) "NA" else
            "%.4f".format(java.util.Locale.ROOT, n.toDouble() / d)
        println(
            "QA_R5C dataset=${dataset} algorithm=${algorithm} cases=${rows.size} positives=${positive.size} " +
                "gold=${gold} hits=${hits} micro=${ratio(hits, gold)} macro=${"%.4f".format(java.util.Locale.ROOT, macro)} " +
                "allGold=${ratio(positive.count { it.refs.containsAll(it.gold) }, positive.size)} " +
                "top1=${ratio(positive.count { row -> row.refs.firstOrNull()?.let { it in row.gold } == true }, positive.size)} " +
                "mrr=${"%.4f".format(java.util.Locale.ROOT, mrr)} " +
                "candidatePrecision=${ratio(hits, candidates)} " +
                "emptyNegative=${ratio(negative.count { it.refs.isEmpty() }, negative.size)} " +
                "packing=${ratio(packedHits, gold)} preservation=${ratio(packedHits, retrievedGold)} " +
                "budgetFailures=${rows.count { it.budgetFailure }}",
        )
        rows.groupBy { it.category }.toSortedMap().forEach { (category, group) ->
            val positivesInGroup = group.filter { it.gold.isNotEmpty() }
            val negativesInGroup = group.filter { it.gold.isEmpty() }
            val groupGold = positivesInGroup.sumOf { it.gold.size }
            val groupHits = positivesInGroup.sumOf { it.gold.intersect(it.refs.toSet()).size }
            val empty = negativesInGroup.count { it.refs.isEmpty() }
            println(
                "QA_R5C_CATEGORY dataset=${dataset} algorithm=${algorithm} category=${category} " +
                    "cases=${group.size} positives=${positivesInGroup.size} " +
                    "micro=${ratio(groupHits, groupGold)} negativeEmpty=${ratio(empty, negativesInGroup.size)}",
            )
        }
    }

    @Test fun compareProductionBm25AndHybridOnDevelopmentOnly() {
        val benchmark = benchmarkDevelopment()
        val r2 = r2Development()
        assertEquals(119, benchmark.size)
        assertEquals(100, r2.size)
        assertEquals(50, r2.count { it.gold.isNotEmpty() })
        assertEquals(50, r2.count { it.gold.isEmpty() })

        for (algorithm in Algorithm.values()) {
            val benchmarkRows = evaluate(benchmark, algorithm)
            val r2Rows = evaluate(r2, algorithm)
            report("fixed_development", algorithm, benchmarkRows)
            report("r2_development", algorithm, r2Rows)
        }
    }

    @Test fun bm25VariantsNeverSeedFromNumbersAloneAndRespectScope() {
        val numeric = OfflineQaSnapshot.from(StructuredTranscriptInput(
            recordingId = "r5c-numeric", transcriptionId = "tx-r5c-numeric",
            inputContentDigest = "e".repeat(64), transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "asset-r5c-numeric", canonicalSha256 = "f".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = 32000L, languageConfig = "zh", alignmentId = null,
            units = listOf("预算50万元", "设备正常").mapIndexed { index, text ->
                StructuredTranscriptUnit(EvidenceSourceRef("S" + (index + 1).toString().padStart(5, '0'),
                    TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT, "segment-$index",
                    if (index == 0) "speaker-a" else "speaker-b", null, null, false, false,
                    index * 16000L, (index + 1) * 16000L), text, "zh")
            },
        ))
        for (algorithm in Algorithm.values()) {
            assertTrue("numeric-only: $algorithm",
                refs(algorithm, OfflineQaRequest(numeric.source, "50"), numeric).isEmpty())
            assertEquals("speaker scope: $algorithm", listOf("S00001"),
                refs(algorithm, OfflineQaRequest(numeric.source, "预算", speakerId = "speaker-a"), numeric))
        }
    }
}
