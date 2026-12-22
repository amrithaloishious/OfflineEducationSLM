package com.education.offlineslm.pipeline

import text.ExpressionText

/**
 * Stage 3: Rule-based query analysis (no model).
 * - Detects script spans: Tamil (U+0B80–U+0BFF), English, Digits (including Tamil U+0BE6–U+0BEF), Math symbols.
 * - Classifies intent into [Intent].
 * - Extracts subject hints using rule lists from [PipelineConfig].
 */
class QueryAnalyzer(
    private val config: PipelineConfig = PipelineConfig.DEFAULT,
) {
    private val unitConversionRegex = Regex(config.unitConversionPattern, RegexOption.IGNORE_CASE)
    fun analyze(text: String): QueryAnalysis {
        val spans = detectScriptSpans(text)
        val hasTamil = spans.any { it.type == ScriptType.TAMIL }
        val hasEnglish = spans.any { it.type == ScriptType.ENGLISH }
        val hasDigits = spans.any { it.type == ScriptType.DIGIT }
        val hasMathSymbols = spans.any { it.type == ScriptType.MATH_SYMBOL }

        val normalizedMath = ExpressionText.normalize(text).lowercase()
        val lower = text.lowercase().trim()
        val (intent, reason) = classifyIntent(lower, normalizedMath, hasTamil, hasDigits, hasMathSymbols)
        val subjectHints = detectSubjectHints(lower, hasTamil, hasDigits, hasMathSymbols, intent)

        return QueryAnalysis(
            scriptSpans = spans,
            hasTamil = hasTamil,
            hasEnglish = hasEnglish,
            hasDigits = hasDigits,
            hasMathSymbols = hasMathSymbols,
            intent = intent,
            intentReason = reason,
            subjectHints = subjectHints,
        )
    }

    /**
     * Splits text into contiguous spans of TAMIL, ENGLISH, DIGIT, MATH_SYMBOL, or OTHER.
     * Tamil digits (U+0BE6–U+0BEF) are explicitly classified as [ScriptType.DIGIT].
     */
    fun detectScriptSpans(text: String): List<ScriptSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<ScriptSpan>()

        var currentType: ScriptType? = null
        var spanStart = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val type = classifyCodePoint(cp, text, i)

            if (type != currentType) {
                if (currentType != null) {
                    spans += ScriptSpan(
                        type = currentType,
                        text = text.substring(spanStart, i),
                        start = spanStart,
                        end = i,
                    )
                }
                currentType = type
                spanStart = i
            }
            i += charCount
        }
        if (currentType != null && spanStart < text.length) {
            spans += ScriptSpan(
                type = currentType,
                text = text.substring(spanStart, text.length),
                start = spanStart,
                end = text.length,
            )
        }
        return spans
    }

    private fun classifyCodePoint(cp: Int, text: String, index: Int): ScriptType = when {
        // Tamil digits U+0BE6..U+0BEF MUST count as digits (checked before Tamil block range).
        cp in 0x0BE6..0x0BEF -> ScriptType.DIGIT
        Character.isDigit(cp) -> ScriptType.DIGIT
        cp in 0x0B80..0x0BFF -> ScriptType.TAMIL
        cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code -> ScriptType.ENGLISH
        // En-dash between digits in a page-range context (after பக்கம் / page / p.) is punctuation, not math.
        cp == '–'.code && isPageRangeEnDash(text, index) -> ScriptType.OTHER
        cp <= 0xFFFF && cp.toChar() in config.mathSymbols -> ScriptType.MATH_SYMBOL
        else -> ScriptType.OTHER
    }

    private fun classifyIntent(
        lower: String,
        normalizedMath: String,
        hasTamil: Boolean,
        hasDigits: Boolean,
        hasMathSymbols: Boolean,
    ): Pair<Intent, String> {
        val wordCount = lower.split(SPACES).count { it.any { c -> c.isLetterOrDigit() } }

        // 1. Explicit conceptual proofs / explanations take precedence over incidental math symbols
        // (e.g., "Prove that √5 is irrational", "Explain why 5 × 7 × 11 + 11 is a composite number").
        if (isExplicitConceptProofOrExplain(lower)) {
            return Intent.CONCEPT to "explicit_concept_or_proof"
        }

        // 2. Lesson fact (author, poet, real name, page number, lesson title).
        // Checked before definition because Tamil lesson facts often end with "யார்?" / "என்ன?".
        if (matchesAnyKeyword(lower, config.lessonFactKeywordsTa) ||
            matchesAnyKeyword(lower, config.lessonFactKeywordsEn)
        ) {
            return Intent.LESSON_FACT to "lesson_fact_keyword"
        }

        // 3. Definition: requires a Tamil-script term (Page 3 path C is Tamil glossary/synonym lookup).
        // Also treat a bare Tamil term (1-3 Tamil tokens, no question word, no digits/math) as DEFINITION.
        // English "Define..." or "What does ... state?" falls through to CONCEPT.
        if (hasTamil && (
                matchesAnyPhrase(lower, config.definitionPhrasesTa) ||
                    matchesAnyPhrase(lower, config.definitionPhrasesEn) ||
                    isBareTamilTerm(lower, hasDigits, hasMathSymbols)
                )
        ) {
            return Intent.DEFINITION to "tamil_definition_phrase"
        }

        // 4. Word problem: numbers + narrative + ask word.
        val hasAskEn = matchesAnyPhrase(lower, config.wordProblemAskPhrasesEn)
        val hasAskTa = matchesAnyPhrase(lower, config.wordProblemAskPhrasesTa)
        val hasNarrativeEn = matchesAnyKeyword(lower, config.wordProblemNarrativeWordsEn)
        val hasNarrativeTa = matchesAnyKeyword(lower, config.wordProblemNarrativeWordsTa)
        if (hasDigits && (hasAskEn || hasAskTa) && (hasNarrativeEn || hasNarrativeTa) &&
            wordCount >= config.wordProblemMinWords
        ) {
            return Intent.WORD_PROBLEM to "numbers_narrative_and_ask"
        }

        // 5. Calculation priority for Tamil/English prime-factorisation & explicit domain math keywords
        // when there is no equation "=" or algebraic variable power (e.g., "பகாக் காரணிப்படுத்துக 84").
        val hasOperatorWord = matchesAnyKeyword(lower, config.mathOperatorWordsEn) ||
            matchesAnyKeyword(lower, config.mathOperatorWordsTa)
        val hasDomainMathKw = matchesAnyKeyword(lower, config.domainMathKeywordsEn) ||
            matchesAnyKeyword(lower, config.domainMathKeywordsTa)
        val hasEqualsWithVar = normalizedMath.contains('=') &&
            !normalizedMath.trimEnd('?', '!', '.', ' ').endsWith('=') &&
            VARIABLE_REGEX.containsMatchIn(normalizedMath.replace("=", " "))
        val hasEquationKw = matchesAnyKeyword(lower, config.equationKeywordsEn) ||
            matchesAnyKeyword(lower, config.equationKeywordsTa)
        val hasVarPower = VAR_POWER_REGEX.containsMatchIn(normalizedMath)
        if (hasDigits && hasDomainMathKw && !hasEqualsWithVar && !hasVarPower &&
            (lower.contains("பகா") || lower.contains("prime factor"))
        ) {
            return Intent.CALCULATION to "prime_factorisation_calculation"
        }

        // 6. Equation / algebra / polynomial / system task.
        if (hasEqualsWithVar && (hasDigits || hasVarPower || hasEquationKw)) {
            return Intent.EQUATION to "equation_with_variable"
        }
        if (hasEquationKw && (hasDigits || hasMathSymbols || hasVarPower)) {
            return Intent.EQUATION to "equation_keyword"
        }

        // 7. Calculation: requires a real math expression (operator between operands or equation),
        // not a digit or hyphen inside a name such as "CRISPR-Cas9".
        val hasRealMathOp = hasRealMathExpression(normalizedMath)
        if (hasDigits && hasRealMathOp && !hasTamil) {
            return Intent.CALCULATION to "digits_and_operator"
        }
        if (hasDigits && hasRealMathOp && hasTamil && !hasNarrativeTa) {
            return Intent.CALCULATION to "tamil_digits_and_operator"
        }
        if (hasDigits && (hasOperatorWord || hasDomainMathKw || unitConversionRegex.containsMatchIn(lower))) {
            return Intent.CALCULATION to "digits_and_math_keyword"
        }

        // 7. Catch "What is X?" definition-like English queries without digits
        if (!hasDigits && !hasTamil && WHAT_IS_SIMPLE_TERM.matches(lower.trimEnd('?', '.', '!', ' '))) {
            // Concept retrieval unless it's explicitly asking meaning/definition (handled above).
            return Intent.CONCEPT to "what_is_concept"
        }

        // 8. Explicit concept phrases or default fallback to CONCEPT.
        if (matchesAnyPhrase(lower, config.conceptPhrasesEn) ||
            matchesAnyPhrase(lower, config.conceptPhrasesTa)
        ) {
            return Intent.CONCEPT to "concept_phrase"
        }

        return Intent.CONCEPT to "default_concept"
    }

    private fun isBareTamilTerm(lower: String, hasDigits: Boolean, hasMathSymbols: Boolean): Boolean {
        if (hasDigits || hasMathSymbols) return false
        val tokens = lower.trimEnd('?', '.', '!', ' ').split(SPACES).filter { it.isNotBlank() }
        if (tokens.isEmpty() || tokens.size > 3) return false
        if (tokens.any { tok -> tok.none { it.code in 0x0B80..0x0BFF } }) return false
        val questionWordsTa = setOf("என்ன", "யாது", "யார்", "எப்போது", "எங்கே", "ஏன்", "எவ்வாறு", "எத்தனை", "எது", "எவை")
        return tokens.none { it in questionWordsTa }
    }

    private fun isExplicitConceptProofOrExplain(lower: String): Boolean {
        if (EXPLICIT_CONCEPT_START.containsMatchIn(lower)) return true
        if (lower.contains("irrational") && lower.contains("prove")) return true
        if (lower.contains("என்று நிரூபி")) return true
        return false
    }

    private fun detectSubjectHints(
        lower: String,
        hasTamil: Boolean,
        hasDigits: Boolean,
        hasMathSymbols: Boolean,
        intent: Intent,
    ): Set<String> {
        val hints = linkedSetOf<String>()
        if (intent in setOf(Intent.CALCULATION, Intent.EQUATION, Intent.WORD_PROBLEM)) {
            hints += "math"
        }
        if (hasMathSymbols && hasDigits) {
            hints += "math"
        }
        if (matchesAnyKeyword(lower, config.mathSubjectHints)) {
            hints += "math"
        }
        if (hasTamil || intent in setOf(Intent.DEFINITION, Intent.LESSON_FACT)) {
            if (hasTamil) hints += "tamil"
        }
        if (matchesAnyKeyword(lower, config.tamilSubjectHints)) {
            hints += "tamil"
        }
        return hints
    }

    private fun matchesAnyKeyword(lower: String, keywords: Set<String>): Boolean {
        return keywords.any { kw ->
            val k = kw.lowercase()
            if (k.any { it.code in 0x0B80..0x0BFF }) {
                lower.contains(k)
            } else {
                Regex("\\b${Regex.escape(k)}\\b").containsMatchIn(lower)
            }
        }
    }

    private fun matchesAnyPhrase(lower: String, phrases: List<String>): Boolean {
        return phrases.any { phrase ->
            val p = phrase.lowercase()
            if (p.any { it.code in 0x0B80..0x0BFF }) {
                lower.contains(p)
            } else {
                lower.contains(p)
            }
        }
    }

    companion object {
        private val SPACES = Regex("\\s+")
        private val VARIABLE_REGEX = Regex("[a-z]")
        private val VAR_POWER_REGEX = Regex("\\b[a-z]\\s*\\^\\s*\\d+|[a-z][²³]|\\d+[a-z]\\b")
        private val BINARY_ADD_MUL_POW = Regex("(?<=[\\d)a-z])\\s*[+*×÷^]\\s*(?=[\\d(a-z−-])")
        private val BINARY_DIV = Regex("(?<=\\d)\\s*/\\s*(?=[\\d(a-z])|(?<=[\\d)a-z])\\s*/\\s*(?=\\d)")
        private val BINARY_MINUS = Regex("(?<=[\\d)])\\s*[-−–]\\s*(?=[\\d(])")
        private val EQUATION_OP = Regex("(?<=[\\d)a-z])\\s*=\\s*(?=[\\d(a-z−-])")
        private val PREFIX_ROOT = Regex("(?:[√∛]|\\bsqrt|\\bcbrt)\\s*[\\d(a-z]")
        private val PERCENT_NUMBER = Regex("\\d\\s*%")
        private val LOWER_TIMES_X = Regex("(?<=[\\d)])\\s*[x×]\\s*(?=[\\d(])")
        private val WHAT_IS_SIMPLE_TERM = Regex("^what\\s+(?:is|are)\\s+(?:an?|the)?\\s*[a-z][a-z\\s'-]+$")
        private val EXPLICIT_CONCEPT_START = Regex(
            "^(?:please\\s+)?(?:prove|why\\s+is|why\\s+are|why\\s+does|why\\s+do|explain\\s+why|state\\s+and\\s+prove|derive|describe\\s+the\\s+proof|distinguish\\s+between|compare)\\b"
        )
        private val PAGE_RANGE_PREFIX = Regex(
            "(?:பக்கங்கள்|பக்கம்|pages?|pp\\.|p\\.)\\s*$",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Returns true only when [text] contains an actual math expression — an operator between
         * operands, an equation (`=`), a root (`√`), a numeric percentage (`%`), or numeric `x`/`×` —
         * and NOT a digit or hyphen inside a name/identifier like `CRISPR-Cas9` or `COVID-19`.
         */
        fun hasRealMathExpression(text: String): Boolean {
            val norm = ExpressionText.normalize(text).lowercase()
            if (EQUATION_OP.containsMatchIn(norm)) return true
            if (PREFIX_ROOT.containsMatchIn(norm)) return true
            if (BINARY_ADD_MUL_POW.containsMatchIn(norm)) return true
            if (BINARY_DIV.containsMatchIn(norm)) return true
            if (LOWER_TIMES_X.containsMatchIn(norm)) return true
            if (PERCENT_NUMBER.containsMatchIn(norm)) return true
            val minusMatch = BINARY_MINUS.findAll(norm)
            for (m in minusMatch) {
                val idx = norm.indexOfAny(charArrayOf('-', '−', '–'), m.range.first)
                if (idx >= 0 && norm[idx] == '–' && isPageRangeEnDash(norm, idx)) continue
                return true
            }
            return false
        }

        /**
         * Returns true when `text[index]` is an en-dash (`–`) sitting between digits
         * immediately following a page marker (`பக்கம்`, `பக்கங்கள்`, `page`, `pages`, `pp.`, `p.`).
         */
        fun isPageRangeEnDash(text: String, index: Int): Boolean {
            if (index !in text.indices || text[index] != '–') return false

            var right = index + 1
            while (right < text.length && text[right].isWhitespace()) right++
            if (right >= text.length || !Character.isDigit(text.codePointAt(right))) return false

            var left = index - 1
            while (left >= 0 && text[left].isWhitespace()) left--
            if (left < 0 || !Character.isDigit(text[left])) return false

            while (left >= 0 && Character.isDigit(text[left])) left--
            val prefixWindowStart = maxOf(0, left - 18)
            val prefix = text.substring(prefixWindowStart, left + 1)
            return PAGE_RANGE_PREFIX.containsMatchIn(prefix)
        }

        /**
         * Shared helper returning true if [text] contains any configured math symbol
         * other than a page-range en-dash.
         */
        fun hasNonPageRangeMathSymbol(text: String, mathSymbols: Set<Char>): Boolean {
            for (i in text.indices) {
                val ch = text[i]
                if (ch !in mathSymbols) continue
                if (ch == '–' && isPageRangeEnDash(text, i)) continue
                return true
            }
            return false
        }
    }
}
