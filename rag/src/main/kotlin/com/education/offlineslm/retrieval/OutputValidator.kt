package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.TamilKeywordSearch
import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Deterministic post-generation verifier applied ONLY to SLM-written text (never extractive M3).
 *
 * Checks:
 * 1. Empty or `NOT_FOUND` reply
 * 2. No LaTeX (`$...$`, `\frac`, `\sqrt`, etc.)
 * 3. No internal tags or chunk/pack IDs (`<think>`, `<|im_end|>`, etc.)
 * 4. Expected script check (answers in English must not contain excessive non-Latin letters)
 * 5. Allowed numbers only (every number in model output must appear in supplied context or question)
 * 6. Lexical overlap with cited chunks (and English glossary/bridge metadata for M2)
 *
 * Retry policy: ONLY [OutputCheckResult.isFormatErrorOnly] == true allows 1 retry (`maxFormatRetries`).
 * Any substantive failure (hallucinated numbers, low overlap, wrong script, `NOT_FOUND`) fails immediately.
 */
object OutputValidator {

    private val NUMBER_REGEX = Regex("(?<![A-Za-z_])\\d+(?:,\\d{3})*(?:\\.\\d+)?(?![A-Za-z_])")
    private val EN_WORD_REGEX = Regex("[a-z]{3,}")

    fun validate(
        modelOutput: String,
        question: String,
        contextChunks: List<FusedCandidate>,
        mode: AnswerMode,
        config: PipelineConfig = PipelineConfig.DEFAULT,
        matchedGlossary: List<GlossaryEntry> = emptyList(),
    ): OutputCheckResult {
        val cfg = config.outputCheck
        val trimmed = modelOutput.trim()
        val checks = mutableListOf<String>()

        if (trimmed.isEmpty()) {
            return OutputCheckResult(
                passed = false,
                isFormatErrorOnly = true,
                isNotFound = false,
                checkResults = listOf("FAIL:empty_output"),
                failureReason = "empty_output",
            )
        }

        // 1. NOT_FOUND check
        val normalizedUpper = trimmed.trimEnd('.', '!', '?').uppercase()
        if (cfg.notFoundTokens.any { token ->
                normalizedUpper == token ||
                    normalizedUpper.startsWith("$token:") ||
                    normalizedUpper.startsWith("$token ")
            }
        ) {
            return OutputCheckResult(
                passed = false,
                isFormatErrorOnly = false,
                isNotFound = true,
                checkResults = listOf("FAIL:not_found"),
                failureReason = "model_reported_not_found",
            )
        }
        checks += "PASS:not_found"

        // 2. LaTeX check (format error)
        val hasLatex = cfg.latexPatterns.any { pat ->
            Regex(pat, RegexOption.IGNORE_CASE).containsMatchIn(trimmed)
        }
        if (hasLatex) checks += "FAIL:latex_present" else checks += "PASS:no_latex"

        // 3. Format leak check (format error)
        val hasFormatLeak = cfg.formatLeakPatterns.any { pat ->
            Regex(pat, RegexOption.IGNORE_CASE).containsMatchIn(trimmed)
        }
        if (hasFormatLeak) checks += "FAIL:format_leak" else checks += "PASS:no_format_leak"

        // 4. Script check (M1 & M2 always expect English prose)
        val nonEnglishRatio = nonEnglishLetterRatio(trimmed)
        val scriptPassed = nonEnglishRatio <= cfg.maxNonEnglishRatioWhenEnglishExpected
        checks += if (scriptPassed) {
            "PASS:script(nonEn=%.2f)".format(nonEnglishRatio)
        } else {
            "FAIL:script(nonEn=%.2f)".format(nonEnglishRatio)
        }

        // 5. Allowed numbers check (every number must come from context chunks, glossary, or question)
        val allowedNumbers = buildSet {
            addAll(extractNormalizedNumbers(question))
            for (c in contextChunks) {
                addAll(extractNormalizedNumbers(c.chunk.text))
                addAll(extractNormalizedNumbers(c.chunk.titleEn))
                addAll(extractNormalizedNumbers(c.chunk.summaryEn))
                addAll(extractNormalizedNumbers(c.chunk.headingPath))
                if (c.chunk.page > 0) add(c.chunk.page.toString())
            }
            for (g in matchedGlossary) {
                addAll(extractNormalizedNumbers(g.meaningTa))
                addAll(extractNormalizedNumbers(g.meaningEn))
            }
        }
        val outputNumbers = extractNormalizedNumbers(trimmed)
        val unexpectedNumbers = outputNumbers.filter { it !in allowedNumbers }
        val numbersPassed = unexpectedNumbers.isEmpty()
        checks += if (numbersPassed) {
            "PASS:numbers(${outputNumbers.size})"
        } else {
            "FAIL:unexpected_numbers(${unexpectedNumbers.joinToString(",")})"
        }

        // 6. Overlap check with cited chunks
        val outputEnTokens = extractEnglishContentTokens(trimmed, cfg.checkStopWordsEn)
        val contextEnTokens = buildSet {
            for (c in contextChunks) {
                addAll(extractEnglishContentTokens(c.chunk.text, cfg.checkStopWordsEn))
                addAll(extractEnglishContentTokens(c.chunk.titleEn, cfg.checkStopWordsEn))
                addAll(extractEnglishContentTokens(c.chunk.summaryEn, cfg.checkStopWordsEn))
                addAll(extractEnglishContentTokens(c.chunk.headingPath, cfg.checkStopWordsEn))
            }
            for (g in matchedGlossary) {
                addAll(extractEnglishContentTokens(g.meaningEn, cfg.checkStopWordsEn))
            }
        }

        val overlapCount = outputEnTokens.count { it in contextEnTokens }
        val overlapRatio = if (outputEnTokens.isNotEmpty()) {
            overlapCount.toDouble() / outputEnTokens.size
        } else {
            0.0
        }

        val overlapPassed = when (mode) {
            AnswerMode.SLM_EN_EN -> {
                val minTok = minOf(cfg.minSameLangOverlapTokens, maxOf(1, contextEnTokens.size))
                overlapCount >= minTok && overlapRatio >= cfg.minSameLangOverlapRatio
            }
            AnswerMode.SLM_EN_TA -> {
                if (contextEnTokens.size >= 2) {
                    overlapCount >= cfg.minCrossLangBridgeOverlapTokens
                } else {
                    // When Tamil chunk has empty title_en/summary_en and no EN glossary gloss, bridge overlap cannot be computed;
                    // safety relies on script, numbers, LaTeX, and NOT_FOUND checks.
                    true
                }
            }
            else -> true
        }

        checks += when {
            mode == AnswerMode.SLM_EN_TA && contextEnTokens.size < 2 -> "SKIP:overlap_no_en_bridge"
            overlapPassed -> "PASS:overlap($overlapCount/${outputEnTokens.size})"
            else -> "FAIL:low_overlap($overlapCount/${outputEnTokens.size})"
        }

        val substantiveFailed = !scriptPassed || !numbersPassed || !overlapPassed
        val formatFailed = hasLatex || hasFormatLeak
        val allPassed = !substantiveFailed && !formatFailed
        val isFormatOnly = formatFailed && !substantiveFailed

        val failureReason = when {
            allPassed -> null
            !numbersPassed -> "unexpected_numbers"
            !scriptPassed -> "unexpected_script"
            !overlapPassed -> "low_context_overlap"
            hasLatex -> "latex_in_output"
            else -> "format_leak_in_output"
        }

        return OutputCheckResult(
            passed = allPassed,
            isFormatErrorOnly = isFormatOnly,
            isNotFound = false,
            checkResults = checks,
            failureReason = failureReason,
        )
    }

