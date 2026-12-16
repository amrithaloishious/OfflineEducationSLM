package com.education.offlineslm.contracts

/**
 * A textbook chunk stored in a subject pack (aligned with SQLite C1 schema).
 */
data class TextbookChunk(
    val chunkId: String,
    val chapter: String,
    val text: String,
    val section: String = "",
    val headingPath: String = "",
    val page: Int = 0,
    val contentLanguage: String = "en"
)

/**
 * Pack-level metadata stored in the SQLite `meta` table.
 */
data class PackMetadata(
    val packId: String,
    val version: String,
    val embedderId: String,
    val chunkingVersion: String = "1",
    val schemaVersion: String = "1"
)

/**
 * Glossary entry stored in the SQLite `glossary` table (supports any subject/language).
 */
data class GlossaryEntry(
    val term: String,
    val language: String,
    val meaningEn: String,
    val chunkId: String = ""
)

/**
 * Contract for reading textbook chunks, glossary entries, and metadata from a subject pack.
 */
interface PackStore {

    suspend fun getMetadata(): PackMetadata?

    suspend fun getChunk(
        chunkId: String
    ): TextbookChunk?

    suspend fun getChunks(
        chunkIds: List<String>
    ): List<TextbookChunk>

    suspend fun searchGlossary(
        query: String,
        limit: Int = 3
    ): List<GlossaryEntry> = emptyList()
}
