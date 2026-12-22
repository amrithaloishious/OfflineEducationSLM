package eval

import kotlin.math.ln

data class QueryRetrievalMetrics(
    val recallAt4: Double,
    val recallAt10: Double,
    val precisionAt4: Double,
    val precisionAt10: Double,
    val hitRateAt4: Double,
    val ndcgAt4: Double,
    val ndcgAt10: Double,
)

data class RetrievalMetricsSummary(
    val queryCount: Int,
    val recallAt4: Double,
    val recallAt10: Double,
    val precisionAt4: Double,
    val precisionAt10: Double,
    val hitRateAt4: Double,
    val ndcgAt4: Double,
    val ndcgAt10: Double,
)

data class AbstentionMetricsSummary(
    val total: Int,
    val inScopeTotal: Int,
    val outOfScopeTotal: Int,
    val trueAbstentions: Int,
    val falseRefusals: Int,
    val trueAnswers: Int,
    val falseAnswersOnOos: Int,
    val abstentionAccuracy: Double,
    val oosRecall: Double,
    val falseRefusalRate: Double,
)

object RetrievalMetrics {

    fun scoreQuery(retrievedIds: List<String>, goldIds: Set<String>): QueryRetrievalMetrics {
        require(goldIds.isNotEmpty()) { "goldIds must not be empty when scoring retrieval metrics" }
        val uniqueRetrieved = retrievedIds.distinct()
        return QueryRetrievalMetrics(
            recallAt4 = recallAtK(uniqueRetrieved, goldIds, 4),
            recallAt10 = recallAtK(uniqueRetrieved, goldIds, 10),
            precisionAt4 = precisionAtK(uniqueRetrieved, goldIds, 4),
            precisionAt10 = precisionAtK(uniqueRetrieved, goldIds, 10),
            hitRateAt4 = hitRateAtK(uniqueRetrieved, goldIds, 4),
            ndcgAt4 = ndcgAtK(uniqueRetrieved, goldIds, 4),
            ndcgAt10 = ndcgAtK(uniqueRetrieved, goldIds, 10),
        )
    }

    fun recallAtK(retrievedIds: List<String>, goldIds: Set<String>, k: Int): Double {
        if (goldIds.isEmpty() || k <= 0) return 0.0
        val topK = retrievedIds.take(k)
        val hits = topK.count { it in goldIds }
        return hits.toDouble() / goldIds.size
    }

    fun precisionAtK(retrievedIds: List<String>, goldIds: Set<String>, k: Int): Double {
        if (k <= 0) return 0.0
        val topK = retrievedIds.take(k)
        val hits = topK.count { it in goldIds }
        return hits.toDouble() / k
    }

    fun hitRateAtK(retrievedIds: List<String>, goldIds: Set<String>, k: Int): Double {
        if (goldIds.isEmpty() || k <= 0) return 0.0
        return if (retrievedIds.take(k).any { it in goldIds }) 1.0 else 0.0
    }

    fun ndcgAtK(retrievedIds: List<String>, goldIds: Set<String>, k: Int): Double {
        if (goldIds.isEmpty() || k <= 0) return 0.0
        val topK = retrievedIds.take(k)
        var dcg = 0.0
        topK.forEachIndexed { idx, id ->
            if (id in goldIds) {
                dcg += 1.0 / log2(idx + 2.0)
            }
        }
        val idealHits = minOf(k, goldIds.size)
        var idcg = 0.0
        for (idx in 0 until idealHits) {
            idcg += 1.0 / log2(idx + 2.0)
        }
        return if (idcg == 0.0) 0.0 else dcg / idcg
    }

    fun aggregate(rows: List<QueryRetrievalMetrics>): RetrievalMetricsSummary {
        if (rows.isEmpty()) {
            return RetrievalMetricsSummary(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        }
        val n = rows.size.toDouble()
        return RetrievalMetricsSummary(
            queryCount = rows.size,
            recallAt4 = rows.sumOf { it.recallAt4 } / n,
            recallAt10 = rows.sumOf { it.recallAt10 } / n,
            precisionAt4 = rows.sumOf { it.precisionAt4 } / n,
            precisionAt10 = rows.sumOf { it.precisionAt10 } / n,
            hitRateAt4 = rows.sumOf { it.hitRateAt4 } / n,
            ndcgAt4 = rows.sumOf { it.ndcgAt4 } / n,
            ndcgAt10 = rows.sumOf { it.ndcgAt10 } / n,
        )
    }

    /**
     * Evaluates abstention accuracy across (inScope -> shouldAnswer, outOfScope -> shouldAbstain).
     * Each pair is (isInScope, didAbstain).
     */
    fun scoreAbstention(observations: List<Pair<Boolean, Boolean>>): AbstentionMetricsSummary {
        val total = observations.size
        val inScope = observations.filter { it.first }
        val oos = observations.filter { !it.first }
        val trueAbstentions = oos.count { it.second }
        val falseAnswersOnOos = oos.count { !it.second }
        val trueAnswers = inScope.count { !it.second }
        val falseRefusals = inScope.count { it.second }
        val correct = trueAbstentions + trueAnswers
        return AbstentionMetricsSummary(
            total = total,
            inScopeTotal = inScope.size,
            outOfScopeTotal = oos.size,
            trueAbstentions = trueAbstentions,
            falseRefusals = falseRefusals,
            trueAnswers = trueAnswers,
            falseAnswersOnOos = falseAnswersOnOos,
            abstentionAccuracy = if (total == 0) 0.0 else correct.toDouble() / total,
            oosRecall = if (oos.isEmpty()) 0.0 else trueAbstentions.toDouble() / oos.size,
            falseRefusalRate = if (inScope.isEmpty()) 0.0 else falseRefusals.toDouble() / inScope.size,
        )
    }

    private fun log2(x: Double): Double = ln(x) / ln(2.0)
}
