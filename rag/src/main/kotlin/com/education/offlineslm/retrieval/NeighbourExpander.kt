package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Expands a chunk with its following neighbour chunk(s) in the same lesson/section
 * when the chunk is an example/QA or does not end on a sentence terminator.
 *
 * Note: v3 SQLite packs have no explicit `chunk_order` column, so chunks are ordered
 * deterministically by `(page, naturalChunkId)`.
 *
 * Pure Kotlin, zero Android imports.
 */
object NeighbourExpander {

    private val SENTENCE_END_CHARS = charArrayOf('.', '?', '!', '।')
    private val CHUNK_ID_NUM_RE = Regex("(\\d+)")

    fun endsOnSentenceTerminator(text: String): Boolean {
        val t = text.trimEnd()
        if (t.isEmpty()) return true
        return t.last() in SENTENCE_END_CHARS
    }

    fun expand(
        chunk: PackChunk,
        repository: PackRepository,
        maxExtraChunks: Int = PipelineConfig.DEFAULT.bookMatch.neighbourExpansionMaxChunks,
    ): String {
        val baseText = chunk.text.trim()
        if (maxExtraChunks <= 0) return baseText
        val shouldExpand = chunk.chunkType in setOf(ChunkType.EXAMPLE, ChunkType.QA) ||
            !endsOnSentenceTerminator(baseText)
        if (!shouldExpand) return baseText

        val allChunks = repository.getAllChunks()
        if (allChunks.isEmpty()) return baseText

        val sameGroup = allChunks.filter { other ->
            when {
                !chunk.lessonId.isNullOrBlank() -> other.lessonId == chunk.lessonId
                chunk.section.isNotBlank() -> other.chapter == chunk.chapter && other.section == chunk.section
                else -> other.chapter == chunk.chapter
            }
        }.sortedWith(compareBy<PackChunk> { it.page }.thenBy { naturalKey(it.chunkId) })

        val idx = sameGroup.indexOfFirst { it.chunkId == chunk.chunkId }
        if (idx < 0 || idx >= sameGroup.lastIndex) return baseText

        val sb = StringBuilder(baseText)
        var added = 0
        for (nextIdx in (idx + 1) until sameGroup.size) {
            if (added >= maxExtraChunks) break
            val next = sameGroup[nextIdx]
            if (next.chunkType == ChunkType.EXERCISE) break
            val nextText = BestSentenceSelector.trimMidWordStart(next.text)
            if (nextText.isBlank()) continue
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(nextText)
            added++
            if (endsOnSentenceTerminator(nextText) && chunk.chunkType !in setOf(ChunkType.EXAMPLE, ChunkType.QA)) {
                break
            }
        }
        return sb.toString()
    }

    private fun naturalKey(id: String): String =
        CHUNK_ID_NUM_RE.replace(id) { m -> m.groupValues[1].padStart(6, '0') }
}
