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
        val eligible = snapshot.evidence.mapIndexedNotNull { index, evidence ->
            if (inScope(request, evidence)) IndexedEvidence(index, evidence) else null
        }
        // Tokenize once per eligible unit. Frequency statistics never include
        // another recording or evidence excluded by the current request scope.
        val documents = eligible.map { OfflineQaLexicalTokenizer.features(it.evidence.excerpt) }
        val directWeights = QueryRarity.from(query, documents)
        val contextualWeights = hint?.let { QueryRarity.from(it, documents) }
        val seeds = eligible.mapIndexedNotNull { index, entry ->
            val document = documents[index]
            val direct = score(query, document, directWeights)
            val contextual = hint?.let { score(it, document, checkNotNull(contextualWeights)) } ?: 0
            val anchored = entry.evidence.anchor.ref in anchors
            // In a referential question, generic words such as "负责" alone are not enough.
            val relevance = if (hint == null) direct else if (anchored || contextual > 0) {
                direct + contextual * 2 + if (anchored) 12 else 0
            } else 0
            if (relevance > 0) Scored(entry, relevance) else null
        }.sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.entry.index })
        val selected = linkedSetOf<String>()
        // Keep all higher-ranked direct hits ahead of contextual neighbors.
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
        // A number alone is insufficient to seed unrelated content.
        val concepts = query.concepts.count { it in document.concepts }
        val related = query.topicHints.count { it in document.topicHints }
        if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0 && related == 0) return 0
        // Alias overlap is a weaker lexical seed; never alters source evidence.
        // A directional topic hint ranks below an exact concept. Numeric boosts must not
        // promote a topic-only match over lexical evidence.
        if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0) return 1
        return 8 * phrases + 2 * bigrams + 4 * words + 6 * numbers + 2 * concepts +
            rarity.bonus(document)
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
