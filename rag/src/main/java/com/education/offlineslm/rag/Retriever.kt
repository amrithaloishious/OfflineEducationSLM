package com.education.offlineslm.rag

data class RetrievedChunk(
    val id: String,
    val text: String,
    val source: String,
    val page: Int,
    val score: Float
)

interface Retriever {

    suspend fun retrieve(
        query: String,
        topK: Int = 5
    ): List<RetrievedChunk>
}