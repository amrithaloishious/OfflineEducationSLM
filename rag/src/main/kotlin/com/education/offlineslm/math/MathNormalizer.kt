package com.education.offlineslm.math

import java.text.Normalizer

/**
 * Step 1 of Page 2 ("Normalise maths text"):
 * - Unicode NFC
 * - Tamil digits (U+0BE6–U+0BEF) and all Unicode decimal digits → ASCII 0–9
 * - Symbols: × ⋅ · ✕ → *, ÷ → /, − – — → -, ² → ^2, ³ → ^3, √ → sqrt
 * - Mixed numbers: `2 1/2` → `(2+1/2)`
 * - Thousands separators removed (only when not a system-of-equations comma separator)
 * - Implicit multiplication: `3x`, `2(x+1)`, `(x+1)(x-1)`, `x(x+1)`, `(x+1)2`, `2sqrt(4)`
 *
 * Pure Kotlin, zero Android imports.
 */
object MathNormalizer {
    private val THOUSANDS_GROUP = Regex("(?<=\\d),(?=\\d{2,3}(?!\\d))")
    private val MIXED_NUMBER = Regex("(?<![\\w/.])(\\d+)\\s+(\\d+)\\s*/\\s*(\\d+)(?![\\w/.])")
    private val DIGIT_TIMES_X_DIGIT = Regex("(?<=[\\d)])\\s*[xX]\\s*(?=[\\d(])")
    private val MULTI_SPACE = Regex("\\s+")

    // Known function identifiers that must NOT be split into single-letter variables.
    private val FUNCTION_NAMES = setOf("sqrt")

    private val LEADING_PHRASES = Regex(
        "^(?:(?:please|can\\s+you|could\\s+you|kindly)\\s+)*" +
            "(?:what\\s+is\\s+(?:the\\s+)?(?:value\\s+of\\s+)?|what['’]?s\\s+|calculate\\s+|compute\\s+|evaluate\\s+|work\\s+out\\s+|find\\s+(?:the\\s+)?(?:value\\s+of\\s+)?|solve\\s+(?:for\\s+[a-z]\\s*:?\\s*|the\\s+(?:equation|system)\\s*:?\\s*)?)",
        RegexOption.IGNORE_CASE,
    )

    fun normalize(raw: String): String {
        val nfc = Normalizer.normalize(raw, Normalizer.Form.NFC)
        val sb = StringBuilder(nfc.length)

        var i = 0
        while (i < nfc.length) {
            val cp = nfc.codePointAt(i)
            i += Character.charCount(cp)
            val digit = Character.digit(cp, 10) // handles Tamil U+0BE6..U+0BEF, Devanagari, full-width, etc.
            when {
                digit >= 0 -> sb.append(digit)
                cp == 0x00B2 -> sb.append("^2")
                cp == 0x00B3 -> sb.append("^3")
                cp == 0x00D7 || cp == 0x2715 || cp == 0x22C5 || cp == 0x00B7 -> sb.append('*')
                cp == 0x00F7 -> sb.append('/')
                cp == 0x2212 || cp == 0x2013 || cp == 0x2014 -> sb.append('-')
                cp == 0x221A -> sb.append(" sqrt ")
                cp == 0x2018 || cp == 0x2019 -> sb.append('\'')
                cp == 0x201C || cp == 0x201D -> sb.append('"')
                cp == 0x200B || cp == 0xFEFF || cp == 0x2060 -> {}
                cp == '\n'.code || cp == '\r'.code -> sb.append(';')
                Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> sb.append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }

        var text = sb.toString()
            .replace(MULTI_SPACE, " ")
            .trim()

        // Strip trailing question punctuation and trailing lonely '=' (e.g. "5+3=?").
        // Never strip '!' so factorial syntax like "5!" is rejected cleanly by MathLexer.
        while (text.isNotEmpty() && text.last() in charArrayOf('?', '.')) {
            text = text.dropLast(1).trimEnd()
        }
        if (text.endsWith('=') && text.count { it == '=' } == 1) {
            text = text.dropLast(1).trimEnd()
        }

        // Remove thousands separators only when this is NOT a system of equations with multiple '='.
        if (text.count { it == '=' } < 2) {
            text = THOUSANDS_GROUP.replace(text, "")
        }

        // Convert mixed numbers `2 1/2` -> `(2+1/2)` (only when numerator < denominator or clear space).
        text = MIXED_NUMBER.replace(text) { m ->
            val whole = m.groupValues[1]
            val num = m.groupValues[2]
            val den = m.groupValues[3]
            "($whole+$num/$den)"
        }

        // Handle explicit `3 x 4` multiplication between numbers/brackets (never inside algebra like `3x = 6`).
        if (!text.contains('=')) {
            text = DIGIT_TIMES_X_DIGIT.replace(text, " * ")
        } else {
            // In equations, only treat `x` as multiply when flanked by digits with spaces: `3 x 4`.
            text = Regex("(?<=\\d)\\s+[xX]\\s+(?=\\d)").replace(text, " * ")
        }

        return text.replace(MULTI_SPACE, " ").trim()
    }

    /**
     * Strips harmless outer command phrases for standalone math queries.
     * Leaves polynomial command words (`factorise`, `zeroes`, `roots`) intact for [MathParser].
     */
    fun stripLeadingPhrase(normalized: String): String {
        val trimmed = normalized.trim()
        // Keep polynomial task headers intact.
        val lower = trimmed.lowercase()
        if (lower.startsWith("factoris") || lower.startsWith("factoriz") ||
            lower.startsWith("zeroes ") || lower.startsWith("zeros ") ||
            lower.startsWith("roots ") || lower.contains("zeroes of") ||
            lower.contains("zeros of") || lower.contains("roots of")
        ) {
            return trimmed
        }
        val stripped = LEADING_PHRASES.replaceFirst(trimmed, "").trim()
        return stripped.ifEmpty { trimmed }
    }

    /**
     * Inserts explicit `*` tokens for implicit multiplication:
     * `3x` -> `3*x`, `2(x+1)` -> `2*(x+1)`, `(x+1)(x-1)` -> `(x+1)*(x-1)`,
     * `x(x+1)` -> `x*(x+1)`, `(x+1)2` -> `(x+1)*2`, `2sqrt(4)` -> `2*sqrt(4)`.
     */
    fun insertImplicitMultiplication(tokens: List<MathToken>): List<MathToken> {
        if (tokens.size < 2) return tokens
        val out = ArrayList<MathToken>(tokens.size + 4)
        for (i in tokens.indices) {
            val cur = tokens[i]
            if (i > 0) {
                val prev = tokens[i - 1]
                if (needsMultiply(prev, cur)) {
                    out += MathToken.Op('*')
                }
            }
            out += cur
        }
        return out
    }

    private fun needsMultiply(prev: MathToken, cur: MathToken): Boolean {
        val prevIsValue = prev is MathToken.Number ||
            prev is MathToken.RParen ||
            prev is MathToken.Percent ||
            (prev is MathToken.Ident && prev.name !in FUNCTION_NAMES && prev.name != "of")

        val curStartsValue = cur is MathToken.LParen ||
            cur is MathToken.Number ||
            (cur is MathToken.Ident && cur.name != "of")

        if (!prevIsValue || !curStartsValue) return false
        // Don't insert * between two adjacent numbers (e.g., "2 3" should be rejected as syntax error, not 2*3!).
        if (prev is MathToken.Number && cur is MathToken.Number) return false
        return true
    }
}
