package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PipelineConfig
import java.text.Normalizer
import kotlin.math.ln

/**
 * Pure-Kotlin Tamil-aware keyword search with:
 * - NFC Unicode normalization (preserving ZWJ/ZWNJ for Tamil shaping)
 * - Punctuation stripping
 * - Light suffix-stripping driven by [PipelineConfig.TamilLookupConfig.tamilSuffixes]
 *   (applied consistently to both indexed text and queries)
 * - BM25 scoring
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
     * Runs BM25 keyword search across [chunks] using stemmed tokens on both index and query.
     */
    fun search(
        query: String,
        chunks: List<PackChunk>,
        limit: Int = 5,
        config: PipelineConfig.TamilLookupConfig = PipelineConfig.DEFAULT.tamilLookup,
    ): List<KeywordSearchHit> {
        if (chunks.isEmpty() || limit <= 0) return emptyList()
        val queryRawTokens = tokenize(query, config, dropStopWords = true)
        val queryTokens = if (queryRawTokens.isNotEmpty()) {
            queryRawTokens.map { stemToken(it, config) }.distinct()
        } else {
            tokenize(query, config, dropStopWords = false).map { stemToken(it, config) }.distinct()
        }
        if (queryTokens.isEmpty()) return emptyList()

        data class IndexedDoc(
            val chunk: PackChunk,
            val stems: List<String>,
            val freq: Map<String, Int>,
        )

        val docs = chunks.map { chunk ->
            val combined = buildString {
                append(chunk.text)
                if (chunk.headingPath.isNotBlank()) {
                    append(' ').append(chunk.headingPath)
                }
                if (chunk.titleEn.isNotBlank()) {
                    append(' ').append(chunk.titleEn)
                }
                if (chunk.summaryEn.isNotBlank()) {
                    append(' ').append(chunk.summaryEn)
                }
            }
            val stems = tokenizeAndStem(combined, config, dropStopWords = false)
            val freq = HashMap<String, Int>()
            for (s in stems) {
                freq[s] = (freq[s] ?: 0) + 1
            }
            IndexedDoc(chunk, stems, freq)
        }

        val n = docs.size.toDouble()
        val avgDl = (docs.sumOf { it.stems.size }.toDouble() / n).coerceAtLeast(1.0)
        val df = HashMap<String, Int>()
        for (qt in queryTokens) {
            df[qt] = docs.count { (it.freq[qt] ?: 0) > 0 }
        }

        val k1 = config.bm25K1
        val b = config.bm25B
        val hits = mutableListOf<KeywordSearchHit>()

        for (doc in docs) {
            val dl = doc.stems.size.toDouble().coerceAtLeast(1.0)
            var score = 0.0
            val matched = linkedSetOf<String>()

            for (qt in queryTokens) {
                val tf = doc.freq[qt] ?: 0
                if (tf == 0) continue
                matched += qt
                val docFreq = df[qt] ?: 0
                val idf = ln(((n - docFreq + 0.5) / (docFreq + 0.5)) + 1.0)
                val denom = tf + k1 * (1.0 - b + b * (dl / avgDl))
                score += idf * ((tf * (k1 + 1.0)) / denom)
            }

            if (matched.isNotEmpty() && score >= config.minKeywordScore) {
                val bestSentence = extractBestSentence(doc.chunk.text, queryTokens, config)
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
