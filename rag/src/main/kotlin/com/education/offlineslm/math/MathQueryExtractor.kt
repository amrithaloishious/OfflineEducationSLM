package com.education.offlineslm.math

import com.education.offlineslm.pipeline.PipelineConfig

/**
 * Result of tolerant front-door extraction before strict [MathParser] parsing.
 */
data class MathExtractionResult(
    val canonical: String,
    val wasTransformed: Boolean,
)

/**
 * Tolerant front-door extractor in front of [MathParser].
 * - Strips configured English and Tamil leading/trailing wrappers.
 * - Rewrites natural word forms (e.g. `sqrt of N`, `N squared`, `N percent of M`) into canonical grammar.
 * - Last resort: extracts the longest math-looking span ONLY if all remaining words are configured filler words.
 *
 * Pure Kotlin, zero Android imports.
 */
object MathQueryExtractor {

    private val SQRT_OF_RE = Regex("\\bsquare\\s+root\\s+of\\s+([0-9]+(?:\\.[0-9]+)?|\\([^)]+\\))", RegexOption.IGNORE_CASE)
    private val SQRT_WORD_OF_RE = Regex("\\bsqrt\\s+of\\s+([0-9]+(?:\\.[0-9]+)?|\\([^)]+\\))", RegexOption.IGNORE_CASE)
    private val SQRT_BARE_NUM_RE = Regex("\\bsqrt\\s+([0-9]+(?:\\.[0-9]+)?)\\b", RegexOption.IGNORE_CASE)
    private val CBRT_OF_RE = Regex("\\b(?:cube\\s+root\\s+of|cbrt\\s+of)\\s+([0-9]+(?:\\.[0-9]+)?|\\([^)]+\\))", RegexOption.IGNORE_CASE)
    private val CBRT_BARE_NUM_RE = Regex("\\bcbrt\\s+([0-9]+(?:\\.[0-9]+)?)\\b", RegexOption.IGNORE_CASE)
    private val SQUARED_RE = Regex("([0-9]+(?:\\.[0-9]+)?|\\([^)]+\\)|\\b[a-z]\\b)\\s+squared\\b", RegexOption.IGNORE_CASE)
    private val CUBED_RE = Regex("([0-9]+(?:\\.[0-9]+)?|\\([^)]+\\)|\\b[a-z]\\b)\\s+cubed\\b", RegexOption.IGNORE_CASE)
    private val PERCENT_WORD_OF_RE = Regex("\\b([0-9]+(?:\\.[0-9]+)?)\\s+percent\\s+of\\s+([0-9]+(?:\\.[0-9]+)?)\\b", RegexOption.IGNORE_CASE)
    private val PERCENT_WORD_RE = Regex("\\b([0-9]+(?:\\.[0-9]+)?)\\s+percent\\b", RegexOption.IGNORE_CASE)
    private val NTH_TERM_OF_AP_RE = Regex(
        "^(?:the\\s+)?(\\d+)(?:st|nd|rd|th)\\s+term\\s+of\\s+(?:the\\s+)?ap\\s*:?\\s*(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val MATH_SPAN_RE = Regex(
        "(?:sqrt\\s*\\([^)]+\\)|cbrt\\s*\\([^)]+\\)|[0-9a-zA-Z√∛().+\\-*/^%=,;\\s]+)"
    )

    fun extract(
        raw: String,
        parser: MathParser,
        config: PipelineConfig.MathFrontDoorConfig = PipelineConfig.DEFAULT.mathFrontDoor,
        limits: MathLimits = MathLimits(),
    ): MathExtractionResult {
        val normalized = MathNormalizer.normalize(raw)
        if (normalized.isBlank()) {
            return MathExtractionResult(canonical = normalized, wasTransformed = false)
        }

        // If DomainMathParser already parses the normalized input directly (e.g. bare "√10352",
        // "simplify ...", "evaluate ... at ..."), keep it untouched with wasTransformed = false.
        if (DomainMathParser.tryParse(normalized, raw, limits) is MathParseResult.Parsed) {
            return MathExtractionResult(canonical = normalized, wasTransformed = false)
        }

        // 1. Strip configured leading & trailing wrappers iteratively
        var candidate = stripWrappers(normalized, config)

        // 2. Rewrite natural word forms to canonical grammar
        candidate = rewriteWordForms(candidate)

        // Strip wrappers once more in case rewriting exposed a trailing/leading wrapper (e.g. "the sqrt(10352)")
        candidate = stripWrappers(candidate, config)

        if (candidate.isNotBlank() && parser.parse(candidate) is MathParseResult.Parsed) {
            return MathExtractionResult(
                canonical = candidate,
                wasTransformed = !sameCanonical(normalized, candidate),
            )
        }

        // 3. Last resort: longest math-looking span, accepted ONLY if all remaining words are filler words
        val spanCandidate = extractLastResortSpan(candidate, config.fillerWords)
        if (spanCandidate != null && parser.parse(spanCandidate) is MathParseResult.Parsed) {
            return MathExtractionResult(
                canonical = spanCandidate,
                wasTransformed = !sameCanonical(normalized, spanCandidate),
            )
        }

        val finalCand = candidate.ifBlank { normalized }
        return MathExtractionResult(
            canonical = finalCand,
            wasTransformed = !sameCanonical(normalized, finalCand),
        )
    }

