package route

import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.Route as PipelineRoute
import text.ExpressionText

sealed interface Route {
    data class UseCalculator(
        val expression: String,
        val strictMath: Boolean = false,
    ) : Route
    data object Greeting : Route
    data object DirectSlm : Route
    data object Retrieval : Route
}

/**
 * Explicit routing policy configuration controlling when queries go to:
 * - [Route.Greeting] (conversational greetings/thanks)
 * - [Route.UseCalculator] (deterministic arithmetic, algebra, unit conversions, domain math)
 * - [Route.DirectSlm] (simple mathematical operational questions with concrete numbers, e.g. "What is a multiple of 5?")
 * - [Route.Retrieval] (conceptual math questions, word problems, textbook Q&A, non-English/Tamil queries)
 */
data class RoutingPolicy(
    val enableDirectSlmForSimpleOps: Boolean = true,
    val maxDirectSlmWords: Int = 14,
) {
    companion object {
        val DEFAULT = RoutingPolicy()
    }
}

/**
 * Step 4 of the query pipeline. Routes each query to the narrowest safe handler:
 *   1. Greetings -> [Route.Greeting]
 *   2. Non-Latin / conceptual mathematical questions -> [Route.Retrieval]
 *   3. Exact equations, domain calculations, unit conversions, and arithmetic expressions -> [Route.UseCalculator]
 *   4. Simple operational math questions on concrete numbers -> [Route.DirectSlm]
 *   5. Everything else (word problems, textbook concepts, general queries) -> [Route.Retrieval]
 */