    internal fun extractNormalizedNumbers(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return NUMBER_REGEX.findAll(text).map { m ->
            val raw = m.value.replace(",", "")
            if (raw.contains('.')) {
                val trimmed = raw.trimEnd('0').trimEnd('.')
                trimmed.ifEmpty { "0" }
            } else {
                raw.trimStart('0').ifEmpty { "0" }
            }
        }.distinct().toList()
    }

    internal fun extractEnglishContentTokens(
        text: String,
        stopWords: Set<String>,
    ): Set<String> {
        if (text.isBlank()) return emptySet()
        val lower = TamilKeywordSearch.normalize(text)
        return EN_WORD_REGEX.findAll(lower)
            .map { it.value }
            .filter { it !in stopWords }
            .map { tok ->
                when {
                    tok.length > 4 && tok.endsWith("es") -> tok.dropLast(2)
                    tok.length > 3 && tok.endsWith("s") && !tok.endsWith("ss") -> tok.dropLast(1)
                    else -> tok
                }
            }
            .toSet()
    }

    internal fun nonEnglishLetterRatio(text: String): Double {
        var totalLetters = 0
        var nonLatinLetters = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isLetter(cp)) {
                totalLetters++
                val isBasicLatin = cp in 'a'.code..'z'.code || cp in 'A'.code..'Z'.code
                if (!isBasicLatin) {
                    nonLatinLetters++
                }
            }
        }
        if (totalLetters == 0) return 0.0
        return nonLatinLetters.toDouble() / totalLetters.toDouble()
    }
}
