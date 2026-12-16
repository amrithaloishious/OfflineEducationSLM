package answer

import contracts.ScoredChunk

object ContextBuilder {
    /** Remove duplicate chunk IDs, then keep chunks while they fit the token budget (always keep the first). */
    fun fit(chunks: List<ScoredChunk>, budget: Int, countTokens: (String) -> Int): List<ScoredChunk> {
        val out = mutableListOf<ScoredChunk>()
        var used = 0
        for (c in chunks.distinctBy { it.chunkId }) {
            val cost = countTokens(c.text) + countTokens(c.headingPath) + 5
            if (out.isNotEmpty() && used + cost > budget) break
            out += c
            used += cost
        }
        return out
    }
}
