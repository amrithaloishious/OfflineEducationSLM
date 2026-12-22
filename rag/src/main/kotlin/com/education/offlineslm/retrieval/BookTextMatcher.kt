package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.CitationBuilder
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.BookPassage
import com.education.offlineslm.pipeline.Citation
import com.education.offlineslm.pipeline.PipelineConfig
import java.text.Normalizer

enum class BookMatchType { NONE, EXACT, NEAR }

data class BookMatchResult(
    val matchType: BookMatchType,
    val score: Double,
    val chunk: PackChunk?,
    val citation: Citation?,
    val verbatimBody: String = "",
    val passage: BookPassage? = null,
    val isExerciseOnly: Boolean = false,
) {
    companion object {
        val NONE = BookMatchResult(BookMatchType.NONE, 0.0, null, null)
    }
}

/**
 * Matches queries that copy a sentence/problem directly from the active textbook pack.
 * Runs after ResourceChecker and before Intent Routing.
 *
 * Pure Kotlin, zero Android imports.
 */
object BookTextMatcher {

    private val TRAILING_TAMIL_PAGE_RE = Regex("\\s*\\((?:பக்கங்கள்|பக்கம்)\\s*[^)]*\\)\\s*$")
    private val PUNCT_RE = Regex("[\\p{Punct}‘’“”–—•|]+")
    private val MULTI_SPACE_RE = Regex("\\s+")

    fun normalizeForMatch(raw: String): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val withoutPage = TRAILING_TAMIL_PAGE_RE.replace(nfc.trim(), "")
        val sb = StringBuilder(withoutPage.length)
        var i = 0
        while (i < withoutPage.length) {
            val cp = withoutPage.codePointAt(i)
            i += Character.charCount(cp)
            val digit = Character.digit(cp, 10)
            when {
                digit >= 0 -> sb.append(digit)
                Character.isWhitespace(cp) -> sb.append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
            .lowercase()
            .replace(PUNCT_RE, " ")
            .replace(MULTI_SPACE_RE, " ")
            .trim()
    }

    fun match(
        question: String,
        repository: PackRepository?,
        config: PipelineConfig = PipelineConfig.DEFAULT,
    ): BookMatchResult {
        if (repository == null) return BookMatchResult.NONE
        val cfg = config.bookMatch
        val normQuery = normalizeForMatch(question)
        if (normQuery.length < cfg.minChars) return BookMatchResult.NONE
        val queryTokens = normQuery.split(' ').filter { it.isNotEmpty() }
        if (queryTokens.size < cfg.minTokens) return BookMatchResult.NONE
        // Must contain at least one letter (avoid hijacking pure math/numbers)
        if (normQuery.none { it.isLetter() }) return BookMatchResult.NONE

        val allTypes = ChunkType.entries.toSet()
        val ftsHits = repository.searchChunks(
            query = normQuery,
            chunkTypes = allTypes,
            limit = cfg.candidateLimit,
            config = config.tamilLookup,
        ).map { it.chunk }

        val candidates = if (ftsHits.isNotEmpty()) ftsHits else repository.getAllChunks()
        if (candidates.isEmpty()) return BookMatchResult.NONE

        var bestType = BookMatchType.NONE
        var bestScore = 0.0
        var bestChunk: PackChunk? = null
        var bestMatchedSentence = ""

        val queryTokenSet = queryTokens.toSet()

        for (chunk in candidates) {
            val normChunk = normalizeForMatch(chunk.text)
            if (normChunk.isEmpty()) continue

            if (normQuery in normChunk) {
                val matchedSent = findMatchingSentence(chunk.text, normQuery, queryTokenSet)
                bestType = BookMatchType.EXACT
                bestScore = 1.0
                bestChunk = chunk
                bestMatchedSentence = matchedSent
                break
            }

            // Near-exact: compare against each sentence or line
            val units = (BestSentenceSelector.splitSentences(chunk.text) + chunk.text.lines())
                .map { it.trim() }
                .filter { it.length >= cfg.minChars }
                .distinct()

            for (unit in units) {
                val unitNorm = normalizeForMatch(unit)
                val unitTokens = unitNorm.split(' ').filter { it.isNotEmpty() }.toSet()
                if (unitTokens.size < cfg.minTokens) continue
                val overlap = queryTokenSet.intersect(unitTokens).size
                val jaccard = overlap.toDouble() / queryTokenSet.union(unitTokens).size.toDouble()
                val containRatio = overlap.toDouble() / queryTokenSet.size.toDouble()
                val sim = maxOf(jaccard, containRatio * 0.95)
                if (sim >= cfg.nearMatchMinSimilarity && sim > bestScore) {
                    bestType = BookMatchType.NEAR
                    bestScore = sim
                    bestChunk = chunk
                    bestMatchedSentence = unit
                }
            }
        }

        val hitChunk = bestChunk ?: return BookMatchResult.NONE
        val lesson = hitChunk.lessonId?.let { repository.getLessonById(it) }
        val citation = CitationBuilder.fromChunk(repository.meta, hitChunk, lesson)
        val isExercise = hitChunk.chunkType == ChunkType.EXERCISE ||
            ConceptContextBuilder.isExerciseOnlyChunk(hitChunk, config.retrieval)

        if (isExercise) {
            return BookMatchResult(
                matchType = bestType,
                score = bestScore,
                chunk = hitChunk,
                citation = citation,
                isExerciseOnly = true,
            )
        }

        // Expand worked solution across neighbour chunks
        val expanded = NeighbourExpander.expand(hitChunk, repository, cfg.neighbourExpansionMaxChunks)
        val verbatim = extractFromMatchedSentence(expanded, bestMatchedSentence)
        val passage = BookPassage(
            snippet = verbatim,
            fullText = expanded,
            bestSentence = bestMatchedSentence,
            citation = citation,
        )
        return BookMatchResult(
            matchType = bestType,
            score = bestScore,
            chunk = hitChunk,
            citation = citation,
            verbatimBody = verbatim,
            passage = passage,
            isExerciseOnly = false,
        )
    }

    private fun findMatchingSentence(chunkText: String, normQuery: String, queryTokens: Set<String>): String {
        val sentences = BestSentenceSelector.splitSentences(chunkText)
        for (s in sentences) {
            if (normQuery in normalizeForMatch(s)) return s
        }
        return sentences.maxByOrNull { s ->
            val st = normalizeForMatch(s).split(' ').toSet()
            queryTokens.intersect(st).size
        } ?: chunkText.trim()
    }

    private fun extractFromMatchedSentence(expanded: String, matchedSentence: String): String {
        if (matchedSentence.isBlank()) return expanded
        val idx = expanded.indexOf(matchedSentence)
        return if (idx >= 0) expanded.substring(idx).trim() else expanded
    }
}
