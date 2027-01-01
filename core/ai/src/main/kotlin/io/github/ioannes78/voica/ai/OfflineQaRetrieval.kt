package io.github.ioannes78.voica.ai

data class OfflineQaRetrievalConfig(
    val topK: Int = 12,
    val neighborRadius: Int = 1,
    // R6C candidate: explicit opt-in for evaluation, not enabled by the app.
    val rareHanBackoff: Boolean = false,
    // R6D2 candidate: explicit opt-in; default retrieval order stays unchanged.
    val intentReranking: Boolean = false,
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
 * R5D projects only query-relevant lexical features directly from each excerpt,
 * retains a bounded top-K seed list, and resolves neighbors from the snapshot.
 * Scoring and tie ordering remain identical to the pre-R5D implementation.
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
        snapshot.evidence.forEachIndexed { index, evidence ->
            if (!inScope(request, evidence)) return@forEachIndexed
            val direct = OfflineQaLexicalTokenizer.project(evidence.excerpt, query)
            val contextual = hint?.let { OfflineQaLexicalTokenizer.project(evidence.excerpt, it) }
            projected.add(ProjectedEvidence(index, evidence, direct, contextual))
        }
        if (projected.isEmpty()) return OfflineQaContext(request, snapshot, emptyList())

        val directWeights = QueryRarity.from(query, projected.map { it.direct })
        val contextualWeights = hint?.let { h ->
            QueryRarity.from(h, projected.mapNotNull { it.contextual })
        }
        val topSeeds = ArrayList<Scored>(config.topK)

        // Bounded insertion preserves exact score-descending / index-ascending
        // order while retaining at most topK scored seeds.
        for (entry in projected) {
            val direct = score(query, entry.direct, directWeights)
            val contextual = if (hint == null) 0 else
                score(hint, checkNotNull(entry.contextual), checkNotNull(contextualWeights))
            val anchored = entry.evidence.anchor.ref in anchors
            // In a referential question, generic words such as "负责" alone are not enough.
            val relevance = if (hint == null) direct else if (anchored || contextual > 0) {
                direct + contextual * 2 + if (anchored) 12 else 0
            } else 0
            if (relevance > 0) insertTopK(topSeeds, Scored(entry, relevance))
        }

        val selected = linkedSetOf<String>()
        topSeeds.forEach { selected.add(it.entry.evidence.anchor.ref) }
        if (config.neighborRadius > 0 && selected.size < config.topK) {
            // The previous eligible-index map is unnecessary: snapshot indices are stable.
            for (seed in topSeeds) {
                if (selected.size >= config.topK) break
                for (offset in listOf(-1, 1)) {
                    if (selected.size >= config.topK) break
                    val neighbor = snapshot.evidence.getOrNull(seed.entry.index + offset) ?: continue
                    if (inScope(request, neighbor)) selected.add(neighbor.anchor.ref)
                }
            }
        }
        if (config.rareHanBackoff && followUp == OfflineQaFollowUp.Standalone && selected.size < config.topK) {
            OfflineQaRareHanBackoff.append(request.question, projected, selected, config.topK,
                text = { it.direct.text }, ref = { it.evidence.anchor.ref })
        }
        val refs = selected.toList()
        val ordered = if (config.intentReranking && followUp == OfflineQaFollowUp.Standalone) {
            OfflineQaIntentReranker.reorder(request.question, snapshot, refs)
        } else refs
        return OfflineQaContext(request, snapshot, ordered)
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

    private data class ProjectedEvidence(
        val index: Int,
        val evidence: OfflineQaEvidence,
        val direct: OfflineQaLexicalTokenizer.Features,
        val contextual: OfflineQaLexicalTokenizer.Features?,
    )
    private data class Scored(val entry: ProjectedEvidence, val score: Int)
}
