package com.education.offlineslm.tamil

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.CitationBuilder
import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pack.TamilKeywordSearch
import com.education.offlineslm.pipeline.AnswerCard
import com.education.offlineslm.pipeline.Citation
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.TamilLookupOutput

/**
 * Page 3 Path A: Deterministic Tamil definition & synonym lookup (no model).
 *
 * Resolution order per extracted term:
 * 1. Exact glossary match
 * 2. Synonym index match (including reverse lookup, e.g., `கழனி -> வயல்` or `வயல் -> கழனி`)
 * 3. Keyword search in `concept` & `example` chunks -> best containing sentence verbatim
 * 4. Else `NOT_COVERED` ("This information is not in this book.")
 *
 * Zero internal IDs are placed in student-facing [AnswerCard]. Entry/chunk IDs are returned
 * only inside [TamilLookupOutput.matchedEntryKeys] for `DebugTrace`.
 */
object TamilDefinitionRoute {

    private val QUOTED_TERM_REGEX = Regex("[‘'\"“]([^‘'\"”]{1,60})[’'\"”]")

    fun run(
        question: String,
        repository: PackRepository,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): TamilLookupOutput {
        val startNanos = System.nanoTime()
        val terms = extractTerms(question, config)
        val matchedKeys = mutableListOf<String>()
        val usedLanes = linkedSetOf<String>()
        val blocks = mutableListOf<String>()
        val citations = mutableListOf<Citation>()

        for (term in terms) {
            val exactHits = lookupExactWithStemFallback(term, repository, config)
            if (exactHits.isNotEmpty()) {
                usedLanes += "exact"
                matchedKeys += exactHits.map { it.entryId }
                blocks += formatGlossaryEntries(term, exactHits, repository)
                for (entry in exactHits) {
                    val lesson = entry.lessonId?.let { repository.getLessonById(it) }
                    citations += CitationBuilder.fromGlossary(repository.meta, entry, lesson)
                }
                continue
            }

            val synHits = lookupSynonymWithStemFallback(term, repository, config)
            if (synHits.isNotEmpty()) {
                val lane = if (synHits.any { it.isReverse }) "reverse" else "synonym"
                usedLanes += lane
                val entries = synHits.map { it.entry }.distinctBy { it.entryId }
                matchedKeys += entries.map { it.entryId }
                blocks += formatGlossaryEntries(term, entries, repository, viaSynonym = true)
                for (entry in entries) {
                    val lesson = entry.lessonId?.let { repository.getLessonById(it) }
                    citations += CitationBuilder.fromGlossary(repository.meta, entry, lesson)
                }
                continue
            }
        }

        if (blocks.isNotEmpty()) {
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            val lane = when {
                usedLanes.size == 1 -> usedLanes.first()
                else -> usedLanes.joinToString("+")
            }
            return TamilLookupOutput(
                answerCard = AnswerCard(
                    body = blocks.joinToString("\n\n"),
                    steps = emptyList(),
                    citations = citations.distinctBy { it.text },
                    fallbackReason = null,
                    tryAnywayAvailable = false,
                ),
                lookupLane = lane,
                matchedEntryKeys = matchedKeys.distinct(),
                fallThroughToConcept = false,
                lookupMs = elapsedMs,
            )
        }

        // Fallback: keyword search over concept & example chunks -> best containing sentence verbatim
        val searchQuery = if (terms.isNotEmpty()) terms.joinToString(" ") else question
        val chunkHits = repository.searchChunks(
            query = searchQuery,
            chunkTypes = setOf(ChunkType.CONCEPT, ChunkType.EXAMPLE),
            limit = 1,
            config = config,
        )
        if (chunkHits.isNotEmpty()) {
            val hit = chunkHits.first()
            val lesson = hit.chunk.lessonId?.let { repository.getLessonById(it) }
            val citation = CitationBuilder.fromChunk(repository.meta, hit.chunk, lesson)
            val sel = com.education.offlineslm.retrieval.BestSentenceSelector.select(
                text = hit.chunk.text,
                queryTerms = terms.ifEmpty { listOf(question) },
                corpusTexts = chunkHits.map { it.chunk.text },
                isGeneric = true,
            )
            val headline = if (sel.score >= PipelineConfig.DEFAULT.retrieval.headlineMinScore) {
                sel.bestSentence
            } else {
                ""
            }
            val passage = com.education.offlineslm.pipeline.BookPassage(
                snippet = sel.windowSnippet.ifBlank { hit.chunk.text.trim() },
                fullText = hit.chunk.text.trim(),
                bestSentence = sel.bestSentence,
                citation = citation,
            )
            val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
            return TamilLookupOutput(
                answerCard = AnswerCard(
                    body = headline,
                    steps = emptyList(),
                    citations = listOf(citation),
                    passages = listOf(passage),
                    fallbackReason = null,
                    tryAnywayAvailable = false,
                ),
                lookupLane = "keyword",
                matchedEntryKeys = listOf(hit.chunk.chunkId),
                fallThroughToConcept = false,
                lookupMs = elapsedMs,
            )
        }

        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        return TamilLookupOutput(
            answerCard = AnswerCard(
                body = config.notCoveredMessage,
                steps = emptyList(),
                citations = emptyList(),
                fallbackReason = FallbackReason.NOT_COVERED,
                tryAnywayAvailable = false,
            ),
            lookupLane = "not_covered",
            matchedEntryKeys = emptyList(),
            fallThroughToConcept = true,
            lookupMs = elapsedMs,
        )
    }

