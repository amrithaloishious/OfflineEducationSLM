package com.education.offlineslm.contracts

interface VectorIndex {
    suspend fun load(vectors: Map<String, FloatArray>)
    suspend fun search(queryVector: FloatArray, limit: Int = 20): List<RankedHit>
    fun size(): Int
}
