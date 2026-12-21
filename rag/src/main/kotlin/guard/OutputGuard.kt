package guard

import answer.CalculationContext
import com.education.offlineslm.contracts.GlossaryEntry
import contracts.ScoredChunk

sealed interface OutputGuardResult {
    data class Passed(val citations: List<String>) : OutputGuardResult
    data class Failed(val reason: String) : OutputGuardResult
}

/**
 * Rule-based output guard:
 *   1. Supporting source must be present (at least one supplied chunk or CalculationContext).
 *   2. Answer must not be empty, expose internal chunk IDs, or emit a refusal.
 *   3. When Tamil is requested, Tamil script must be present and predominant.
 *   4. Answer content words/numbers must be grounded in the supplied chunks / CalculationContext
 *      (requiring BOTH minOverlapTokens and minOverlapRatio for same-script grounding, and
 *      enforcing numeric + key-token grounding even across scripts).
 *   5. When a CalculationContext is supplied, the authoritative result must be preserved.
 */
class OutputGuard(
    private val minOverlapTokens: Int = 2,
    private val minOverlapRatio: Double = 0.05,
) {
    fun check(
        answerText: String,
        citedChunks: List<ScoredChunk>,
        requireTamil: Boolean = false,
        calculation: CalculationContext? = null,
        glossary: List<GlossaryEntry> = emptyList(),
        allowUncitedDirectAnswer: Boolean = false,
    ): OutputGuardResult {
        val hasGroundingSources = citedChunks.isNotEmpty() || calculation != null || glossary.isNotEmpty()
        if (!hasGroundingSources && !allowUncitedDirectAnswer) {
            return OutputGuardResult.Failed("no_citations")
        }

        val trimmed = answerText.trim()
        if (trimmed.isEmpty()) return OutputGuardResult.Failed("empty_answer")

        if (CHUNK_ID_LEAK_REGEX.containsMatchIn(trimmed)) {
            return OutputGuardResult.Failed("internal_id_leaked")
        }

        val lower = trimmed.lowercase()
        if (DECLINE_PATTERNS.any { it.containsMatchIn(lower) }) {
            return OutputGuardResult.Failed("model_declined")
        }

        if (requireTamil && !isPredominantlyTamil(trimmed)) {
            return OutputGuardResult.Failed("not_in_tamil")
        }

        val answerTokens = tokenize(trimmed)
        if (answerTokens.isEmpty()) return OutputGuardResult.Failed("no_content_tokens")

        if (!hasGroundingSources && allowUncitedDirectAnswer) {
            return OutputGuardResult.Passed(emptyList())
        }

        val chunksBodyText = buildString {
            append(citedChunks.joinToString(" ") { it.text })
            if (glossary.isNotEmpty()) {
                if (isNotEmpty()) append(" ")
                append(glossary.joinToString(" ") { "${it.term} ${it.meaningEn}" })
            }
        }
        val sourceText = buildString {
            append(citedChunks.joinToString(" ") { "${it.headingPath} ${it.text}" })
            if (glossary.isNotEmpty()) {
                append(" ")
                append(glossary.joinToString(" ") { "${it.term} ${it.meaningEn}" })
            }
            if (calculation != null) {
                append(" ")
                append(calculation.expression)
                append(" ")
                append(calculation.result)
                if (calculation.formula.isNotBlank()) {
                    append(" ")
                    append(calculation.formula)
                }
                if (calculation.steps.isNotEmpty()) {
                    append(" ")
                    append(calculation.steps.joinToString(" "))
                }
            }
        }

        if (calculation != null && !containsAuthoritativeResult(trimmed, calculation.result)) {
            return OutputGuardResult.Failed("missing_calculation_result")
        }

        val sourceTokens = tokenize(sourceText).toSet()
        val answerNumbers = extractNumbers(trimmed)
        val sourceNumbers = extractNumbers(sourceText)
        val hasUngroundedNumbers = answerNumbers.any { it !in sourceNumbers }
        if (hasUngroundedNumbers) {
            return OutputGuardResult.Failed("ungrounded_numbers")
        }

        // Cross-lingual answers (Tamil answer on English chunks, or English answer on Tamil chunks)
        // won't share exact lexical tokens across scripts.
        val isCrossScript =
            (containsTamil(trimmed) && !containsTamil(chunksBodyText) && calculation == null) ||
                (containsTamil(trimmed) && !containsTamil(sourceText)) ||
                (!containsTamil(trimmed) && isPredominantlyTamil(chunksBodyText))
        if (isCrossScript) {
            val sharedOverlap = answerTokens.count { it in sourceTokens }
            if ((sourceNumbers.isNotEmpty() || calculation != null) && sharedOverlap == 0) {
                return OutputGuardResult.Failed("low_cross_script_grounding")
            }
        } else {
            val overlap = answerTokens.count { it in sourceTokens }
            val ratio = overlap.toDouble() / answerTokens.size
            val requiredOverlap = if (answerTokens.size <= 3) 1 else minOverlapTokens

            if (overlap < requiredOverlap || ratio < minOverlapRatio) {
                return OutputGuardResult.Failed("low_grounding_overlap")
            }
        }

        val citations = if (citedChunks.isNotEmpty()) {
            citedChunks.map { it.chunkId }
        } else {
            glossary.map { it.chunkId.ifBlank { "glossary_${it.language}_${it.term}" } }
        }
        return OutputGuardResult.Passed(citations)
    }

    private fun containsAuthoritativeResult(answer: String, result: String): Boolean {
        val normResult = result.trim()
        if (normResult.isEmpty()) return true
        if (answer.contains(normResult, ignoreCase = true)) return true
        val resultNums = extractNumbers(normResult)
        if (resultNums.isEmpty()) return false
        val answerNums = extractNumbers(answer)
        return resultNums.all { it in answerNums }
    }

    private fun extractNumbers(text: String): Set<String> =
        NUMBER_REGEX.findAll(text).map { it.value }.toSet()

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
        val NUMBER_REGEX = Regex("\\d+(?:\\.\\d+)?")
        val CHUNK_ID_LEAK_REGEX = Regex("\\b(?:math|tamil|tam)\\d+_(?:c\\d+_s\\d+|cq_s\\d+|ca_s\\d+)(?:_p\\d+)?\\b")

        val DECLINE_PATTERNS = listOf(
            Regex("\\bcannot find (?:it|the answer|this|enough information) in the textbook\\b"),
            Regex("\\bnot (?:found|mentioned|present|available) in (?:the )?(?:textbook|context|passages?)\\b"),
            Regex("\\bcontext does not contain\\b"),
            Regex("\\bdo not have enough information\\b"),
            Regex("\\bno information (?:is )?provided\\b"),
            Regex("பாடப்புத்தகத்தில்\\s+.*?(?:விடை|தகவல்)\\s+கிடைக்கவில்லை"),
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
