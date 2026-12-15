package com.education.offlineslm.rag

object RRF {

    fun fuse(
        vectorResults: List<RetrievedChunk>,
        keywordResults: List<RetrievedChunk>,
        topK: Int = 5,
        k: Int = 60
    ): List<RetrievedChunk> {

        val scores = mutableMapOf<String, Float>()
        val chunks = mutableMapOf<String, RetrievedChunk>()

        fun addResults(results: List<RetrievedChunk>) {
            results.forEachIndexed { index, chunk ->
                val rank = index + 1

                scores[chunk.id] =
                    (scores[chunk.id] ?: 0f) +
                            1f / (k + rank)

                chunks[chunk.id] = chunk
            }
        }

        addResults(vectorResults)
        addResults(keywordResults)

        return scores.entries
            .sortedByDescending { it.value }
            .take(topK)
            .mapNotNull { (id, score) ->
                chunks[id]?.copy(score = score)
            }
    }
}