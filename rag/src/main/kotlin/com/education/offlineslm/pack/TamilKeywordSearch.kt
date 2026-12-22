package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PipelineConfig
import java.text.Normalizer
import kotlin.math.ln

/**
 * Selects which pre-indexed field representation is scored by BM25.
 */
enum class KeywordSearchField {
    /** Full text + headingPath + titleEn + summaryEn (used by Tamil definition keyword fallback & general search). */
    COMBINED,

    /** Tamil/native chunk body + headingPath (used by Concept keyword lane for Tamil spans). */
    TAMIL_TEXT,

    /** English bridge fields (`titleEn + summaryEn`, plus `text` for English chunks when `contentLanguage == "en"`). */
    ENGLISH_FIELDS,
}

data class SentenceWithStems(
    val sentence: String,
    val stems: Set<String>,
)

data class PreindexedChunk(
    val chunk: PackChunk,
    val combinedStemCount: Int,
    val combinedFreq: Map<String, Int>,
    val tamilStemCount: Int,
    val tamilFreq: Map<String, Int>,
    val englishStemCount: Int,
    val englishFreq: Map<String, Int>,
    val sentences: List<SentenceWithStems>,
)

class PreindexedCorpus(
    val suffixKey: Pair<List<String>, Int>,
    val docs: List<PreindexedChunk>,
)

/**
 * Pure-Kotlin Tamil-aware keyword search with:
 * - NFC Unicode normalization (preserving ZWJ/ZWNJ for Tamil shaping)
 * - Punctuation stripping
 * - Light suffix-stripping driven by [PipelineConfig.TamilLookupConfig.tamilSuffixes]
 *   (applied consistently to both indexed text and queries)
 * - One-time pack-load pre-indexing ([buildPreindexedCorpus]) so cold queries meet latency budgets
 * - BM25 scoring over pre-indexed stemmed frequencies
 * - Best matching sentence extraction
 */
object TamilKeywordSearch {

    private val SENTENCE_SPLIT = Regex("(?<=[.?!।;])\\s+|\\n+")

