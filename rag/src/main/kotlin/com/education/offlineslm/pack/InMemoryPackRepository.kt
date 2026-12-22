package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Pure-JVM in-memory [PackRepository] for unit tests and fixture packs.
 * Pre-indexes stemmed Tamil & English tokens once at construction so keyword lookups
 * meet the cold latency budget.
 */
class InMemoryPackRepository(
    override val meta: PackMeta,
    private val chunks: List<PackChunk> = emptyList(),
    private val lessons: List<LessonRecord> = emptyList(),
    private val glossaryEntries: List<GlossaryEntry> = emptyList(),
    synonymPairs: List<Pair<String, String>> = emptyList(),
    override val validationReport: PackValidationReport = PackValidationReport(),
    override val isLegacyAdapted: Boolean = false,
    override val vectorStore: PackVectorStore? = null,
    defaultConfig: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
) : PackRepository {

    private val chunksById = chunks.associateBy { it.chunkId }
    private val lessonsById = lessons.associateBy { it.lessonId }
    private val glossaryById = glossaryEntries.associateBy { it.entryId }

    // Pre-built stemmed index computed once at pack load (avoiding per-query tokenization overhead).
    private val defaultCorpus: PreindexedCorpus = TamilKeywordSearch.buildPreindexedCorpus(chunks, defaultConfig)

    @Volatile
    private var customCorpus: PreindexedCorpus? = null

    private fun corpusFor(config: PipelineConfig.TamilLookupConfig): PreindexedCorpus {
        val key = config.tamilSuffixes to config.minStemLength
        if (key == defaultCorpus.suffixKey) return defaultCorpus
        customCorpus?.let { if (it.suffixKey == key) return it }
        return TamilKeywordSearch.buildPreindexedCorpus(chunks, config).also { customCorpus = it }
    }

    // Normalized exact term -> glossary entries (preserves order, allows ambiguous multiple entries).
    private val exactIndex: Map<String, List<GlossaryEntry>> = buildMap<String, MutableList<GlossaryEntry>> {
        for (entry in glossaryEntries) {
            val key = TamilKeywordSearch.normalize(entry.term)
            getOrPut(key) { mutableListOf() }.add(entry)
        }
    }

    // Normalized synonym -> SynonymHit list (explicit pairs + entry.synonyms + reverse lookup).
    private val synonymIndex: Map<String, List<SynonymHit>> = buildMap<String, MutableList<SynonymHit>> {
        for (entry in glossaryEntries) {
            for (syn in entry.synonyms) {
                val synKey = TamilKeywordSearch.normalize(syn)
                if (synKey.isNotEmpty()) {
                    val list = getOrPut(synKey) { mutableListOf() }
                    if (list.none { it.entry.entryId == entry.entryId }) {
                        list += SynonymHit(synonym = syn, entry = entry, isReverse = true)
                    }
                }
            }
        }
        for ((syn, entryId) in synonymPairs) {
            val entry = glossaryById[entryId] ?: continue
            val synKey = TamilKeywordSearch.normalize(syn)
            if (synKey.isEmpty()) continue
            val isReverse = synKey != TamilKeywordSearch.normalize(entry.term)
            val list = getOrPut(synKey) { mutableListOf() }
            if (list.none { it.entry.entryId == entry.entryId }) {
                list += SynonymHit(synonym = syn, entry = entry, isReverse = isReverse)
            }
        }
    }

    override fun getLessonById(lessonId: String): LessonRecord? = lessonsById[lessonId]

    override fun getAllLessons(): List<LessonRecord> = lessons

    override fun getAllChunks(): List<PackChunk> = chunks

    override fun getAllGlossaryEntries(): List<GlossaryEntry> = glossaryEntries

    override fun searchLessonsByTitle(
        query: String,
        config: PipelineConfig.TamilLookupConfig,
    ): List<LessonMatchHit> {
        return LessonTitleMatcher.match(query, lessons, config)
    }

    override fun lookupGlossaryExact(term: String): List<GlossaryEntry> {
        val key = TamilKeywordSearch.normalize(term)
        return exactIndex[key].orEmpty()
    }

    override fun lookupGlossarySynonyms(term: String): List<SynonymHit> {
        val key = TamilKeywordSearch.normalize(term)
        return synonymIndex[key].orEmpty()
    }

    override fun searchChunks(
        query: String,
        chunkTypes: Set<ChunkType>,
        limit: Int,
        config: PipelineConfig.TamilLookupConfig,
    ): List<KeywordSearchHit> {
        return TamilKeywordSearch.searchPreindexed(
            query = query,
            corpus = corpusFor(config),
            chunkTypes = chunkTypes,
            field = KeywordSearchField.COMBINED,
            limit = limit,
            config = config,
        )
    }

    override fun searchPreindexedField(
        query: String,
        chunkTypes: Set<ChunkType>,
        field: KeywordSearchField,
        limit: Int,
        config: PipelineConfig.TamilLookupConfig,
        minScoreOverride: Double,
        preExtractedTerms: List<String>?,
    ): List<KeywordSearchHit> {
        return TamilKeywordSearch.searchPreindexed(
            query = query,
            corpus = corpusFor(config),
            chunkTypes = chunkTypes,
            field = field,
            limit = limit,
            config = config,
            minScoreOverride = minScoreOverride,
            preExtractedTerms = preExtractedTerms,
        )
    }

    override fun getChunkById(chunkId: String): PackChunk? = chunksById[chunkId]
}

