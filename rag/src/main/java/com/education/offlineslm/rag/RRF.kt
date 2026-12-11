package com.education.offlineslm.rag

import com.education.offlineslm.contracts.KeywordSearchResult
import com.education.offlineslm.contracts.ScoredChunk
import com.education.offlineslm.contracts.VectorSearchResult

/**
 * Reciprocal Rank Fusion (RRF) for combining BM25 keyword and vector search results.
 *
 * Uses rank positions rather than raw scores, since BM25 and cosine similarity
 * operate on incompatible scales.
 */
object RRF {

    const val DEFAULT_K = 60

    private class MutableCandidate(
        val chunkId: String,
        var text: String = "",
        var keywordScore: Float? = null,
        var vectorScore: Float? = null,
        var rrfScore: Float = 0f
    )

    /**
     * Merges [keywordResults] and [vectorResults] using `1 / (k + rank)` (1-based rank).
     *
     * @param keywordResults Keyword hits sorted best-first.
     * @param vectorResults Vector hits sorted best-first.
     * @param k Smoothing constant (default 60).
     * @param limit Maximum number of fused chunks to return.
     */
    fun fuse(
        keywordResults: List<KeywordSearchResult>,
        vectorResults: List<VectorSearchResult>,
        k: Int = DEFAULT_K,
        limit: Int = 4
    ): List<ScoredChunk> {
        require(k > 0) { "RRF constant k must be positive, got $k" }
        if (limit <= 0) return emptyList()

        val candidates = LinkedHashMap<String, MutableCandidate>()
        val seenInKeyword = HashSet<String>()

        keywordResults.forEachIndexed { index, hit ->
            if (!seenInKeyword.add(hit.chunkId)) return@forEachIndexed
            val rank = index + 1
            val candidate = candidates.getOrPut(hit.chunkId) { MutableCandidate(hit.chunkId) }
            if (candidate.text.isEmpty() && hit.text.isNotEmpty()) {
                candidate.text = hit.text
            }
            candidate.keywordScore = hit.score
            candidate.rrfScore += 1.0f / (k + rank)
        }

        val seenInVector = HashSet<String>()
        vectorResults.forEachIndexed { index, hit ->
            if (!seenInVector.add(hit.chunkId)) return@forEachIndexed
            val rank = index + 1
            val candidate = candidates.getOrPut(hit.chunkId) { MutableCandidate(hit.chunkId) }
            if (candidate.text.isEmpty() && hit.text.isNotEmpty()) {
                candidate.text = hit.text
            }
            candidate.vectorScore = hit.score
            candidate.rrfScore += 1.0f / (k + rank)
        }

        return candidates.values
            .sortedWith(
                compareByDescending<MutableCandidate> { it.rrfScore }
                    .thenByDescending { it.vectorScore ?: Float.NEGATIVE_INFINITY }
                    .thenByDescending { it.keywordScore ?: Float.NEGATIVE_INFINITY }
                    .thenBy { it.chunkId }
            )
            .take(limit)
            .map {
                ScoredChunk(
                    chunkId = it.chunkId,
                    text = it.text,
                    keywordScore = it.keywordScore,
                    vectorScore = it.vectorScore,
                    rrfScore = it.rrfScore
                )
            }
    }
}
