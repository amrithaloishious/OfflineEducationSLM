package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ScoredChunk
import kotlin.math.sqrt

data class CachedAnswer(
    val packId: String,
    val packVersion: String,
    val modelId: String,
    val normalizedQuestion: String,
    val queryVector: FloatArray?,
    val answerText: String,
    val passages: List<ScoredChunk>,
    val citations: List<String>
)

/**
 * Two-tier in-memory answer cache:
 * - L2a: Exact normalized query LRU (100 entries)
 * - L2b: Semantic query vector cache (cosine similarity >= 0.95)
 */
class AnswerCache(
    private val maxEntries: Int = 100,
    private val semanticThreshold: Float = 0.95f
) {
    private val lock = Any()
    private val exactMap = object : LinkedHashMap<String, CachedAnswer>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedAnswer>?): Boolean {
            return size > maxEntries
        }
    }

    private fun key(packId: String, packVersion: String, modelId: String, normalizedQ: String): String {
        return "$packId|$packVersion|$modelId|${normalizedQ.lowercase()}"
    }

    fun getExact(packId: String, packVersion: String, modelId: String, normalizedQ: String): CachedAnswer? {
        synchronized(lock) {
            return exactMap[key(packId, packVersion, modelId, normalizedQ)]
        }
    }

    fun getSemantic(
        packId: String,
        packVersion: String,
        modelId: String,
        queryVector: FloatArray
    ): CachedAnswer? {
        synchronized(lock) {
            var best: CachedAnswer? = null
            var bestSim = semanticThreshold
            for (entry in exactMap.values) {
                if (entry.packId != packId || entry.packVersion != packVersion || entry.modelId != modelId) continue
                val vec = entry.queryVector ?: continue
                val sim = dot(queryVector, vec)
                if (sim >= bestSim) {
                    bestSim = sim
                    best = entry
                }
            }
            return best
        }
    }

    fun put(entry: CachedAnswer) {
        synchronized(lock) {
            exactMap[key(entry.packId, entry.packVersion, entry.modelId, entry.normalizedQuestion)] = entry
        }
    }

    fun clear() {
        synchronized(lock) {
            exactMap.clear()
        }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        val len = minOf(a.size, b.size)
        var s = 0f
        for (i in 0 until len) s += a[i] * b[i]
        return s
    }
}