/**
 * Shared pure-Kotlin lesson title matcher used by both [InMemoryPackRepository]
 * and `SqlitePackRepository`.
 * Handles quoted titles (e.g. `‘காற்றே வா’`, `'Annai Mozhiye'`), Tamil/English titles,
 * and config-defined match threshold.
 */
object LessonTitleMatcher {
    private val QUOTED_TITLE_REGEX = Regex("[‘'\"“]([^‘'\"”]{2,80})[’'\"”]")

    fun match(
        query: String,
        lessons: List<LessonRecord>,
        config: PipelineConfig.TamilLookupConfig,
    ): List<LessonMatchHit> {
        if (lessons.isEmpty() || query.isBlank()) return emptyList()
        val normQuery = TamilKeywordSearch.normalize(query)
        val quotedPhrases = QUOTED_TITLE_REGEX.findAll(query)
            .map { TamilKeywordSearch.normalize(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .toList()

        val queryTokens = TamilKeywordSearch.tokenize(query, config, dropStopWords = false)
            .filter { it !in config.lessonTitleStopWordsTa && it !in config.lessonTitleStopWordsEn }
            .map { TamilKeywordSearch.stemToken(it, config) }
            .toSet()

        val hits = mutableListOf<LessonMatchHit>()
        for (lesson in lessons) {
            val candidates = listOf(lesson.titleTa, lesson.titleEn).filter { it.isNotBlank() }
            var bestScore = 0.0
            var bestTitle = ""

            for (rawTitle in candidates) {
                val normTitle = TamilKeywordSearch.normalize(rawTitle)
                if (normTitle.isEmpty()) continue

                // 1. Exact quoted match -> strongest score
                val quotedExact = quotedPhrases.any { q ->
                    q == normTitle || (q.length >= 4 && (normTitle.contains(q) || q.contains(normTitle)))
                }
                if (quotedExact) {
                    if (1.0 > bestScore) {
                        bestScore = 1.0
                        bestTitle = rawTitle
                    }
                    continue
                }

                // 2. Direct substring match inside query (ignore tiny generic titles)
                if (normTitle.length >= 4 && normQuery.contains(normTitle)) {
                    val s = 0.95
                    if (s > bestScore) {
                        bestScore = s
                        bestTitle = rawTitle
                    }
                    continue
                }

                // 3. Stemmed token overlap against lesson title tokens
                val titleTokens = TamilKeywordSearch.tokenize(rawTitle, config, dropStopWords = false)
                    .filter { it !in config.lessonTitleStopWordsTa && it !in config.lessonTitleStopWordsEn }
                    .map { TamilKeywordSearch.stemToken(it, config) }
                    .toSet()
                if (titleTokens.isNotEmpty() && queryTokens.isNotEmpty()) {
                    val overlap = titleTokens.count { it in queryTokens }
                    val score = overlap.toDouble() / titleTokens.size.toDouble()
                    if (score > bestScore) {
                        bestScore = score
                        bestTitle = rawTitle
                    }
                }
            }

            if (bestScore >= config.lessonTitleMatchThreshold) {
                hits += LessonMatchHit(lesson = lesson, score = bestScore, matchedTitle = bestTitle)
            }
        }
        return hits.sortedByDescending { it.score }
    }
}
