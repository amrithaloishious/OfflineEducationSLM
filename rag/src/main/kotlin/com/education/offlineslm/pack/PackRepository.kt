package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Pure-Kotlin v3 pack repository abstraction.
 * Implemented by [InMemoryPackRepository] (JVM tests) and `SqlitePackRepository` (`:adapter-sqlite`).
 */
interface PackRepository {
    val meta: PackMeta
    val validationReport: PackValidationReport
    val isLegacyAdapted: Boolean
    val vectorStore: PackVectorStore? get() = null

    fun getLessonById(lessonId: String): LessonRecord?
    fun getAllLessons(): List<LessonRecord>
    fun getAllChunks(): List<PackChunk> = emptyList()
    fun getAllGlossaryEntries(): List<GlossaryEntry> = emptyList()

    fun searchLessonsByTitle(
        query: String,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): List<LessonMatchHit>

    fun lookupGlossaryExact(term: String): List<GlossaryEntry>
    fun lookupGlossarySynonyms(term: String): List<SynonymHit>

    fun searchChunks(
        query: String,
        chunkTypes: Set<ChunkType>,
        limit: Int = 5,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): List<KeywordSearchHit>

    fun searchPreindexedField(
        query: String,
        chunkTypes: Set<ChunkType>,
        field: KeywordSearchField,
        limit: Int = 12,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
        minScoreOverride: Double = config.minKeywordScore,
        preExtractedTerms: List<String>? = null,
    ): List<KeywordSearchHit> = emptyList()

    fun getChunkById(chunkId: String): PackChunk?
}
