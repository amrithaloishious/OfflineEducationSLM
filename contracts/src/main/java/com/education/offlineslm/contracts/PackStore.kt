package com.education.offlineslm.contracts

data class TextbookChunk(
    val chunkId: String,
    val chapter: String,
    val text: String,
    val section: String = "",
    val headingPath: String = "",
    val page: Int = 0,
    val contentLanguage: String = "en"
)

data class ScoredChunk(
    val chunk: TextbookChunk,
    val rrfScore: Float,
    val keywordRank: Int? = null,
    val vectorRank: Int? = null,
    val vectorScore: Float = 0f
)

data class GlossaryEntry(
    val term: String,
    val language: String,
    val meaningEn: String,
    val chunkId: String
)

interface PackStore {
    suspend fun getChunk(chunkId: String): TextbookChunk?
    suspend fun getChunks(chunkIds: List<String>): List<TextbookChunk>
    suspend fun getMeta(): Map<String, String> = emptyMap()
    suspend fun searchGlossary(query: String, limit: Int = 3): List<GlossaryEntry> = emptyList()
}
