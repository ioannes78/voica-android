package io.github.ioannes78.voica.ai

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

/**
 * R6F aggregate-only gate. Candidate is fixed BEFORE inspecting holdout results:
 * RARE_HAN AFTER_NEIGHBORS + BUMP_4. No fixture changes, per-row holdout output,
 * configuration selection on holdout, or default promotion.
 */
class OfflineQaR6AcceptanceTest {
    private data class Observation(
        val gold: Set<String>, val refs: Set<String>, val packed: Set<String>,
        val first: String?, val budgetFailure: Boolean,
    )
    private data class Totals(
        val valid: Int, val positives: Int, val gold: Int, val hits: Int, val packed: Int,
        val macro: Double, val top1: Int, val negatives: Int, val emptyNegatives: Int,
        val budgetFailures: Int,
    ) {
        val micro: Double get() = hits.toDouble() / gold
    }

    private val baseline = OfflineQaRetrieval()
    private val candidate = OfflineQaRetrieval(OfflineQaRetrievalConfig(
        rareHanBackoff = true, intentReranking = true,
    ))
    private val packer = OfflineQaContextPacker()

    private fun observe(retrieval: OfflineQaRetrieval, q: OfflineQaRequest,
        s: OfflineQaSnapshot, gold: Set<String>): Observation {
        val context = retrieval.retrieve(q, s)
        val order = context.candidates.map { it.anchor.ref }
        // Deliberately avoid case-specific assertion messages or reference dumps.
        assertTrue("candidate determinism", order ==
            retrieval.retrieve(q, s).candidates.map { it.anchor.ref })
        assertTrue("candidate cap and uniqueness", order.size <= 12 &&
            order.distinct().size == order.size)
        assertTrue("candidate lineage and scope", context.candidates.all { e ->
            s.resolve(e.anchor.ref) == e && e.source == s.source &&
                (q.speakerId == null || q.speakerId == e.speakerId) &&
                (q.sampleRange == null || (e.anchor.startSampleIndex < q.sampleRange.endExclusive &&
                    e.anchor.endSampleIndexExclusive > q.sampleRange.start))
        })
        val packed = packer.pack(s, context)
        val ready = packed as? OfflineQaPackingResult.Ready
        val refs = ready?.context?.allowedRefs.orEmpty()
        assertTrue("packing subset", context.allowedRefs.containsAll(refs))
        if (ready != null) {
            assertTrue("packing prefix", ready.context.candidates == context.candidates.take(refs.size))
            assertTrue("packing schema", ready.responseJsonSchema == OfflineQaResponseFormat.jsonSchema(refs))
            assertTrue("packing token budget", ready.estimatedInputTokens <= OfflineQaPromptContract.MAX_ESTIMATED_INPUT)
        }
        return Observation(gold, context.allowedRefs, refs, order.firstOrNull(),
            packed == OfflineQaPackingResult.BudgetExceeded)
    }

    private fun totals(rows: List<Observation>): Totals {
        val positive = rows.filter { it.gold.isNotEmpty() }
        val negative = rows.filter { it.gold.isEmpty() }
        return Totals(rows.size, positive.size, positive.sumOf { it.gold.size },
            positive.sumOf { it.gold.intersect(it.refs).size },
            positive.sumOf { it.gold.intersect(it.packed).size },
            positive.map { it.gold.intersect(it.refs).size.toDouble() / it.gold.size }.average(),
            positive.count { it.first in it.gold }, negative.size,
            negative.count { it.refs.isEmpty() }, rows.count { it.budgetFailure })
    }

    private fun decimal(value: Double): String = "%.4f".format(Locale.ROOT, value)

