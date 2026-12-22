package com.education.offlineslm.pipeline

/**
 * Output of Stage 1b: greeting, very short input, empty input, or multi-question check.
 */
sealed interface ShortCircuitResult {
    data object Continue : ShortCircuitResult
    data class Reply(
        val outcome: PipelineOutcome,
        val body: String,
        val reason: String,
    ) : ShortCircuitResult
}

/**
 * Handles empty input, greetings, very short inputs, and multi-question inputs
 * using rule lists from [PipelineConfig].
 */
object GreetingAndShortInput {

    fun check(
        preprocessed: PreprocessedInput,
        config: PipelineConfig = PipelineConfig.DEFAULT,
    ): ShortCircuitResult {
        val cleaned = preprocessed.cleaned
        if (cleaned.isBlank()) {
            return ShortCircuitResult.Reply(
                outcome = PipelineOutcome.EMPTY_INPUT,
                body = config.cannedEmptyInputReply,
                reason = "empty_input",
            )
        }

        val normalized = cleaned.lowercase().trimEnd('!', '.', '?', ' ').trim()
        if (isGreeting(normalized, config)) {
            return ShortCircuitResult.Reply(
                outcome = PipelineOutcome.GREETING,
                body = config.cannedGreetingReply,
                reason = "greeting",
            )
        }

        // Check multiple real questions before short-input check.
        if (isMultipleQuestions(preprocessed, config)) {
            return ShortCircuitResult.Reply(
                outcome = PipelineOutcome.MULTI_QUESTION,
                body = config.cannedMultiQuestionReply,
                reason = "multi_question",
            )
        }

        val codePointLen = cleaned.codePointCount(0, cleaned.length)
        val meaningfulTokens = normalized.split(SPACES).filter { tok ->
            tok.any { it.isLetterOrDigit() }
        }
        val hasMathExpression = QueryAnalyzer.hasNonPageRangeMathSymbol(cleaned, config.mathSymbols) &&
            cleaned.any { Character.isDigit(it) }
        if (!hasMathExpression &&
            (codePointLen <= config.shortInputMaxChars ||
                (codePointLen < config.minInputLength && meaningfulTokens.size <= config.shortInputMinMeaningfulWords))
        ) {
            return ShortCircuitResult.Reply(
                outcome = PipelineOutcome.SHORT_INPUT,
                body = config.cannedShortInputReply,
                reason = "short_input",
            )
        }

        return ShortCircuitResult.Continue
    }

    private fun isGreeting(normalized: String, config: PipelineConfig): Boolean {
        if (normalized in config.greetingWords) return true
        return config.greetingPatterns.any { pattern ->
            Regex(pattern, RegexOption.IGNORE_CASE).matches(normalized)
        }
    }

    /**
     * Detects when a student puts several real questions in one message.
     * Avoids false positives on a single Tamil/English question containing an em-dash
     * to separate a quoted verse/phrase from the actual question (e.g. "quote — what does it mean?").
     */
    private fun isMultipleQuestions(
        preprocessed: PreprocessedInput,
        config: PipelineConfig,
    ): Boolean {
        if (preprocessed.segments.size <= config.maxQuestionsAllowed) return false

        // Multiple explicit '?' marks with real segments on each side -> multi-question.
        val questionMarkCount = preprocessed.cleaned.count { it == '?' }
        if (questionMarkCount >= 2 && preprocessed.segments.size >= 2) {
            return true
        }

        // Multiple newline-separated segments that each look like a substantive query/expression.
        if (preprocessed.original.contains('\n') || preprocessed.original.contains('\r')) {
            val lineCount = preprocessed.original.lines()
                .map { it.trim() }
                .count { it.isNotEmpty() && isRealQuestionSegment(it, config) }
            if (lineCount >= 2) return true
        }

        // For em-dash splits without multiple '?', only trigger if at least two segments
        // independently read like real questions (e.g., question words or math expressions).
        val realCount = preprocessed.segments.count { isRealQuestionSegment(it, config) }
        return realCount >= 2
    }

    private fun isRealQuestionSegment(segment: String, config: PipelineConfig): Boolean {
        val lower = segment.lowercase().trim()
        if (lower.codePointCount(0, lower.length) < config.minInputLength) return false
        if (segment.endsWith('?')) return true
        if (QUESTION_STARTER.containsMatchIn(lower)) return true
        val hasDigits = segment.any { Character.isDigit(it) }
        val hasOp = QueryAnalyzer.hasNonPageRangeMathSymbol(segment, config.mathSymbols)
        if (hasDigits && hasOp) return true
        return false
    }

    private val SPACES = Regex("\\s+")
    private val QUESTION_STARTER = Regex(
        "^(?:what|who|where|when|why|how|which|define|explain|describe|find|solve|calculate|compute|evaluate|list|name|state|prove|write|give|tell)\\b|" +
            "(?:என்ன|யார்|எங்கே|எப்போது|ஏன்|எவ்வாறு|எது|எந்த|எத்தனை|எவ்வளவு|யாது|விளக்குக|கணக்கிடு|கண்டுபிடி|தீர்க்க)"
    )
}
