
package com.education.offlineslm.contracts

data class KeywordSearchResult(
    val chunkId: String,
    val text: String,
    val score: Float
)

interface KeywordIndex {

    suspend fun search(
        query: String,
        limit: Int
    ): List<KeywordSearchResult>
}