    @Test fun fixedAggregateGateWithoutChangingDefaultOrFixtures() {
        val benchmark = OfflineQaRetrievalBenchmarkTest()
        val fixtures = benchmark.fixtures
        assertEquals(160, fixtures.size)
        assertEquals(160, fixtures.map { it.id }.distinct().size)
        var developmentRegressionFree = false
        var holdoutRecallPass = false
        var holdoutRegressionFree = false
        for (split in listOf("development", "holdout")) {
            val baseRows = mutableListOf<Observation>()
            val candidateRows = mutableListOf<Observation>()
            for (f in fixtures.filter { it.split == split && it.invalid.isEmpty() }) {
                val s = benchmark.snapshot(f)
                val q = OfflineQaRequest(s.source, f.question,
                    speakerId = if (f.category == "speaker") "b" else null,
                    sampleRange = if (f.category == "time") OfflineQaSampleRange(16001, 31999) else null)
                val offset = if (f.category == "long") 16 else 0
                val gold = f.gold.map { "S" + (it + offset).toString().padStart(5, '0') }.toSet()
                assertTrue("gold lineage", gold.all { s.resolve(it) != null })
                baseRows.add(observe(baseline, q, s, gold))
                candidateRows.add(observe(candidate, q, s, gold))
            }
            val base = totals(baseRows)
            val opt = totals(candidateRows)
            assertEquals(if (split == "development") 119 else 35, base.valid)
            assertEquals(if (split == "development") 106 else 31, base.positives)
            assertEquals(if (split == "development") 118 else 34, base.gold)
            assertEquals(base.valid, opt.valid)
            assertEquals(base.gold, opt.gold)
            val pairs = baseRows.zip(candidateRows)
            val lost = pairs.sumOf { (a, b) -> a.gold.count { it in a.refs && it !in b.refs } }
            val gained = pairs.sumOf { (a, b) -> a.gold.count { it !in a.refs && it in b.refs } }
            val packedLost = pairs.sumOf { (a, b) -> a.gold.count { it in a.packed && it !in b.packed } }
            val packedGained = pairs.sumOf { (a, b) -> a.gold.count { it !in a.packed && it in b.packed } }
            val top1Lost = pairs.count { (a, b) -> a.first in a.gold && b.first !in b.gold }
            val emptyLost = pairs.count { (a, b) -> a.gold.isEmpty() && a.refs.isEmpty() && b.refs.isNotEmpty() }
            val safe = lost == 0 && packedLost == 0 && top1Lost == 0 && emptyLost == 0 &&
                opt.budgetFailures == 0
            // Existing 90% recall gate; the additional no-regression check is
            // a conservative candidate promotion check, not a replacement gate.
            val recallPass = opt.micro >= 0.90 && opt.macro >= 0.90
            for ((mode, m) in listOf("baseline" to base, "candidate" to opt)) {
                println("QA_R6_GATE split=$split mode=$mode valid=" + m.valid +
                    " positives=" + m.positives + " gold=" + m.gold + " hits=" + m.hits +
                    " packed=" + m.packed + " micro=" + decimal(m.micro) +
                    " macro=" + decimal(m.macro) + " top1=" + m.top1 +
                    " negatives=" + m.negatives + " emptyNegatives=" + m.emptyNegatives +
                    " budgetFailures=" + m.budgetFailures)
            }
            println("QA_R6_GATE_DELTA split=$split gained=$gained lost=$lost packedGained=$packedGained " +
                "packedLost=$packedLost top1Lost=$top1Lost emptyNegativeLost=$emptyLost " +
                "recallPass=$recallPass regressionFree=$safe")
            if (split == "development") developmentRegressionFree = safe
            else {
                holdoutRecallPass = recallPass
                holdoutRegressionFree = safe
            }
        }
        val eligible = developmentRegressionFree && holdoutRecallPass && holdoutRegressionFree
        println("QA_R6_GATE_DECISION recallPass=$holdoutRecallPass " +
            "developmentRegressionFree=$developmentRegressionFree holdoutRegressionFree=$holdoutRegressionFree " +
            "candidateEligible=$eligible defaultPromoted=false")
        // Quality failure is an explicit NO-GO result, not a build/compiler failure.
        // Existing invalid fixtures remain tested by the untouched baseline suite.
    }
}