    /**
     * Extracts target Tamil terms by preferring quoted terms first, otherwise stripping
     * configured question/noise words and punctuation.
     */
    fun extractTerms(
        question: String,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): List<String> {
        val quoted = QUOTED_TERM_REGEX.findAll(question)
            .map { TamilKeywordSearch.normalize(it.groupValues[1]) }
            .filter { it.isNotBlank() && it.any { ch -> ch.isLetterOrDigit() } }
            .distinct()
            .toList()
        if (quoted.isNotEmpty()) {
            return quoted
        }

        val stopWords = config.definitionStopWordsTa + config.definitionExtraNoiseWordsTa + config.searchStopWordsTa
        val tokens = TamilKeywordSearch.tokenize(question, config, dropStopWords = false)
        return tokens
            .filter { it.isNotBlank() && it !in stopWords }
            .distinct()
    }

    private fun lookupExactWithStemFallback(
        term: String,
        repository: PackRepository,
        config: PipelineConfig.TamilLookupConfig,
    ): List<GlossaryEntry> {
        val direct = repository.lookupGlossaryExact(term)
        if (direct.isNotEmpty()) return direct
        val stemmed = TamilKeywordSearch.stemToken(term, config)
        if (stemmed != term && stemmed.isNotBlank()) {
            return repository.lookupGlossaryExact(stemmed)
        }
        return emptyList()
    }

    private fun lookupSynonymWithStemFallback(
        term: String,
        repository: PackRepository,
        config: PipelineConfig.TamilLookupConfig,
    ) = repository.lookupGlossarySynonyms(term).ifEmpty {
        val stemmed = TamilKeywordSearch.stemToken(term, config)
        if (stemmed != term && stemmed.isNotBlank()) {
            repository.lookupGlossarySynonyms(stemmed)
        } else {
            emptyList()
        }
    }

    private fun formatGlossaryEntries(
        queriedTerm: String,
        entries: List<GlossaryEntry>,
        repository: PackRepository,
        viaSynonym: Boolean = false,
    ): String {
        val parts = entries.map { entry ->
            buildString {
                if (viaSynonym && TamilKeywordSearch.normalize(entry.term) != TamilKeywordSearch.normalize(queriedTerm)) {
                    append(queriedTerm).append(" → ").append(entry.term)
                } else {
                    append(entry.term)
                }
                if (entry.meaningTa.isNotBlank()) {
                    append(": ").append(entry.meaningTa)
                }
                if (entry.meaningEn.isNotBlank()) {
                    append(" (").append(entry.meaningEn).append(')')
                }
                if (entry.synonyms.isNotEmpty()) {
                    append("\nSynonyms: ").append(entry.synonyms.joinToString(", "))
                }
                val lesson = entry.lessonId?.let { repository.getLessonById(it) }
                val cite = CitationBuilder.fromGlossary(repository.meta, entry, lesson)
                append("\nSource: ").append(cite.text)
            }
        }
        return parts.joinToString("\n\n")
    }
}
