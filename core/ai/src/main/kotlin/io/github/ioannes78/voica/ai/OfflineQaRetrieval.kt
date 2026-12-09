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
 * R5D uses query-projected bitsets, bounded top-K seed insertion and direct
 * snapshot neighbor lookup. Scores and tie ordering match the pre-R5D path.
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
        val directBuilder = QueryRarityBuilder(query)
        val contextualBuilder = hint?.let(::QueryRarityBuilder)

        // Tokenize each in-scope excerpt once. Keep only compact bitsets for query
        // features, not full vocabulary sets or per-feature hash-set nodes.
        snapshot.evidence.forEachIndexed { index, evidence ->
            if (!inScope(request, evidence)) return@forEachIndexed
            val document = OfflineQaLexicalTokenizer.features(evidence.excerpt)
            val direct = directBuilder.project(document)
            val contextual = contextualBuilder?.project(document)
            projected.add(ProjectedEvidence(index, evidence, direct, contextual))
        }
        if (projected.isEmpty()) return OfflineQaContext(request, snapshot, emptyList())

        val directWeights = directBuilder.build(projected.size)
        val contextualWeights = contextualBuilder?.build(projected.size)
        val topSeeds = ArrayList<Scored>(config.topK)

        // Bounded insertion preserves the previous score-descending / index-ascending
        // order while retaining at most topK seed objects.
        for (entry in projected) {
            val direct = directWeights.score(entry.direct)
            val contextual = entry.contextual?.let { checkNotNull(contextualWeights).score(it) } ?: 0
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
            // Resolve adjacent evidence directly from the immutable snapshot; no
            // second eligible-index map is required.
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
        val mask: LongArray,
        val phraseHits: Int,
        val numberHits: Int,
        val topicHits: Int,
    )

    /**
     * Maps query features to bit positions and accumulates the same scoped
     * document frequencies as the former set-based QueryRarity implementation.
     */
    private class QueryRarityBuilder(query: OfflineQaLexicalTokenizer.Features) {
        private val phrases = query.phrases.toList()
        private val numbers = query.numbers.toList()
        private val bigrams = query.bigrams.toList()
        private val words = query.words.toList()
        private val concepts = query.concepts.toList()
        private val topicHints = query.topicHints.toList()

        private val bigramOffset = 0
        private val wordOffset = bigrams.size
        private val conceptOffset = wordOffset + words.size
        private val featureCount = conceptOffset + concepts.size
        private val maskWords = (featureCount + 63) / 64

        private val bigramDf = IntArray(bigrams.size)
        private val wordDf = IntArray(words.size)
        private val conceptDf = IntArray(concepts.size)

        fun project(document: OfflineQaLexicalTokenizer.Features): QueryProjection {
            val mask = if (maskWords == 0) EMPTY_MASK else LongArray(maskWords)
            var phraseHits = 0
            for (phrase in phrases) if (phrase in document.text) phraseHits++
            var numberHits = 0
            for (number in numbers) if (number in document.numbers) numberHits++
            var topicHits = 0
            for (topic in topicHints) if (topic in document.topicHints) topicHits++

            for (index in bigrams.indices) {
                if (bigrams[index] in document.bigrams) {
                    mark(mask, bigramOffset + index)
                    bigramDf[index]++
                }
            }
            for (index in words.indices) {
                if (words[index] in document.words) {
                    mark(mask, wordOffset + index)
                    wordDf[index]++
                }
            }
            for (index in concepts.indices) {
                if (concepts[index] in document.concepts) {
                    mark(mask, conceptOffset + index)
                    conceptDf[index]++
                }
            }
            return QueryProjection(mask, phraseHits, numberHits, topicHits)
        }

        fun build(total: Int): QueryRarity {
            fun weights(counts: IntArray): IntArray = IntArray(counts.size) { index ->
                val df = counts[index].toLong()
                val documents = total.toLong()
                when {
                    df * 4 <= documents -> 2
                    df * 2 <= documents -> 1
                    else -> 0
                }
            }
            return QueryRarity(
                bigramOffset = bigramOffset,
                wordOffset = wordOffset,
                conceptOffset = conceptOffset,
                bigramWeights = weights(bigramDf),
                wordWeights = weights(wordDf),
                conceptWeights = weights(conceptDf),
            )
        }

        private fun mark(mask: LongArray, bit: Int) {
            val word = bit ushr 6
            mask[word] = mask[word] or (1L shl (bit and 63))
        }

        private companion object {
            val EMPTY_MASK = LongArray(0)
        }
    }

    /** Bounded inverse-document-frequency bonus; not BM25 or semantic similarity. */
    private class QueryRarity(
        private val bigramOffset: Int,
        private val wordOffset: Int,
        private val conceptOffset: Int,
        private val bigramWeights: IntArray,
        private val wordWeights: IntArray,
        private val conceptWeights: IntArray,
    ) {
        fun score(projection: QueryProjection): Int {
            val bigrams = count(projection.mask, bigramOffset, bigramWeights.size)
            val words = count(projection.mask, wordOffset, wordWeights.size)
            val concepts = count(projection.mask, conceptOffset, conceptWeights.size)
            val related = projection.topicHits
            val phrases = projection.phraseHits
            if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0 && related == 0) return 0
            if (phrases == 0 && bigrams == 0 && words == 0 && concepts == 0) return 1
            return 8 * phrases + 2 * bigrams + 4 * words + 6 * projection.numberHits +
                2 * concepts + rarity(projection.mask, bigramOffset, bigramWeights) +
                rarity(projection.mask, wordOffset, wordWeights) +
                rarity(projection.mask, conceptOffset, conceptWeights)
        }

        private fun count(mask: LongArray, offset: Int, size: Int): Int {
            var total = 0
            for (index in 0 until size) {
                val bit = offset + index
                if ((mask[bit ushr 6] and (1L shl (bit and 63))) != 0L) total++
            }
            return total
        }

        private fun rarity(mask: LongArray, offset: Int, weights: IntArray): Int {
            var total = 0
            for (index in weights.indices) {
                val bit = offset + index
                if ((mask[bit ushr 6] and (1L shl (bit and 63))) != 0L) total += weights[index]
            }
            return total
        }
    }

    private data class ProjectedEvidence(
        val index: Int,
        val evidence: OfflineQaEvidence,
        val direct: QueryProjection,
        val contextual: QueryProjection?,
    )
    private data class Scored(val entry: ProjectedEvidence, val score: Int)
}
