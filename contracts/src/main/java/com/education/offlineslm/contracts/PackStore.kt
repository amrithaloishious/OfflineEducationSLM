
package com.education.offlineslm.contracts

data class TextbookChunk(
    val chunkId: String,
    val chapter: String,
    val text: String
)

interface PackStore {

    suspend fun getChunk(
        chunkId: String
    ): TextbookChunk?

    suspend fun getChunks(
        chunkIds: List<String>
    ): List<TextbookChunk>
}
