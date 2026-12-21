package com.education.offlineslm.pipeline

import java.text.Normalizer

/**
 * Stage 1: Pure rule-based pre-processing.
 * - Normalizes Unicode to NFC (matching pack builder normalization).
 * - Strips invisible junk while ALWAYS preserving ZWJ (U+200D) and ZWNJ (U+200C) for Tamil shaping.
 * - Collapses horizontal whitespace.
 * - Splits into segments on `?`, `—`, and newlines.
 * - Trims to [PipelineConfig.maxInputLength] code points.
 */
object PipelinePreprocessor {

    fun process(raw: String, config: PipelineConfig = PipelineConfig.DEFAULT): PreprocessedInput {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)

        val sb = StringBuilder(nfc.length)
        var i = 0
        while (i < nfc.length) {
            val cp = nfc.codePointAt(i)
            i += Character.charCount(cp)
            when {
                // Keep ZWJ/ZWNJ for Tamil & Indic shaping even if ever misconfigured.
                cp == 0x200C || cp == 0x200D -> sb.appendCodePoint(cp)
                cp in config.strippedInvisibleCodePoints -> {}
                cp == '\r'.code -> {
                    // Collapse CRLF / CR into a single '\n'
                    if (sb.isEmpty() || sb[sb.length - 1] != '\n') sb.append('\n')
                }
                cp == '\n'.code -> sb.append('\n')
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> sb.append(' ')
                Character.getType(cp) == Character.CONTROL.toInt() -> {}
                else -> sb.appendCodePoint(cp)
            }
        }

        // Collapse spaces on each line and trim line edges, preserving '\n' for segment splitting.
        val normalizedWithLines = sb.toString()
            .split('\n')
            .joinToString("\n") { line -> line.replace(MULTI_SPACE, " ").trim() }
            .trim()

        val totalCodePoints = normalizedWithLines.codePointCount(0, normalizedWithLines.length)
        val truncated = totalCodePoints > config.maxInputLength
        val trimmedWithLines = if (truncated) {
            val endIndex = normalizedWithLines.offsetByCodePoints(0, config.maxInputLength)
            normalizedWithLines.substring(0, endIndex).trimEnd()
        } else {
            normalizedWithLines
        }

        val followUpRegexes = config.imperativeFollowUpPatterns.map {
            Regex(it, RegexOption.IGNORE_CASE)
        }
        val segments = splitSegments(trimmedWithLines, config.segmentDelimiters, followUpRegexes)

        val cleaned = trimmedWithLines
            .replace('\n', ' ')
            .replace(MULTI_SPACE, " ")
            .trim()

        return PreprocessedInput(
            original = raw,
            cleaned = cleaned,
            segments = segments,
            originalLength = totalCodePoints,
            truncated = truncated,
        )
    }

    /**
     * Splits text on configured delimiters (`?`, `—`, newlines), keeping delimiter-less
     * non-empty meaningful segments (punctuation-only fragments dropped).
     * Imperative follow-ups (e.g. "சான்றுடன் விளக்குக.") without their own `?` are
     * merged back into the preceding segment so they do not trigger MULTI_QUESTION.
     */
    private fun splitSegments(
        text: String,
        delimiters: Set<Char>,
        followUpRegexes: List<Regex>,
    ): List<String> {
        if (text.isBlank()) return emptyList()
        val rawSegments = mutableListOf<Pair<String, Char?>>()
        val current = StringBuilder()

        for (ch in text) {
            if (ch in delimiters) {
                val seg = current.toString().replace(MULTI_SPACE, " ").trim()
                if (seg.isNotEmpty() && hasContent(seg)) {
                    rawSegments += seg to ch
                }
                current.setLength(0)
            } else {
                current.append(ch)
            }
        }
        val tail = current.toString().replace(MULTI_SPACE, " ").trim()
        if (tail.isNotEmpty() && hasContent(tail)) {
            rawSegments += tail to null
        }

        val merged = mutableListOf<String>()
        for ((seg, trailingDelim) in rawSegments) {
            val isFollowUp = merged.isNotEmpty() &&
                trailingDelim != '?' &&
                followUpRegexes.any { it.matches(seg) }
            if (isFollowUp) {
                val prev = merged.removeAt(merged.lastIndex)
                merged += "$prev? $seg"
            } else {
                merged += seg
            }
        }
        return merged
    }

    private fun hasContent(segment: String): Boolean {
        var i = 0
        while (i < segment.length) {
            val cp = segment.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isLetterOrDigit(cp)) return true
        }
        return false
    }

    private val MULTI_SPACE = Regex(" {2,}")
}
