package com.education.offlineslm.rag

import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.contracts.KeywordIndex
import com.education.offlineslm.contracts.NormalizedQuery
import com.education.offlineslm.contracts.PackStore
import com.education.offlineslm.contracts.RankedHit
import com.education.offlineslm.contracts.Retriever
import com.education.offlineslm.contracts.ScoredChunk
import com.education.offlineslm.contracts.VectorIndex

/**
 * Hybrid Retriever: SQLite FTS5 BM25 + Granite 97M R2 Vector Search merged via Reciprocal Rank Fusion (RRF, k=60).
 */
class HybridRetriever(
    private val packStore: PackStore,
    private val keywordIndex: KeywordIndex,
    private val vectorIndex: VectorIndex,
    private val embedder: Embedder?,
    private val rrfK: Int = 60
) : Retriever {

    @Volatile
    var lastQueryVector: FloatArray? = null
        private set

    override suspend fun search(
        query: NormalizedQuery,
        packId: String,
        k: Int
    ): List<ScoredChunk> {
        val keywordHits = keywordIndex.search(query.normalized, limit = 20)

        var vectorHits: List<RankedHit> = emptyList()
        if (embedder != null && vectorIndex.size() > 0) {
            val qVec = embedder.embed(listOf(query.normalized)).firstOrNull()
            lastQueryVector = qVec
            if (qVec != null) {
                vectorHits = vectorIndex.search(qVec, limit = 20)
            }
        } else {
            lastQueryVector = null
        }

        val fused = fuseRrf(keywordHits, vectorHits, rrfK).take(k)
        if (fused.isEmpty()) return emptyList()

        val chunksById = packStore.getChunks(fused.map { it.chunkId }).associateBy { it.chunkId }
        return fused.mapNotNull { entry ->
            val chunk = chunksById[entry.chunkId] ?: return@mapNotNull null
            ScoredChunk(
                chunk = chunk,
                rrfScore = entry.rrfScore,
                keywordRank = entry.keywordRank,
                vectorRank = entry.vectorRank,
                vectorScore = entry.vectorScore
            )
        }
    }

    data class FusedEntry(
        val chunkId: String,
        val rrfScore: Float,
        val keywordRank: Int?,
        val vectorRank: Int?,
        val vectorScore: Float
    )

    companion object {
        fun fuseRrf(
            keywordHits: List<RankedHit>,
            vectorHits: List<RankedHit>,
            k: Int = 60
        ): List<FusedEntry> {
            val kwRankMap = HashMap<String, Int>()
            keywordHits.forEachIndexed { idx, hit -> kwRankMap[hit.chunkId] = idx + 1 }

            val vecRankMap = HashMap<String, Pair<Int, Float>>()
            vectorHits.forEachIndexed { idx, hit -> vecRankMap[hit.chunkId] = (idx + 1) to hit.score }

            val allIds = (kwRankMap.keys + vecRankMap.keys).distinct()
            return allIds.map { id ->
                val kwRank = kwRankMap[id]
                val vecEntry = vecRankMap[id]
                var score = 0f
                if (kwRank != null) score += 1f / (k + kwRank)
                if (vecEntry != null) score += 1f / (k + vecEntry.first)
                FusedEntry(
                    chunkId = id,
                    rrfScore = score,
                    keywordRank = kwRank,
                    vectorRank = vecEntry?.first,
                    vectorScore = vecEntry?.second ?: 0f
                )
            }.sortedByDescending { it.rrfScore }
        }
    }
}
