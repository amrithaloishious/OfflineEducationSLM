package com.education.offlineslm.rag

import com.education.offlineslm.contracts.NormalizedQuery
import com.education.offlineslm.contracts.ScoredChunk

/**
 * Confidence gate deciding whether retrieved chunks are strong enough for SLM generation.
 * Separates same-language vs cross-language thresholds and handles BM25-only packs gracefully.
 */
class ConfidenceGate(
    private val minRrfSameLang: Float = 0.012f,
    private val minRrfCrossLang: Float = 0.010f,
    private val minVectorScore: Float = 0.35f
) {
    fun passes(query: NormalizedQuery, chunks: List<ScoredChunk>, hasVectors: Boolean): Boolean {
        if (chunks.isEmpty()) return false
        val top = chunks.first()
        val sameLang = top.chunk.contentLanguage == query.detectedLanguage ||
            query.detectedLanguage == "mixed"
        val rrfThreshold = if (sameLang) minRrfSameLang else minRrfCrossLang

        if (top.rrfScore < rrfThreshold) return false
        if (hasVectors && top.keywordRank == null && top.vectorScore < minVectorScore) {
            return false
        }
        return true
    }
}