    private fun stripWrappers(
        input: String,
        config: PipelineConfig.MathFrontDoorConfig,
    ): String {
        var cur = input.trim()
        // Keep explicit polynomial commands intact
        val lower = cur.lowercase()
        if (lower.startsWith("factoris") || lower.startsWith("factoriz") ||
            lower.startsWith("zeroes ") || lower.startsWith("zeros ") ||
            lower.startsWith("roots ")
        ) {
            return cur
        }

        val leadingAll = (config.leadingWrappersEn + config.leadingWrappersTa)
            .sortedByDescending { it.length }
        val trailingAll = (config.trailingWrappersEn + config.trailingWrappersTa)
            .sortedByDescending { it.length }

        var changed = true
        while (changed && cur.isNotEmpty()) {
            changed = false
            val curLower = cur.lowercase()
            for (prefix in leadingAll) {
                val pLower = prefix.lowercase()
                if (curLower.startsWith(pLower)) {
                    val rest = cur.substring(prefix.length)
                    // Ensure word boundary if prefix ends with letter/digit
                    val lastChar = prefix.last()
                    val boundaryOk = !lastChar.isLetterOrDigit() ||
                        rest.isEmpty() ||
                        !rest.first().isLetterOrDigit()
                    if (boundaryOk) {
                        val trimmedRest = rest.trimStart(' ', ':', ',', '-', '–')
                        if (trimmedRest.isNotEmpty()) {
                            cur = trimmedRest
                            changed = true
                            break
                        }
                    }
                }
            }
            if (changed) continue

            val curLower2 = cur.lowercase()
            for (suffix in trailingAll) {
                val sLower = suffix.lowercase()
                if (curLower2.endsWith(sLower)) {
                    val head = cur.substring(0, cur.length - suffix.length)
                    val firstChar = suffix.first()
                    val boundaryOk = !firstChar.isLetterOrDigit() ||
                        head.isEmpty() ||
                        !head.last().isLetterOrDigit()
                    if (boundaryOk) {
                        val trimmedHead = head.trimEnd(' ', ':', ',', '-', '?', '.')
                        if (trimmedHead.isNotEmpty()) {
                            cur = trimmedHead
                            changed = true
                            break
                        }
                    }
                }
            }
        }
        return cur.trim()
    }

    private fun rewriteWordForms(input: String): String {
        var s = input
        s = SQRT_OF_RE.replace(s) { m -> "sqrt(${stripOuterParens(m.groupValues[1])})" }
        s = SQRT_WORD_OF_RE.replace(s) { m -> "sqrt(${stripOuterParens(m.groupValues[1])})" }
        s = SQRT_BARE_NUM_RE.replace(s) { m -> "sqrt(${m.groupValues[1]})" }
        s = CBRT_OF_RE.replace(s) { m -> "cbrt(${stripOuterParens(m.groupValues[1])})" }
        s = CBRT_BARE_NUM_RE.replace(s) { m -> "cbrt(${m.groupValues[1]})" }
        s = SQUARED_RE.replace(s) { m -> "(${stripOuterParens(m.groupValues[1])})^2" }
        s = CUBED_RE.replace(s) { m -> "(${stripOuterParens(m.groupValues[1])})^3" }
        s = PERCENT_WORD_OF_RE.replace(s) { m -> "${m.groupValues[1]}% of ${m.groupValues[2]}" }
        s = PERCENT_WORD_RE.replace(s) { m -> "${m.groupValues[1]}%" }
        NTH_TERM_OF_AP_RE.matchEntire(s)?.let { m ->
            s = "find the ${m.groupValues[1]}th term of AP ${m.groupValues[2]}"
        }
        return s.replace(Regex("\\s+"), " ").trim()
    }

    private fun stripOuterParens(s: String): String {
        val t = s.trim()
        return if (t.startsWith("(") && t.endsWith(")") && t.length >= 2) {
            t.substring(1, t.length - 1).trim()
        } else {
            t
        }
    }

    private fun extractLastResortSpan(input: String, fillerWords: Set<String>): String? {
        val lowerFillers = fillerWords.map { it.lowercase() }.toSet()
        // Find all candidate math-looking spans containing at least one digit
        val matches = MATH_SPAN_RE.findAll(input)
            .map { it.value.trim(' ', ',', ';', ':') to it.range }
            .filter { (span, _) -> span.any(Char::isDigit) }
            .sortedByDescending { (span, _) -> span.length }
            .toList()

        for ((span, range) in matches) {
            val outside = (input.substring(0, range.first) + " " + input.substring(range.last + 1)).trim()
            if (outside.any { it in charArrayOf('!', '∫', '[', ']', 'π', '⟨', '⟩') }) {
                continue
            }
            val outsideWords = outside.split(Regex("[\\s,.:;?!()]+"))
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
            if (outsideWords.all { it in lowerFillers }) {
                return span
            }
        }
        return null
    }

    private fun sameCanonical(a: String, b: String): Boolean =
        a.replace(Regex("\\s+"), " ").trim().equals(b.replace(Regex("\\s+"), " ").trim(), ignoreCase = true)
}
