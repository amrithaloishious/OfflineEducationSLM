package com.vector

import com.education.offlineslm.contracts.RankedHit
import com.education.offlineslm.contracts.VectorIndex

/**
 * In-memory cosine-similarity index using dot product (assumes L2-normalised vectors).
 */
class BruteforceIndex : VectorIndex {

    @Volatile
    private var entries: List<Pair<String, FloatArray>> = emptyList()

    override suspend fun load(vectors: Map<String, FloatArray>) {
        entries = vectors.entries.map { it.key to it.value }
    }

    override suspend fun search(queryVector: FloatArray, limit: Int): List<RankedHit> {
        val current = entries
        if (current.isEmpty() || queryVector.isEmpty()) return emptyList()

        return current
            .map { (id, vec) ->
                RankedHit(chunkId = id, score = dotProduct(queryVector, vec))
            }
            .sortedByDescending { it.score }
            .take(limit)
    }

    override fun size(): Int = entries.size

    companion object {
        fun dotProduct(a: FloatArray, b: FloatArray): Float {
            val len = minOf(a.size, b.size)
            var sum = 0f
            for (i in 0 until len) {
                sum += a[i] * b[i]
            }
            return sum
        }
    }
}
