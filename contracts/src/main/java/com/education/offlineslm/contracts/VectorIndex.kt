
package com.education.offlineslm.contracts

data class VectorSearchResult(
    val chunkId: String,
    val text: String,
    val score: Float
)

interface VectorIndex {

    suspend fun search(
        embedding: FloatArray,
        limit: Int
    ): List<VectorSearchResult>
}
