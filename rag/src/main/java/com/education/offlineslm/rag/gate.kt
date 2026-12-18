package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.ScoredChunk

/**
 * Thresholds for the three-tier confidence gate:
 * - Below `min*` -> [ConfidenceLevel.LOW] (do not send to SLM; retry or fallback)
 * - Between `min*` and `high*` -> [ConfidenceLevel.UNCERTAIN] (answer + ask user feedback)
 * - At or above `high*` -> [ConfidenceLevel.HIGH] (answer directly)
 *
 * Placeholder defaults — tune against the golden set (Stage 5 evaluation), keeping
 * separate thresholds for same-language vs. cross-language queries.
 */
data class ConfidenceGateConfig(
    val minVectorScoreSameLang: Float = 0.35f,
    val highVectorScoreSameLang: Float = 0.55f,
    val minVectorScoreCrossLang: Float = 0.30f,
    val highVectorScoreCrossLang: Float = 0.48f,
    val minRrfScore: Float = 0.010f,
    val highRrfScore: Float = 0.020f,
    val minRrfGap: Float = 0.002f,
    val minVectorGapWithoutKeyword: Float = 0.08f,
    val minCrossLangVectorGap: Float = 0.02f,
    val highCrossLangVectorGap: Float = 0.05f
)

data class GateDecision(
    val level: ConfidenceLevel,
    val reason: String? = null
) {
    val passed: Boolean
        get() = level != ConfidenceLevel.LOW

    val needsFeedback: Boolean
        get() = level == ConfidenceLevel.UNCERTAIN
}

/**
 * Evaluates fused retrieval results before passing context to the SLM.
 */
class ConfidenceGate(
    private val config: ConfidenceGateConfig = ConfidenceGateConfig()
) {

    fun evaluate(
        chunks: List<ScoredChunk>,
        isCrossLanguage: Boolean,
        keywordTop5Ids: Set<String> = emptySet(),
        vectorTop5Ids: Set<String> = emptySet(),
        vectorTopScoreGap: Float? = null,
        hasKeywordEvidence: Boolean = chunks.any { (it.keywordScore ?: 0f) > 0f }
    ): GateDecision {
        if (chunks.isEmpty()) {
            return GateDecision(
                level = ConfidenceLevel.LOW,
                reason = "No matching textbook passages found."
            )
        }

        val topChunk = chunks.first()
        if (topChunk.rrfScore < config.minRrfScore) {
            return GateDecision(
                level = ConfidenceLevel.LOW,
                reason = "Top RRF score (${topChunk.rrfScore}) is below minimum (${config.minRrfScore})."
            )
        }

        val minVectorThreshold = if (isCrossLanguage) {
            config.minVectorScoreCrossLang
        } else {
            config.minVectorScoreSameLang
        }

        val highVectorThreshold = if (isCrossLanguage) {
            config.highVectorScoreCrossLang
        } else {
            config.highVectorScoreSameLang
        }

        val bestVectorScore = chunks.mapNotNull { it.vectorScore }.maxOrNull()
        if (bestVectorScore != null && bestVectorScore < minVectorThreshold) {
            return GateDecision(
                level = ConfidenceLevel.LOW,
                reason = "Best vector similarity ($bestVectorScore) is below minimum ($minVectorThreshold)."
            )
        }

        val top5OverlapCount = if (keywordTop5Ids.isNotEmpty() && vectorTop5Ids.isNotEmpty()) {
            keywordTop5Ids.intersect(vectorTop5Ids).size
        } else {
            chunks.count { (it.keywordScore ?: 0f) > 0f && (it.vectorScore ?: 0f) > 0f }
        }
        val hasDualLaneAgreement = top5OverlapCount > 0
        val rrfGap = if (chunks.size >= 2) topChunk.rrfScore - chunks[1].rrfScore else topChunk.rrfScore

        if (!isCrossLanguage && !hasKeywordEvidence && !hasDualLaneAgreement) {
            // If we have vector gap telemetry and there is no keyword match + flat vector cluster, reject.
            if (vectorTopScoreGap != null && vectorTopScoreGap < config.minVectorGapWithoutKeyword) {
                return GateDecision(
                    level = ConfidenceLevel.LOW,
                    reason = "No keyword-lane evidence or top-5 lane agreement (vecGap=$vectorTopScoreGap)."
                )
            }
        }

        if (isCrossLanguage && !hasKeywordEvidence && !hasDualLaneAgreement &&
            vectorTopScoreGap != null && vectorTopScoreGap < config.minCrossLangVectorGap
        ) {
            return GateDecision(
                level = ConfidenceLevel.LOW,
                reason = "Flat cross-language vector scores (gap=$vectorTopScoreGap) with no keyword agreement."
            )
        }

        val isHighRrf = topChunk.rrfScore >= config.highRrfScore
        val isHighVector = bestVectorScore == null || bestVectorScore >= highVectorThreshold
        val hasStrongAgreement = hasDualLaneAgreement ||
            (hasKeywordEvidence && rrfGap >= config.minRrfGap) ||
            (isCrossLanguage && (vectorTopScoreGap ?: 0f) >= config.highCrossLangVectorGap)

        return if (isHighRrf && isHighVector && hasStrongAgreement) {
            GateDecision(level = ConfidenceLevel.HIGH)
        } else {
            GateDecision(
                level = ConfidenceLevel.UNCERTAIN,
                reason = "Moderate confidence (overlap=$top5OverlapCount, kw=$hasKeywordEvidence, rrf=${topChunk.rrfScore}, vecGap=${vectorTopScoreGap ?: "n/a"})."
            )
        }
    }
}
