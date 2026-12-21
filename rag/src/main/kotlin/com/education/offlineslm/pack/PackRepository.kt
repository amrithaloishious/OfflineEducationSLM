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

    fun getLessonById(lessonId: String): LessonRecord?
    fun getAllLessons(): List<LessonRecord>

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

    fun getChunkById(chunkId: String): PackChunk?
}