    fun normalize(raw: String): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val sb = StringBuilder(nfc.length)
        var i = 0
        while (i < nfc.length) {
            val cp = nfc.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == 0x200C || cp == 0x200D -> sb.appendCodePoint(cp)
                cp == 0x200B || cp == 0xFEFF || cp == 0x2060 -> {}
                else -> sb.appendCodePoint(cp)
            }
        }
        return sb.toString().lowercase().trim()
    }

    /**
     * Tokenizes [raw] into NFC normalized, punctuation-stripped words without stop-words.
     */
    fun tokenize(
        raw: String,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
        dropStopWords: Boolean = true,
    ): List<String> {
        val norm = normalize(raw)
        if (norm.isEmpty()) return emptyList()

        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < norm.length) {
            val cp = norm.codePointAt(i)
            i += Character.charCount(cp)
            if (isWordCodePoint(cp)) {
                cur.appendCodePoint(cp)
            } else if (cur.isNotEmpty()) {
                val tok = cur.toString().trim('\u200C', '\u200D')
                if (tok.isNotEmpty() && (!dropStopWords || !isStopWord(tok, config))) {
                    tokens += tok
                }
                cur.setLength(0)
            }
        }
        if (cur.isNotEmpty()) {
            val tok = cur.toString().trim('\u200C', '\u200D')
            if (tok.isNotEmpty() && (!dropStopWords || !isStopWord(tok, config))) {
                tokens += tok
            }
        }
        return tokens
    }

    /**
     * Applies light longest-first suffix stripping from [config] while guarding [minStemLength].
     * Works identically on both index tokens and query tokens.
     */
    fun stemToken(
        token: String,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): String = stemTokenWithSortedSuffixes(token, getSortedSuffixes(config), config.minStemLength)

    private fun stemTokenWithSortedSuffixes(
        token: String,
        sortedSuffixes: List<String>,
        minStemLength: Int,
    ): String {
        val norm = normalize(token)
        if (norm.isEmpty()) return norm
        // Keep purely ASCII short tokens unchanged (only strip simple English plural -s if long enough).
        val hasTamil = norm.any { it.code in 0x0B80..0x0BFF }
        if (!hasTamil) {
            return if (norm.length > 4 && norm.endsWith("es")) {
                norm.dropLast(2)
            } else if (norm.length > 3 && norm.endsWith("s") && !norm.endsWith("ss")) {
                norm.dropLast(1)
            } else {
                norm
            }
        }

        for (suffix in sortedSuffixes) {
            if (norm.endsWith(suffix)) {
                val candidate = norm.removeSuffix(suffix)
                val cpLen = candidate.codePointCount(0, candidate.length)
                if (cpLen >= minStemLength && !candidate.endsWith('\u0BCD')) {
                    return candidate
                }
                // If stripping left a trailing virama (e.g., மரத் from மரத்தில்), trim virama only if long enough.
                if (cpLen >= minStemLength + 1 && candidate.endsWith('\u0BCD')) {
                    return candidate.dropLast(1)
                }
            }
        }
        return norm
    }

    @Volatile
    private var cachedSuffixSource: List<String>? = null

    @Volatile
    private var cachedSuffixSorted: List<String> = emptyList()

    private fun getSortedSuffixes(config: PipelineConfig.TamilLookupConfig): List<String> {
        val src = config.tamilSuffixes
        if (src !== cachedSuffixSource) {
            cachedSuffixSorted = src.sortedByDescending { it.length }
            cachedSuffixSource = src
        }
        return cachedSuffixSorted
    }

    fun tokenizeAndStem(
        raw: String,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
        dropStopWords: Boolean = true,
    ): List<String> {
        val sorted = getSortedSuffixes(config)
        return tokenize(raw, config, dropStopWords).map {
            stemTokenWithSortedSuffixes(it, sorted, config.minStemLength)
        }
    }

    /**
     * Pre-computes stemmed token frequencies and sentence stems once per pack load.
     */
    fun buildPreindexedCorpus(
        chunks: List<PackChunk>,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): PreindexedCorpus {
        val sorted = getSortedSuffixes(config)
        val docs = chunks.map { chunk ->
            val combinedText = buildString {
                append(chunk.text)
                if (chunk.headingPath.isNotBlank()) append(' ').append(chunk.headingPath)
                if (chunk.titleEn.isNotBlank()) append(' ').append(chunk.titleEn)
                if (chunk.summaryEn.isNotBlank()) append(' ').append(chunk.summaryEn)
            }
            val combinedStems = tokenize(combinedText, config, dropStopWords = false).map {
                stemTokenWithSortedSuffixes(it, sorted, config.minStemLength)
            }
            val combinedFreq = freqMap(combinedStems)

            val tamilRaw = buildString {
                append(chunk.text)
                if (chunk.headingPath.isNotBlank()) append(' ').append(chunk.headingPath)
            }
            val tamilStems = tokenize(tamilRaw, config, dropStopWords = false).map {
                stemTokenWithSortedSuffixes(it, sorted, config.minStemLength)
            }
            val tamilFreq = freqMap(tamilStems)

            val englishRaw = buildString {
                if (chunk.titleEn.isNotBlank()) append(chunk.titleEn).append(' ')
                if (chunk.summaryEn.isNotBlank()) append(chunk.summaryEn).append(' ')
                if (chunk.contentLanguage.equals("en", ignoreCase = true)) {
                    append(chunk.text)
                    if (chunk.headingPath.isNotBlank()) append(' ').append(chunk.headingPath)
                }
            }
            val englishStems = if (englishRaw.isBlank()) {
                emptyList()
            } else {
                tokenize(englishRaw, config, dropStopWords = false)
                    .filter { tok -> tok.any { it in 'a'..'z' || it in 'A'..'Z' || it.isDigit() } }
                    .map { stemTokenWithSortedSuffixes(it, sorted, config.minStemLength) }
            }
            val englishFreq = freqMap(englishStems)

            val rawSentences = chunk.text.split(SENTENCE_SPLIT)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf(chunk.text.trim()) }

            val sentences = rawSentences.map { sent ->
                val sStems = tokenize(sent, config, dropStopWords = false)
                    .map { stemTokenWithSortedSuffixes(it, sorted, config.minStemLength) }
                    .toSet()
                SentenceWithStems(sentence = sent, stems = sStems)
            }

            PreindexedChunk(
                chunk = chunk,
                combinedStemCount = combinedStems.size,
                combinedFreq = combinedFreq,
                tamilStemCount = tamilStems.size,
                tamilFreq = tamilFreq,
                englishStemCount = englishStems.size,
                englishFreq = englishFreq,
                sentences = sentences,
            )
        }
        return PreindexedCorpus(
            suffixKey = config.tamilSuffixes to config.minStemLength,
            docs = docs,
        )
    }

    private fun freqMap(stems: List<String>): Map<String, Int> {
        if (stems.isEmpty()) return emptyMap()
        val map = HashMap<String, Int>(stems.size)
        for (s in stems) {
            map[s] = (map[s] ?: 0) + 1
        }
        return map
    }

    /**
     * Runs BM25 keyword search across [chunks] using stemmed tokens on both index and query.
     */
    fun search(
        query: String,
        chunks: List<PackChunk>,
        limit: Int = 5,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): List<KeywordSearchHit> {
        if (chunks.isEmpty() || limit <= 0) return emptyList()
        val corpus = buildPreindexedCorpus(chunks, config)
        return searchPreindexed(
            query = query,
            corpus = corpus,
            chunkTypes = emptySet(),
            field = KeywordSearchField.COMBINED,
            limit = limit,
            config = config,
            minScoreOverride = config.minKeywordScore,
        )
    }

    /**
     * Fast BM25 search over an already-tokenized/stemmed [PreindexedCorpus].
     */
    fun searchPreindexed(
        query: String,
        corpus: PreindexedCorpus,
        chunkTypes: Set<ChunkType>,
        field: KeywordSearchField = KeywordSearchField.COMBINED,
        limit: Int = 5,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
        minScoreOverride: Double = config.minKeywordScore,
        preExtractedTerms: List<String>? = null,
    ): List<KeywordSearchHit> {
        if (corpus.docs.isEmpty() || limit <= 0) return emptyList()

        val sorted = getSortedSuffixes(config)
        val queryTokens = if (preExtractedTerms != null) {
            preExtractedTerms
                .flatMap { tokenize(it, config, dropStopWords = true).ifEmpty { tokenize(it, config, dropStopWords = false) } }
                .map { stemTokenWithSortedSuffixes(it, sorted, config.minStemLength) }
                .distinct()
        } else {
            val rawTokens = tokenize(query, config, dropStopWords = true)
            if (rawTokens.isNotEmpty()) {
                rawTokens.map { stemTokenWithSortedSuffixes(it, sorted, config.minStemLength) }.distinct()
            } else {
                tokenize(query, config, dropStopWords = false)
                    .map { stemTokenWithSortedSuffixes(it, sorted, config.minStemLength) }
                    .distinct()
            }
        }
        if (queryTokens.isEmpty()) return emptyList()

        val filteredDocs = if (chunkTypes.isEmpty()) {
            corpus.docs
        } else {
            corpus.docs.filter { it.chunk.chunkType in chunkTypes }
        }
        if (filteredDocs.isEmpty()) return emptyList()

        // Count active non-empty documents for the requested field so empty fields don't distort avgDl or divide by 0.
        var totalStemLen = 0L
        var nonEmptyDocs = 0
        for (doc in filteredDocs) {
            val len = when (field) {
                KeywordSearchField.COMBINED -> doc.combinedStemCount
                KeywordSearchField.TAMIL_TEXT -> doc.tamilStemCount
                KeywordSearchField.ENGLISH_FIELDS -> doc.englishStemCount
            }
            if (len > 0) {
                totalStemLen += len
                nonEmptyDocs++
            }
        }
        if (nonEmptyDocs == 0) return emptyList()

        val n = nonEmptyDocs.toDouble()
        val avgDl = (totalStemLen.toDouble() / n).coerceAtLeast(1.0)
        val df = HashMap<String, Int>(queryTokens.size)
        for (qt in queryTokens) {
            var count = 0
            for (doc in filteredDocs) {
                val tf = when (field) {
                    KeywordSearchField.COMBINED -> doc.combinedFreq[qt] ?: 0
                    KeywordSearchField.TAMIL_TEXT -> doc.tamilFreq[qt] ?: 0
                    KeywordSearchField.ENGLISH_FIELDS -> doc.englishFreq[qt] ?: 0
                }
                if (tf > 0) count++
            }
            df[qt] = count
        }

        val k1 = config.bm25K1
        val b = config.bm25B
        val querySet = queryTokens.toSet()
        val hits = mutableListOf<KeywordSearchHit>()

        for (doc in filteredDocs) {
            val stemCount = when (field) {
                KeywordSearchField.COMBINED -> doc.combinedStemCount
                KeywordSearchField.TAMIL_TEXT -> doc.tamilStemCount
                KeywordSearchField.ENGLISH_FIELDS -> doc.englishStemCount
            }
            if (stemCount == 0) continue

            val freq = when (field) {
                KeywordSearchField.COMBINED -> doc.combinedFreq
                KeywordSearchField.TAMIL_TEXT -> doc.tamilFreq
                KeywordSearchField.ENGLISH_FIELDS -> doc.englishFreq
            }

            val dl = stemCount.toDouble().coerceAtLeast(1.0)
            var score = 0.0
            val matched = linkedSetOf<String>()

            for (qt in queryTokens) {
                val tf = freq[qt] ?: 0
                if (tf == 0) continue
                matched += qt
                val docFreq = df[qt] ?: 0
                val idf = ln(((n - docFreq + 0.5) / (docFreq + 0.5)) + 1.0)
                val denom = tf + k1 * (1.0 - b + b * (dl / avgDl))
                score += idf * ((tf * (k1 + 1.0)) / denom)
            }

            if (matched.isNotEmpty() && score >= minScoreOverride) {
                val bestSentence = extractBestSentenceFromPreindexed(doc, querySet)
                hits += KeywordSearchHit(
                    chunk = doc.chunk,
                    score = score,
                    bestSentence = bestSentence,
                    matchedTerms = matched,
                )
            }
        }

        return hits.sortedByDescending { it.score }.take(limit)
    }

    private fun extractBestSentenceFromPreindexed(
        doc: PreindexedChunk,
        querySet: Set<String>,
    ): String {
        val sentences = doc.sentences
        if (sentences.isEmpty()) return doc.chunk.text.trim()
        if (sentences.size == 1) return sentences[0].sentence

        var best = sentences[0].sentence
        var bestMatchCount = -1
        var bestRatio = -1.0

        for (item in sentences) {
            val matchCount = item.stems.count { it in querySet }
            val ratio = if (item.stems.isNotEmpty()) matchCount.toDouble() / item.stems.size else 0.0
            if (matchCount > bestMatchCount || (matchCount == bestMatchCount && ratio > bestRatio)) {
                best = item.sentence
                bestMatchCount = matchCount
                bestRatio = ratio
            }
        }
        return best
    }

    /**
     * Picks the single sentence from [chunkText] that contains the highest number of
     * matched stemmed query terms (breaking ties by exact stem density).
     */
    fun extractBestSentence(
        chunkText: String,
        stemmedQueryTerms: List<String>,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): String {
        val sentences = chunkText.split(SENTENCE_SPLIT)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return chunkText.trim()
        if (sentences.size == 1) return sentences[0]

        val querySet = stemmedQueryTerms.toSet()
        var best = sentences[0]
        var bestMatchCount = -1
        var bestRatio = -1.0

        for (sentence in sentences) {
            val stems = tokenizeAndStem(sentence, config, dropStopWords = false).toSet()
            val matchCount = stems.count { it in querySet }
            val ratio = if (stems.isNotEmpty()) matchCount.toDouble() / stems.size else 0.0
            if (matchCount > bestMatchCount || (matchCount == bestMatchCount && ratio > bestRatio)) {
                best = sentence
                bestMatchCount = matchCount
                bestRatio = ratio
            }
        }
        return best
    }

    private fun isStopWord(token: String, config: PipelineConfig.TamilLookupConfig): Boolean {
        return token in config.searchStopWordsTa || token in config.searchStopWordsEn
    }

    private fun isWordCodePoint(cp: Int): Boolean {
        // Keep ZWJ/ZWNJ inside words, ASCII letters/digits, Tamil block (including vowel signs & virama).
        if (cp == 0x200C || cp == 0x200D) return true
        if (cp in 0x0B80..0x0BFF) return true
        if (Character.isLetterOrDigit(cp)) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }
}
