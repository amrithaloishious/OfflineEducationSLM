package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.Citation
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.SimilarExamplesProvider

/**
 * Part D: Replaces Phase 2 stub with deterministic keyword search over `chunk_type = example`
 * in the installed Math pack (retrieval only, no model).
 *
 * Returns empty list when no Math pack is installed/available.
 */
class KeywordSimilarExamplesProvider(
    private val mathRepositoryProvider: () -> PackRepository?,
    private val config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
) : SimilarExamplesProvider {

    override fun findSimilar(question: String, limit: Int): List<Citation> {
        val repo = mathRepositoryProvider() ?: return emptyList()
        val effectiveLimit = limit.coerceAtLeast(0).coerceAtMost(config.maxSimilarExamples)
        if (effectiveLimit == 0) return emptyList()

        val hits = repo.searchChunks(
            query = question,
            chunkTypes = setOf(ChunkType.EXAMPLE),
            limit = effectiveLimit,
            config = config,
        )
        return hits.map { hit ->
            val lesson = hit.chunk.lessonId?.let { repo.getLessonById(it) }
            val baseCitation = CitationBuilder.fromChunk(repo.meta, hit.chunk, lesson)
            val snippet = hit.bestSentence.replace(Regex("\\s+"), " ").trim().take(120)
            val text = if (snippet.isNotBlank()) "${baseCitation.text}: $snippet" else baseCitation.text
            Citation(text = text)
        }
    }
}
