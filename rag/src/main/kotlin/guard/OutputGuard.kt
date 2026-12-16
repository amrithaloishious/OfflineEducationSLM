package guard

import contracts.ScoredChunk

sealed interface OutputGuardResult {
    data class Passed(val citations: List<String>) : OutputGuardResult
    data class Failed(val reason: String) : OutputGuardResult
}

/**
 * Day 6 rule-based output guard (Decision 9):
 *   1. Citation must be present (at least one supplied chunk).
 *   2. Answer must not be empty or a model "cannot find it in the textbook" refusal.
 *   3. Answer content words must overlap with the cited chunks.
 *
 * On failure, AnswerServiceV2 retries generation once, then falls back to Passages.
 */
class OutputGuard(
    private val minOverlapTokens: Int = 2,
    private val minOverlapRatio: Double = 0.05,
) {
    fun check(
        answerText: String,
        citedChunks: List<ScoredChunk>,
        requireTamil: Boolean = false,
    ): OutputGuardResult {
        if (citedChunks.isEmpty()) return OutputGuardResult.Failed("no_citations")

        val trimmed = answerText.trim()
        if (trimmed.isEmpty()) return OutputGuardResult.Failed("empty_answer")

        val lower = trimmed.lowercase()
        if (DECLINE_PATTERNS.any { it.containsMatchIn(lower) }) {
            return OutputGuardResult.Failed("model_declined")
        }

        if (requireTamil && !isPredominantlyTamil(trimmed)) {
            return OutputGuardResult.Failed("not_in_tamil")
        }

        val answerTokens = tokenize(trimmed)
        if (answerTokens.isEmpty()) return OutputGuardResult.Failed("no_content_tokens")

        val chunksBodyText = citedChunks.joinToString(" ") { it.text }
        val contextText = citedChunks.joinToString(" ") { "${it.headingPath} ${it.text}" }
        // Cross-lingual answers (Tamil answer on English chunks, or English answer on Tamil chunks)
        // won't share exact lexical tokens across scripts.
        val isCrossScript =
            (containsTamil(trimmed) && !containsTamil(chunksBodyText)) ||
                (!containsTamil(trimmed) && isPredominantlyTamil(chunksBodyText))
        if (!isCrossScript) {
            val contextTokens = tokenize(contextText).toSet()
            val overlap = answerTokens.count { it in contextTokens }
            val ratio = overlap.toDouble() / answerTokens.size
            val requiredOverlap = if (answerTokens.size <= 3) 1 else minOverlapTokens

            if (overlap < requiredOverlap && ratio < minOverlapRatio) {
                return OutputGuardResult.Failed("low_grounding_overlap")
            }
        }

        return OutputGuardResult.Passed(citedChunks.map { it.chunkId })
    }

    private fun containsTamil(text: String): Boolean =
        text.any { it in '\u0B80'..'\u0BFF' }

    private fun isPredominantlyTamil(text: String): Boolean {
        var tamilLetters = 0
        var latinLetters = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isLetter(cp)) {
                when (Character.UnicodeScript.of(cp)) {
                    Character.UnicodeScript.TAMIL -> tamilLetters++
                    Character.UnicodeScript.LATIN -> latinLetters++
                    else -> Unit
                }
            }
        }
        return tamilLetters > 0 && tamilLetters >= latinLetters
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase()
            .split(WORD_SPLIT)
            .filter { it.isNotBlank() && it !in STOP_WORDS && (it.length >= 2 || it[0].isDigit()) }

    private companion object {
        val WORD_SPLIT = Regex("[^\\p{L}\\p{M}\\p{N}]+")

        val DECLINE_PATTERNS = listOf(
            Regex("\\bcannot find (?:it|the answer|this) in the textbook\\b"),
            Regex("\\bnot (?:found|mentioned|present|available) in (?:the )?(?:textbook|context|passages?)\\b"),
            Regex("\\bcontext does not contain\\b"),
            Regex("\\bdo not have enough information\\b"),
            Regex("\\bno information (?:is )?provided\\b"),
            Regex("பாடப்புத்தகத்தில்\\s+.*?(?:விடை\\s+)?கிடைக்கவில்லை"),
            Regex("(?:கொடுக்கப்பட்ட|மேற்கண்ட)\\s+பகுதியில்\\s+.*?(?:தகவல்|விடை)\\s+இல்லை"),
        )

        val STOP_WORDS = setOf(
            "the", "and", "for", "are", "was", "were", "who", "what", "how", "why",
            "when", "where", "which", "does", "did", "can", "could", "would", "should",
            "you", "your", "from", "with", "that", "this", "these", "those", "have",
            "has", "had", "not", "into", "is", "in", "of", "to", "a", "an", "on", "at",
            "by", "or", "be", "it", "its", "as", "based", "textbook", "context", "answer",
            "ஒரு", "என்பது", "ஆகும்", "மற்றும்", "இது", "அது", "இந்த", "அந்த", "என்ன",
            "என்று", "உள்ள", "கொண்ட", "உள்ளது", "இல்லை", "ஆனால்", "என", "பற்றி",
        )
    }
}
