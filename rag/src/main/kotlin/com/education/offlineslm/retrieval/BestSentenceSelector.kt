package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.TamilKeywordSearch
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.QueryAnalysis
import kotlin.math.ln

data class BestSentenceResult(
    val bestSentence: String,
    val bestIndex: Int,
    val score: Double,
    val windowSnippet: String,
)

/**
 * Shared best-sentence selector used by extractive modes, passage windows, and headlines.
 * - IDF-weighted query-term overlap (including glossary expansions)
 * - Definition-pattern bonus (EN & TA)
 * - Specific-example / title penalty when the question is generic
 *
 * Pure Kotlin, zero Android imports.
 */
object BestSentenceSelector {

    private val GENERIC_QUESTION_RE = Regex(
        "^(?:what\\s+(?:is|are)|define|explain|meaning\\s+of|can\\s+.*\\s+be)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isGenericQuestion(question: String, analysis: QueryAnalysis): Boolean {
        val trimmed = question.trim()
        if (analysis.hasTamil && !analysis.hasDigits) {
            val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (tokens.size <= 4) return true
        }
        return GENERIC_QUESTION_RE.containsMatchIn(trimmed)
    }

    fun splitSentences(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < normalized.length) {
            val c = normalized[i]
            cur.append(c)
            val isNewline = c == '\n'
            val isSentenceEndPunct = c == '?' || c == '!' || c == '।' ||
                (c == '.' && !isDecimalOrAbbrev(normalized, i))
            if (isNewline || isSentenceEndPunct) {
                val s = cur.toString().trim()
                if (s.isNotEmpty()) out += s
                cur.setLength(0)
            }
            i++
        }
        val rem = cur.toString().trim()
        if (rem.isNotEmpty()) out += rem
        return out
    }

    private fun isDecimalOrAbbrev(s: String, dotIdx: Int): Boolean {
        val prev = if (dotIdx > 0) s[dotIdx - 1] else ' '
        val next = if (dotIdx + 1 < s.length) s[dotIdx + 1] else ' '
        if (prev.isDigit() && next.isDigit()) return true
        if (prev == 'p' || prev == 'P') return true
        return false
    }

    fun trimMidWordStart(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return trimmed
        val firstCp = trimmed.codePointAt(0)
        val type = Character.getType(firstCp)
        val startsBadly = (firstCp in 'a'.code..'z'.code) ||
            type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            firstCp in intArrayOf(','.code, '.'.code, ';'.code, ':'.code, ')'.code, ']'.code)
        if (!startsBadly) return trimmed

        val sentences = splitSentences(trimmed)
        return if (sentences.size >= 2) {
            sentences.drop(1).joinToString(" ").trim()
        } else {
            // Drop first broken token
            val idx = trimmed.indexOf(' ')
            if (idx > 0 && idx + 1 < trimmed.length) trimmed.substring(idx + 1).trim() else trimmed
        }
    }

    fun select(
        text: String,
        queryTerms: List<String>,
        corpusTexts: List<String> = emptyList(),
        isGeneric: Boolean = false,
        config: PipelineConfig = PipelineConfig.DEFAULT,
    ): BestSentenceResult {
        val sentences = splitSentences(text)
        if (sentences.isEmpty()) {
            return BestSentenceResult("", 0, 0.0, "")
        }

        val lookupCfg = config.tamilLookup
        val retrievalCfg = config.retrieval

        val stemmedQuery = queryTerms
            .flatMap { TamilKeywordSearch.tokenizeAndStem(it, lookupCfg, dropStopWords = true) }
            .distinct()
        val rawQueryLower = queryTerms.map { it.lowercase().trim() }.filter { it.length >= 2 }.distinct()

        // Compute IDF weights across corpusTexts (fallback to sentences of this chunk)
        val docs = if (corpusTexts.isNotEmpty()) corpusTexts else sentences
        val docCount = maxOf(1, docs.size)
        val docTokenSets = docs.map { d ->
            TamilKeywordSearch.tokenizeAndStem(d, lookupCfg, dropStopWords = true).toSet()
        }
        val idf = HashMap<String, Double>()
        for (term in stemmedQuery) {
            val df = docTokenSets.count { term in it }
            idf[term] = ln(1.0 + (docCount.toDouble() + 1.0) / (df.toDouble() + 1.0))
        }
        val totalIdf = idf.values.sum().takeIf { it > 0.0 } ?: 1.0

        var bestIdx = 0
        var bestScore = -1.0

        sentences.forEachIndexed { idx, sent ->
            val sentStems = TamilKeywordSearch.tokenizeAndStem(sent, lookupCfg, dropStopWords = true).toSet()
            val sentLower = sent.lowercase()

            // 1. IDF-weighted query-term overlap
            val matchedIdf = stemmedQuery.sumOf { term ->
                if (term in sentStems) (idf[term] ?: 1.0) else 0.0
            }
            var score = matchedIdf / totalIdf
            // Exact raw-phrase / exact-term bonus
            val rawHits = rawQueryLower.count { it in sentLower }
            if (rawHits > 0) {
                score += 0.15 * minOf(3, rawHits)
            }

            // 2. Definition pattern bonus
            val hasDefBonus = retrievalCfg.definitionBoostPatternsEn.any { it.lowercase() in sentLower } ||
                retrievalCfg.definitionBoostPatternsTa.any { it in sent }
            if (hasDefBonus) {
                score += 0.30
            }

            // 3. Specific example / poem / title penalty on generic questions
            if (isGeneric) {
                val hasExamplePenalty = retrievalCfg.specificExamplePenaltyPatterns.any {
                    it.lowercase() in sentLower || it in sent
                }
                val isNumberedLine = sent.trimStart().matches(Regex("^\\d+[.)]\\s+.*"))
                if (hasExamplePenalty || isNumberedLine) {
                    score -= 0.35
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }

        val radius = maxOf(0, retrievalCfg.passageWindowRadius)
        val from = maxOf(0, bestIdx - radius)
        val to = minOf(sentences.lastIndex, bestIdx + radius)
        val window = sentences.subList(from, to + 1).joinToString(" ")

        return BestSentenceResult(
            bestSentence = sentences[bestIdx],
            bestIndex = bestIdx,
            score = maxOf(0.0, bestScore),
            windowSnippet = window,
        )
    }
}
