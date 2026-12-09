package io.github.ioannes78.voica.ai

data class OfflineQaRetrievalConfig(
    val topK: Int = 12,
    val neighborRadius: Int = 1,
) {
    init {
        require(topK in 1..12)
        require(neighborRadius in 0..1)
    }
}

/**
 * Deterministic, scoped lexical retrieval. Positive lexical matches are seeds,
 * not proof that a question is answerable. Neighbors provide context only.
 * No source text is truncated here; P3 owns the prompt budget.
 *
 * R5D keeps only query-projected features per eligible evidence unit and retains
 * a bounded top-K seed list. Ranking scores and tie ordering are unchanged.
 */
class OfflineQaRetrieval(private val config: OfflineQaRetrievalConfig = OfflineQaRetrievalConfig()) {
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

        val projected = ArrayList<ProjectedEvidence>(snapshot.evidence.size)
        val directRarityBuilder = QueryRarityBuilder()
        val contextualRarityBuilder = if (hint == null) null else QueryRarityBuilder()

        // Tokenize each in-scope excerpt once, then retain only features that can
        // affect this query's score. Full per-document vocabularies are discarded.
        snapshot.evidence.forEachIndexed { index, evidence ->
            if (!inScope(request, evidence)) return@forEachIndexed
            val document = OfflineQaLexicalTokenizer.features(evidence.excerpt)
            val direct = project(query, document)
            directRarityBuilder.add(direct)
            val contextual = hint?.let { project(it, document) }
            if (contextual != null) contextualRarityBuilder?.add(contextual)
            projected.add(ProjectedEvidence(index, evidence, direct, contextual))
        }
        if (projected.isEmpty()) return OfflineQaContext(request, snapshot, emptyList())

        val directWeights = directRarityBuilder.build(projected.size)
        val contextualWeights = contextualRarityBuilder?.build(projected.size)
        val topSeeds = ArrayList<Scored>(config.topK)

        // Bounded insertion preserves the exact score-descending / index-ascending
        // order of the previous full sort while retaining at most topK seed objects.
        for (entry in projected) {
            val direct = score(entry.direct, directWeights)
            val contextual = entry.contextual?.let { score(it, checkNotNull(contextualWeights)) } ?: 0
            val anchored = entry.evidence.anchor.ref in anchors
            // In a referential question, generic words such as "负责" alone are not enough.
            val relevance = if (hint == null) direct else if (anchored || contextual > 0) {
                direct + contextual * 2 + if (anchored) 12 else 0
            } else 0
            if (relevance > 0) insertTopK(topSeeds, Scored(entry, relevance))
        }

        val selected = linkedSetOf<String>()
        // Keep all higher-ranked direct hits ahead of contextual neighbors.
        topSeeds.forEach { selected.add(it.entry.evidence.anchor.ref) }
        if (config.neighborRadius > 0 && selected.size < config.topK) {
            // Resolve adjacent evidence directly from the immutable snapshot; avoid
            // constructing a second eligible-index map for the entire recording.
            for (seed in topSeeds) {
                if (selected.size >= config.topK) break
                for (offset in listOf(-1, 1)) {
                    if (selected.size >= config.topK) break
                    val neighbor = snapshot.evidence.getOrNull(seed.entry.index + offset) ?: continue
                    if (inScope(request, neighbor)) selected.add(neighbor.anchor.ref)
                }
            }
        }
        return OfflineQaContext(request, snapshot, selected.toList())
    }

    private fun project(
        query: OfflineQaLexicalTokenizer.Features,
        document: OfflineQaLexicalTokenizer.Features,
    ): QueryProjection = QueryProjection(
        phrases = query.phrases.count { it in document.text },
        bigrams = query.bigrams.filterTo(LinkedHashSet()) { it in document.bigrams },
        words = query.words.filterTo(LinkedHashSet()) { it in document.words },
        numbers = query.numbers.count { it in document.numbers },
        concepts = query.concepts.filterTo(LinkedHashSet()) { it in document.concepts },
        topicHints = query.topicHints.filterTo(LinkedHashSet()) { it in document.topicHints },
    )

    private fun score(query: QueryProjection, rarity: QueryRarity): Int {
        val phrases = query.phrases
        val bigrams = query.bigrams.size
        val words = query.words.size
        val numbers = query.numbers
        val concepts = query.concepts.size
        val related = query.topicHints.size
        if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0 && related == 0) return 0
        if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0) return 1
        return 8 * phrases + 2 * bigrams + 4 * words + 6 * numbers + 2 * concepts +
            rarity.bonus(query)
    }

    private fun insertTopK(seeds: MutableList<Scored>, candidate: Scored) {
        var insertion = 0
        while (insertion < seeds.size && compare(seeds[insertion], candidate) <= 0) insertion++
        if (insertion >= config.topK) return
        seeds.add(insertion, candidate)
        if (seeds.size > config.topK) seeds.removeAt(config.topK)
    }

    /** Negative means left is already ordered before right. */
    private fun compare(left: Scored, right: Scored): Int {
        val byScore = right.score.compareTo(left.score)
        return if (byScore != 0) byScore else left.entry.index.compareTo(right.entry.index)
    }

    private fun inScope(request: OfflineQaRequest, evidence: OfflineQaEvidence): Boolean {
        if (request.speakerId != null && request.speakerId != evidence.speakerId) return false
        val range = request.sampleRange ?: return true
        return evidence.anchor.startSampleIndex < range.endExclusive &&
            evidence.anchor.endSampleIndexExclusive > range.start
    }

    private data class QueryProjection(
        val phrases: Int,
        val bigrams: Set<String>,
        val words: Set<String>,
        val numbers: Int,
        val concepts: Set<Int>,
        val topicHints: Set<Int>,
    )

    private class QueryRarityBuilder {
        private val bigrams = mutableMapOf<String, Int>()
        private val words = mutableMapOf<String, Int>()
        private val concepts = mutableMapOf<Int, Int>()

        fun add(projection: QueryProjection) {
            projection.bigrams.forEach { bigrams[it] = (bigrams[it] ?: 0) + 1 }
            projection.words.forEach { words[it] = (words[it] ?: 0) + 1 }
            projection.concepts.forEach { concepts[it] = (concepts[it] ?: 0) + 1 }
        }

        fun build(total: Int): QueryRarity {
            fun <T> weights(counts: Map<T, Int>): Map<T, Int> = counts.mapValues { (_, count) ->
                val df = count.toLong()
                val documents = total.toLong()
                when {
                    df * 4 <= documents -> 2
                    df * 2 <= documents -> 1
                    else -> 0
                }
            }
            return QueryRarity(weights(bigrams), weights(words), weights(concepts))
        }
    }

    /** Bounded inverse-document-frequency bonus, not BM25 or semantic similarity.
     * Only query features are counted; each distinct feature contributes at most 2.
     * No bonus for numbers, topic hints, or features present in every eligible unit.
     * Single-unit scopes retain the previous score exactly.
     */
    private class QueryRarity(
        private val bigrams: Map<String, Int>,
        private val words: Map<String, Int>,
        private val concepts: Map<Int, Int>,
    ) {
        fun bonus(projection: QueryProjection): Int =
            projection.bigrams.sumOf { bigrams[it] ?: 0 } +
                projection.words.sumOf { words[it] ?: 0 } +
                projection.concepts.sumOf { concepts[it] ?: 0 }
    }

    private data class ProjectedEvidence(
        val index: Int,
        val evidence: OfflineQaEvidence,
        val direct: QueryProjection,
        val contextual: QueryProjection?,
    )
    private data class Scored(val entry: ProjectedEvidence, val score: Int)
}
