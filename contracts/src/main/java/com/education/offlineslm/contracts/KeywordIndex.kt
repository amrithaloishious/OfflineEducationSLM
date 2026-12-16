package com.education.offlineslm.contracts

data class RankedHit(
    val chunkId: String,
    val score: Float
)

interface KeywordIndex {
    suspend fun search(query: String, limit: Int = 20): List<RankedHit>
}
