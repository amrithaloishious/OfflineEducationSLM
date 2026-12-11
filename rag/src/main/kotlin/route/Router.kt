package route

import text.ExpressionText

sealed interface Route {
    data class UseCalculator(val expression: String) : Route
    object Retrieval : Route
}

/**
 * Step 4 of the query pipeline. Deliberately conservative: a question goes to the calculator
 * only if, after removing lead-in words ("what is", "calculate"), the WHOLE remainder is
 * numbers, operators, brackets, "%", "of", "sqrt" or "cbrt". Anything with other words
 * (concepts, word problems, algebra like "2x + 3 = 7") goes to retrieval.
 */
class Router {

    fun route(raw: String): Route {
        var t = ExpressionText.normalize(raw).lowercase()
        t = LEAD_IN.replaceFirst(t, "")
        t = rewriteWords(t)
        t = t.trimEnd('?', '=', '.', '!', ' ')
        t = SPACES.replace(t, " ").trim()

        if (t.isNotEmpty() && calc.UnitConverter.isConversionQuery(t)) {
            return Route.UseCalculator(t)
        }

        if (t.isEmpty() || !LEGAL.matches(t) || !HAS_DIGIT.containsMatchIn(t) || !HAS_OPERATOR.containsMatchIn(t)) {
            return Route.Retrieval
        }
        return Route.UseCalculator(t)
    }

    private fun rewriteWords(s: String): String {
        var t = s
        for ((regex, replacement) in REWRITES) t = regex.replace(t, replacement)
        return t
    }

    private companion object {
        val SPACES = Regex("\\s+")
        val HAS_DIGIT = Regex("[0-9]")
        val LEGAL = Regex("^(?:[0-9+\\-*/^%().\\s]|sqrt|cbrt|of)+$")
        // a real operator: + * / ^ %, a root, or a minus sitting between two operands
        val HAS_OPERATOR = Regex("[+*/^%]|sqrt|cbrt|(?<=[\\d)])\\s*-\\s*(?=[\\d(.-])")

        val LEAD_IN = Regex(
            "^(?:(?:please|can you|could you|kindly)\\s+)*" +
                "(?:what\\s+is|what['\u2019]?s|how\\s+much\\s+is|calculate|compute|evaluate|work\\s+out|solve|simplify|find|convert|tell\\s+me)" +
                "[\\s:]+(?:(?:the\\s+)?(?:value|result|answer)\\s+(?:of|to)\\s+)?(?:the\\s+)?"
        )

        val REWRITES: List<Pair<Regex, String>> = listOf(
            Regex("\\b(?:raised\\s+to\\s+(?:the\\s+power\\s+(?:of\\s+)?)?|to\\s+the\\s+power\\s+(?:of\\s+)?)") to " ^ ",
            Regex("\\bsquare\\s+root\\s+of\\b") to " sqrt ",
            Regex("\\bcube\\s+root\\s+of\\b") to " cbrt ",
            Regex("(\\d[\\d.]*)\\s*squared\\b") to "$1^2",
            Regex("(\\d[\\d.]*)\\s*cubed\\b") to "$1^3",
            Regex("\\bper\\s*cent\\b|\\bpercent(?:age)?\\b") to " % ",
            Regex("\\bplus\\b") to " + ",
            Regex("\\bminus\\b") to " - ",
            Regex("\\b(?:multiplied\\s+by|times)\\b") to " * ",
            Regex("\\bdivided\\s+by\\b") to " / ",
        )
    }
}
