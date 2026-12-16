package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.ScoredChunk

/**
 * Thresholds for the three-tier confidence gate:
 * - Below `min*` -> [ConfidenceLevel.LOW] (do not send to SLM; retry or Lite fallback)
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
    val highRrfScore: Float = 0.020f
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
        isCrossLanguage: Boolean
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

        val isHighRrf = topChunk.rrfScore >= config.highRrfScore
        val isHighVector = bestVectorScore == null || bestVectorScore >= highVectorThreshold

        return if (isHighRrf && isHighVector) {
            GateDecision(level = ConfidenceLevel.HIGH)
        } else {
            GateDecision(
                level = ConfidenceLevel.UNCERTAIN,
                reason = "Moderate retrieval confidence (rrf=${topChunk.rrfScore}, vec=$bestVectorScore); confirm with user."
            )
        }
    }
}