class Router(
    private val policy: RoutingPolicy = RoutingPolicy.DEFAULT,
) {

    /**
     * v3 Architecture Stage 5: deterministic Intent -> Route mapping.
     * - CALCULATION / EQUATION -> MATH_ENGINE
     * - WORD_PROBLEM -> WORD_PROBLEM
     * - DEFINITION / LESSON_FACT -> TAMIL_LOOKUP
     * - CONCEPT -> CONCEPT_RETRIEVAL
     */
    fun routeIntent(intent: Intent): PipelineRoute = when (intent) {
        Intent.CALCULATION, Intent.EQUATION -> PipelineRoute.MATH_ENGINE
        Intent.WORD_PROBLEM -> PipelineRoute.WORD_PROBLEM
        Intent.DEFINITION, Intent.LESSON_FACT -> PipelineRoute.TAMIL_LOOKUP
        Intent.CONCEPT -> PipelineRoute.CONCEPT_RETRIEVAL
    }

    /**
     * Legacy raw-string router kept until the v3 pipeline replaces all callers.
     */
    fun route(raw: String): Route {
        val trimmedRaw = ExpressionText.normalize(raw).lowercase().trim()
        if (trimmedRaw.isEmpty()) {
            return Route.Retrieval
        }
        if (isGreeting(trimmedRaw)) {
            return Route.Greeting
        }
        // Non-Latin prose (e.g. Tamil textbook or math queries) always uses textbook retrieval;
        // pure Tamil-digit expressions (e.g. "௧௨ + ௩") are already ASCII after ExpressionText.normalize.
        if (hasNonLatinLetters(trimmedRaw)) {
            return Route.Retrieval
        }
        // Conceptual mathematical questions (definitions, theorems, proofs, explanations) always use retrieval.
        if (isConceptualMathQuestion(trimmedRaw)) {
            return Route.Retrieval
        }

        tryRouteCalculator(trimmedRaw)?.let { return it }

        if (policy.enableDirectSlmForSimpleOps && isSimpleOperationalMath(trimmedRaw)) {
            return Route.DirectSlm
        }

        return Route.Retrieval
    }

    private fun tryRouteCalculator(trimmedRaw: String): Route.UseCalculator? {
        // 1. Explicit algebra / equation / system / polynomial commands
        detectAlgebraOrEquation(trimmedRaw)?.let { expr ->
            return Route.UseCalculator(expr, strictMath = true)
        }

        // 2. Structured domain operations (HCF, LCM, prime factors, primality, tables, AP, interest, geometry)
        if (calc.NaturalMathQuery.matches(trimmedRaw)) {
            return Route.UseCalculator(trimmedRaw, strictMath = true)
        }

        // 3. Arithmetic expressions & unit conversions after stripping conversational lead-ins
        var t = trimmedRaw
        t = LEAD_IN.replaceFirst(t, "")
        t = unwrapOuterQuotes(t)
        t = rewriteBinaryPhrases(t)
        t = ARITHMETIC_WRAPPER_PREFIX.replaceFirst(t, "")
        t = unwrapOuterQuotes(t)
        t = rewriteWords(t)
        t = t.trimEnd('?', '=', '.', '!', ' ')
        t = unwrapOuterQuotes(t)
        t = SPACES.replace(t, " ").trim()

        if (t.isNotEmpty() && calc.UnitConverter.isConversionQuery(t)) {
            return Route.UseCalculator(t)
        }

        if (t.isNotEmpty() && LEGAL.matches(t) && HAS_DIGIT.containsMatchIn(t) && HAS_OPERATOR.containsMatchIn(t)) {
            return Route.UseCalculator(t)
        }
        return null
    }

    private fun hasNonLatinLetters(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isLetter(cp) && Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN) {
                return true
            }
        }
        return false
    }

    private fun isConceptualMathQuestion(lower: String): Boolean {
        val cleaned = lower.trimEnd('?', '.', '!', ' ').replace(SPACES, " ").trim()
        if (CONCEPTUAL_INDICATORS.any { it.containsMatchIn(cleaned) }) {
            return true
        }
        // "What is/are (a/an/the) <concept>" with no digits (e.g. "What is a multiple?", "What is a square root?")
        if (!HAS_DIGIT.containsMatchIn(cleaned) && CONCEPT_DEFINITION_REGEX.matches(cleaned)) {
            return true
        }
        return false
    }

    private fun isSimpleOperationalMath(lower: String): Boolean {
        if (!HAS_DIGIT.containsMatchIn(lower)) return false
        val cleaned = lower.trimEnd('?', '.', '!', ' ').replace(SPACES, " ").trim()
        val words = cleaned.split(SPACES).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > policy.maxDirectSlmWords) return false
        if (WORD_PROBLEM_MARKERS.containsMatchIn(cleaned)) return false
        return SIMPLE_OPERATIONAL_PATTERNS.any { it.matches(cleaned) }
    }

    private fun unwrapOuterQuotes(s: String): String {
        var cur = s.trim()
        while (cur.length >= 2 &&
            ((cur.startsWith('\'') && cur.endsWith('\'')) || (cur.startsWith('"') && cur.endsWith('"')))
        ) {
            cur = cur.substring(1, cur.length - 1).trim()
        }
        return cur
    }

    private fun rewriteBinaryPhrases(s: String): String {
        var t = s.trim()
        for ((regex, replacement) in BINARY_PHRASE_REWRITES) {
            val m = regex.matchEntire(t)
            if (m != null) {
                t = regex.replace(t, replacement)
                break
            }
        }
        return t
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
                "(?:(?:what|waht)(?:\\s+is)+|what['\u2019]?s|how\\s+much\\s+is|calculate|compute|evaluate|work\\s+out|solve|simplify|find|convert|tell\\s+me|give\\s+me)" +
                "[\\s:]+(?:(?:the\\s+)?(?:value|result|answer|total|expression)\\s+(?:of|to|for)\\s+)?(?:the\\s+)?"
        )

        val ARITHMETIC_WRAPPER_PREFIX = Regex(
            "^(?:(?:the\\s+)?(?:multiple|product)\\s+of\\s+)"
        )

        val BINARY_PHRASE_REWRITES: List<Pair<Regex, String>> = listOf(
            Regex("^(?:the\\s+)?product\\s+of\\s+(-?\\d+(?:\\.\\d+)?)\\s+and\\s+(-?\\d+(?:\\.\\d+)?)[?.!\\s]*$") to "$1 * $2",
            Regex("^(?:the\\s+)?sum\\s+of\\s+(-?\\d+(?:\\.\\d+)?)\\s+and\\s+(-?\\d+(?:\\.\\d+)?)[?.!\\s]*$") to "$1 + $2",
            Regex("^(?:the\\s+)?difference\\s+(?:between|of)\\s+(-?\\d+(?:\\.\\d+)?)\\s+and\\s+(-?\\d+(?:\\.\\d+)?)[?.!\\s]*$") to "$1 - $2",
            Regex("^(?:the\\s+)?quotient\\s+of\\s+(-?\\d+(?:\\.\\d+)?)\\s+(?:and|by)\\s+(-?\\d+(?:\\.\\d+)?)[?.!\\s]*$") to "$1 / $2",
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

        val CONCEPTUAL_INDICATORS: List<Regex> = listOf(
            Regex("\\b(?:explain|define|describe|state|prove|derive|verify|demonstrate|illustrate|compare|distinguish)\\b"),
            Regex("\\bwhy\\s+(?:is|are|do|does|did|can|cannot|can't|would|should)\\b"),
            Regex("\\bhow\\s+(?:do\\s+you\\s+(?:define|explain|prove|derive)|does|is\\s+.*\\s+defined)\\b"),
            Regex("\\b(?:meaning\\s+of|definition\\s+of|relationship\\s+between|concept\\s+of|propert(?:y|ies)\\s+of|theorem|lemma|axiom|postulate|corollary|formula\\s+for|in\\s+(?:your|the)\\s+textbook|according\\s+to)\\b"),
            Regex("\\bdifference\\s+between\\s+(?!-?\\d+(?:\\.\\d+)?\\s+and\\s+-?\\d+(?:\\.\\d+)?[?.!\\s]*$)"),
            Regex("\\bwhat\\s+(?:does|do)\\b.*\\b(?:mean|state|say|represent)\\b"),
        )

        val CONCEPT_DEFINITION_REGEX = Regex(
            "^(?:what\\s+(?:is|are)|tell\\s+me\\s+about)\\s+(?:an?|the)?\\s*[a-z\\s()-]+$"
        )

        val WORD_PROBLEM_MARKERS = Regex(
            "\\b(?:rupees|rs|dollars|cost|price|pens?|pencils?|books?|train|cars?|bus|speed|hours?|minutes?|seconds?|days?|years?|age|virus|bacteria|students?|workers?|tank|biscuits?|jacket|discount|profit|salary|round\\s+of|field|triangle|circle|rectangle|square|cube|sphere|cone|cylinder|polynomial|equation|quadratic|ap|arithmetic\\s+progression)\\b"
        )

        val SIMPLE_OPERATIONAL_PATTERNS: List<Regex> = listOf(
            // "What is a multiple of 5?", "What is the multiple of 5?", "Name a multiple of 9"
            Regex("^(?:(?:please|can you|could you|tell me|give me|name|find|write|what(?:\\s+is|\\s+are|'s)|waht(?:\\s+is|\\s+are))\\s+)*(?:a|an|the|one|any)?\\s*multiple\\s+of\\s+(-?\\d+(?:\\.\\d+)?)$"),
            // "What are multiples of 6?", "What are the first 5 multiples of 6?", "List multiples of 8"
            Regex("^(?:(?:please|can you|could you|tell me|give me|list|find|write|what\\s+are)\\s+)*(?:the\\s+)?(?:first\\s+\\d+\\s+)?multiples\\s+of\\s+(-?\\d+(?:\\.\\d+)?)(?:\\s*(?:and|,)\\s*(-?\\d+(?:\\.\\d+)?))*$"),
            // "What are common multiples of 4 and 6?"
            Regex("^(?:(?:please|can you|could you|tell me|give me|list|find|write|what\\s+(?:is\\s+a|are(?:\\s+the)?))\\s+)*(?:first\\s+\\d+\\s+)?common\\s+multiples?\\s+of\\s+(-?\\d+(?:\\.\\d+)?)(?:\\s*(?:and|,)\\s*(-?\\d+(?:\\.\\d+)?))+$"),
            // "What are the factors of 12?", "What is a factor of 15?" (non-prime factors)
            Regex("^(?:(?:please|can you|could you|tell me|give me|list|find|write|name|what\\s+(?:is\\s+(?:a|one|any)|are(?:\\s+the)?))\\s+)*(?:all\\s+)?factors?\\s+of\\s+(\\d+)$"),
            // "What are common factors of 12 and 18?"
            Regex("^(?:(?:please|can you|could you|tell me|give me|list|find|write|what\\s+(?:is\\s+(?:a|one)|are(?:\\s+the)?))\\s+)*common\\s+factors?\\s+of\\s+\\d+(?:\\s*(?:and|,)\\s*\\d+)+$"),
            // "Is 14 even?", "Is 7 even or odd?"
            Regex("^is\\s+(-?\\d+)\\s+(?:an?\\s+)?(?:even|odd)(?:\\s+number)?(?:\\s+or\\s+(?:an?\\s+)?(?:even|odd)(?:\\s+number)?)?$"),
            // "What are the even numbers between 1 and 10?"
            Regex("^(?:(?:what\\s+are(?:\\s+the)?|list(?:\\s+the)?|write(?:\\s+the)?|find(?:\\s+the)?|give(?:\\s+me)?(?:\\s+the)?)\\s+)?(?:even|odd)\\s+numbers?\\s+(?:between|from)\\s+(-?\\d+)\\s+(?:and|to)\\s+(-?\\d+)$"),
            // "What is the successor/predecessor/reciprocal/opposite of 99?"
            Regex("^(?:(?:what\\s+is(?:\\s+the)?|find(?:\\s+the)?|give(?:\\s+me)?(?:\\s+the)?)\\s+)?(?:successor|predecessor|opposite|additive\\s+inverse|reciprocal|multiplicative\\s+inverse)\\s+of\\s+(-?\\d+(?:[./]\\d+)?)$"),
            // "What is double of 15?", "What is half of 50?", "Twice 7"
            Regex("^(?:(?:what\\s+is(?:\\s+the)?|find(?:\\s+the)?)\\s+)?(?:double|twice|triple|half)\\s+(?:of\\s+)?(-?\\d+(?:\\.\\d+)?)$"),
            // "Round 47 to the nearest ten"
            Regex("^(?:round(?:\\s+off)?)\\s+(-?\\d+(?:\\.\\d+)?)\\s+to\\s+(?:the\\s+)?nearest\\s+(?:ten|tens|hundred|hundreds|thousand|thousands|integer|whole\\s+number|\\d+\\s+decimal\\s+places?)$"),
            // "What is the place value of 5 in 352?"
            Regex("^(?:(?:what\\s+is(?:\\s+the)?|find(?:\\s+the)?)\\s+)?place\\s+value\\s+of\\s+\\d\\s+in\\s+\\d+(?:\\.\\d+)?$"),
            // "Write 345 in expanded form"
            Regex("^(?:write|express)\\s+\\d+\\s+in\\s+expanded\\s+form$"),
            // "Which is greater, 3/4 or 2/3?"
            Regex("^(?:which\\s+(?:is|number\\s+is)\\s+(?:greater|larger|bigger|smaller|less)|compare)\\s*[:,]?\\s*-?\\d+(?:[./]\\d+)?\\s+(?:or|and|,)\\s+-?\\d+(?:[./]\\d+)?$"),
            // "Arrange 8, 3, 12, 1 in ascending order"
            Regex("^(?:arrange|sort|order)\\s+[-?\\d.,/\\s]+(?:in\\s+)?(?:ascending|descending)\\s+order$"),
        )
    }
}
