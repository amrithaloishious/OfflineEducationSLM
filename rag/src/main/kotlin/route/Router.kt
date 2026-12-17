package route

import text.ExpressionText

sealed interface Route {
    data class UseCalculator(
        val expression: String,
        val strictMath: Boolean = false,
    ) : Route
    data object Greeting : Route
    data object Retrieval : Route
}

/**
 * Step 4 of the query pipeline. Deliberately conservative: a question goes to the calculator
 * only if, after removing lead-in words ("what is", "calculate"), the WHOLE remainder is
 * numbers, operators, brackets, "%", "of", "sqrt" or "cbrt". Anything with other words
 * (concepts, word problems, algebra like "2x + 3 = 7") goes to retrieval.
 */
class Router {

    fun route(raw: String): Route {
        val trimmedRaw = ExpressionText.normalize(raw).lowercase().trim()
        if (isGreeting(trimmedRaw)) {
            return Route.Greeting
        }

        // Check for explicit algebra / equation / system / polynomial commands before arithmetic stripping
        detectAlgebraOrEquation(trimmedRaw)?.let { expr ->
            return Route.UseCalculator(expr, strictMath = true)
        }

        if (calc.NaturalMathQuery.matches(trimmedRaw)) {
            return Route.UseCalculator(trimmedRaw, strictMath = true)
        }

        var t = trimmedRaw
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

    private fun isGreeting(lower: String): Boolean {
        val cleaned = lower.trimEnd('!', '.', '?', ' ')
        return cleaned in GREETINGS || GREETING_REGEX.matches(cleaned)
    }

    private fun detectAlgebraOrEquation(lower: String): String? {
        val cleaned = lower.trimEnd('?', '.', '!', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return null

        // Comma-separated system of equations, e.g. "x+2y=12, 4x+3y=8" or "solve x+2y=12, 4x+3y=8"
        val withoutPrefix = ALGEBRA_PREFIX.replaceFirst(cleaned, "").trim()
        if (withoutPrefix.contains(',') && withoutPrefix.contains('=') && HAS_VARIABLE.containsMatchIn(withoutPrefix)) {
            val parts = withoutPrefix.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2 && parts.all { it.contains('=') && HAS_VARIABLE.containsMatchIn(it) }) {
                return parts.joinToString(", ")
            }
        }

        // Single equation with '=' and a variable, e.g. "3x + 8 = 22", "solve for x: 3x + 8 = 22", "2x + 3 = 7"
        if (withoutPrefix.contains('=') && !withoutPrefix.endsWith('=') && HAS_VARIABLE.containsMatchIn(withoutPrefix)) {
            if (EQUATION_EXPR.matches(withoutPrefix)) {
                return withoutPrefix
            }
            if (ALGEBRA_PREFIX.containsMatchIn(cleaned)) {
                return withoutPrefix
            }
        }

        // Explicit solve / simplify / factorise with a math expression
        val cmdMatch = ALGEBRA_CMD.find(cleaned)
        if (cmdMatch != null) {
            val cmd = cmdMatch.groupValues[1]
            val rest = cmdMatch.groupValues[2].trim()
            val looksMath = rest.isNotEmpty() &&
                EQUATION_OR_POLY_CHARS.matches(rest) &&
                (HAS_DIGIT.containsMatchIn(rest) || rest.contains('=') || rest.contains('^'))
            if (looksMath) {
                return if (cmd.startsWith("factor")) "factorise $rest"
                else if (cmd == "simplify") "simplify $rest"
                else rest
            }
        }

        return null
    }

    private fun rewriteWords(s: String): String {
        var t = s
        for ((regex, replacement) in REWRITES) t = regex.replace(t, replacement)
        return t
    }

    private companion object {
        val SPACES = Regex("\\s+")
        val HAS_DIGIT = Regex("[0-9]")
        val HAS_VARIABLE = Regex("[a-z]")
        val LEGAL = Regex("^(?:[0-9+\\-*/^%().\\s]|sqrt|cbrt|of)+$")
        // a real operator: + * / ^ %, a root, or a minus sitting between two operands
        val HAS_OPERATOR = Regex("[+*/^%]|sqrt|cbrt|(?<=[\\d)])\\s*-\\s*(?=[\\d(.-])")

        val GREETINGS = setOf(
            "hi", "hii", "hiii", "hello", "hey", "heya", "yo",
            "good morning", "good afternoon", "good evening", "good night",
            "thanks", "thank you", "thx", "bye", "goodbye", "ok", "okay",
            "வணக்கம்", "நன்றி"
        )
        val GREETING_REGEX = Regex("^(?:hi+|hello+|hey+)(?:\\s+(?:there|bot|assistant|tutor))?$")

        val ALGEBRA_PREFIX = Regex(
            "^(?:(?:please|can you|could you)\\s+)*" +
                "(?:solve(?:\\s+for\\s+[a-z])?|find\\s+(?:the\\s+)?(?:value\\s+of\\s+)?[a-z](?:\\s*,\\s*[a-z])?(?:\\s+(?:in|from|for))?|simplify|factori[sz]e)" +
                "[\\s:]*"
        )
        val ALGEBRA_CMD = Regex(
            "^(?:(?:please|can you|could you)\\s+)*" +
                "(solve|simplify|factori[sz]e)(?:\\s+for\\s+[a-z])?[\\s:]+(.+)$"
        )
        val EQUATION_EXPR = Regex("^[0-9a-z+\\-*/^().\\s]+=[0-9a-z+\\-*/^().\\s]+$")
        val EQUATION_OR_POLY_CHARS = Regex("^[0-9a-z+\\-*/^().=,\\s]+$")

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
