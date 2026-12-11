package com.education.offlineslm.adapters.sqlite

/**
 * Converts a raw student question into a safe SQLite FTS5 `MATCH` expression.
 *
 * Wraps each token in double quotes so punctuation (`?`, `:`, `'`, `-`, etc.)
 * never triggers FTS5 syntax errors, and joins terms with `OR` so BM25 ranks
 * chunks with more matching keywords higher without failing on stop words.
 */
object FtsQuerySanitizer {

    private val WHITESPACE = Regex("\\s+")
    private val STRIP_EDGE_PUNCTUATION = Regex("^[\\p{Punct}]+|[\\p{Punct}]+$")

    fun toMatchExpression(rawQuery: String): String {
        val tokens = rawQuery
            .trim()
            .split(WHITESPACE)
            .map { token ->
                token.replace(STRIP_EDGE_PUNCTUATION, "")
                    .replace("\"", "\"\"")
            }
            .filter { it.isNotBlank() }
            .distinct()

        if (tokens.isEmpty()) return ""
        return tokens.joinToString(separator = " OR ") { "\"$it\"" }
    }
}
