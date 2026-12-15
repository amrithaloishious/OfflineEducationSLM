package com.education.offlineslm.rag

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

class RetrievalRouter(
    private val vectorRetriever: Retriever,
    private val keywordRetriever: Retriever
) {

    suspend fun retrieve(
        query: String,
        topK: Int = 5
    ): List<RetrievedChunk> = coroutineScope {

        // Run vector and keyword retrieval simultaneously
        val vectorResults = async {
            vectorRetriever.retrieve(query, topK = 20)
        }

        val keywordResults = async {
            keywordRetriever.retrieve(query, topK = 20)
        }

        // Wait for both retrieval methods
        val vector = vectorResults.await()
        val keyword = keywordResults.await()

        // Combine results using Reciprocal Rank Fusion
        RRF.fuse(
            vectorResults = vector,
            keywordResults = keyword,
            topK = topK
        )
    }
}