package answer

import contracts.ScoredChunk

/**
 * Day 7-8 tunable (and Day 8 frozen) retrieval & confidence parameters.
 * Same-language and cross-lingual queries have separate thresholds because
 * cross-lingual retrieval (e.g. English question -> Tamil pack) relies on
 * vector similarity with little or no keyword overlap.
 */
data class ConfidenceConfig(
    val topK: Int = 4,
    val sameLanguageMinVectorScore: Double = 0.25,
    val sameLanguageMinKeywordScore: Double = 0.10,
    val crossLingualMinVectorScore: Double = 0.20,
) {
    companion object {
        /** Frozen Day 8 production defaults. */
        val FROZEN_V1 = ConfidenceConfig()
    }
}

class ConfidenceGate(val config: ConfidenceConfig = ConfidenceConfig.FROZEN_V1) {

    fun isConfident(chunks: List<ScoredChunk>, isCrossLingual: Boolean): Boolean {
        if (chunks.isEmpty()) return false
        val maxVec = chunks.maxOf { it.vectorScore }
        val maxKw = chunks.maxOf { it.keywordScore }
        return if (isCrossLingual) {
            maxVec >= config.crossLingualMinVectorScore || maxKw > 0.0
        } else {
            maxVec >= config.sameLanguageMinVectorScore || maxKw >= config.sameLanguageMinKeywordScore
        }
    }
}
