package com.education.offlineslm.rag

import com.education.offlineslm.contracts.RetrievalResult
import com.education.offlineslm.contracts.Retriever
import com.education.offlineslm.contracts.ScoredChunk
import java.io.File

/**
 * Placeholder [Retriever] used before SQLite packs and adapters are wired.
 *
 * Points to a local [packDirectory] (e.g., `pack-builder/output`) so pack file
 * resolution can be tested early, while returning canned [ScoredChunk]s when
 * no pack file is present yet.
 */
class StubRetriever(
    private val packDirectory: File = File("pack-builder/output")
) : Retriever {

    override suspend fun retrieve(
        query: String,
        packId: String,
        limit: Int
    ): RetrievalResult {
        val packFile = File(packDirectory, "$packId.sqlite")
        val sourceNote = if (packFile.exists()) packFile.path else "placeholder://$packId"

        val sampleChunks = listOf(
            ScoredChunk(
                chunkId = "${packId}_c01_s01",
                text = "Placeholder passage from $sourceNote for query: \"$query\"",
                chapter = "Chapter 1",
                headingPath = "Chapter 1 > Introduction",
                page = 1,
                contentLanguage = if (packId.contains("ta", ignoreCase = true)) "ta" else "en",
                keywordScore = 1.0f,
                vectorScore = 0.85f,
                rrfScore = 0.032f
            )
        ).take(limit)

        return RetrievalResult(
            chunks = sampleChunks,
            passedGate = sampleChunks.isNotEmpty(),
            queryLanguage = "en",
            isCrossLanguage = false
        )
    }
}
