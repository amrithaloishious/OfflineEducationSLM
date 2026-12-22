package com.education.offlineslm.math

/**
 * Tokens emitted by [MathLexer].
 */
sealed interface MathToken {
    data class Number(val raw: String, val value: Rational) : MathToken
    data class Ident(val name: String) : MathToken
    data class Op(val symbol: Char) : MathToken // + - * / ^
    data object LParen : MathToken
    data object RParen : MathToken
    data object Percent : MathToken
    data object Equals : MathToken
    data object Comma : MathToken
    data object Semicolon : MathToken
}

class MathSyntaxException(val reason: UnsupportedReason, message: String) : RuntimeException(message)

/**
 * Strict tokenizer for the grammar documented in `docs/math-grammar.md`.
 * Splits multi-letter identifiers like `xy` into individual single-letter variables
 * ONLY when they are NOT known keywords (`sqrt`, `of`, `factorise`, `factorize`, `zeroes`, `zeros`, `roots`, `and`, `p`).
 * Rejects unsupported functions (`sin`, `cos`, `tan`, `log`, `ln`, `det`, `lim`, etc.) cleanly.
 */
object MathLexer {
    private val KNOWN_WORDS = setOf("sqrt", "of")
    private val UNSUPPORTED_KEYWORDS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc", "asin", "acos", "atan",
        "log", "ln", "exp", "abs", "mod", "det", "lim", "integral", "derivative",
        "hcf", "lcm", "gcd", "prime", "ap", "gp", "matrix", "vector",
    )

    fun tokenize(input: String, limits: MathLimits): List<MathToken> {
        val tokens = mutableListOf<MathToken>()
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || (c == '.' && i + 1 < input.length && input[i + 1].isDigit()) -> {
                    val start = i
                    var seenDot = false
                    while (i < input.length && (input[i].isDigit() || input[i] == '.')) {
                        if (input[i] == '.') {
                            if (seenDot) throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Invalid number near '$c'.")
                            seenDot = true
                        }
                        i++
                    }
                    val raw = input.substring(start, i)
                    if (raw == ".") throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Invalid number '.'.")
                    val value = Rational.fromDecimalLiteral(raw, limits.maxDigits)
                    tokens += MathToken.Number(raw, value)
                }
                c.isLetter() -> {
                    val start = i
                    while (i < input.length && input[i].isLetter()) i++
                    val word = input.substring(start, i).lowercase()
                    when {
                        word in KNOWN_WORDS -> tokens += MathToken.Ident(word)
                        word in UNSUPPORTED_KEYWORDS -> throw MathSyntaxException(
                            UnsupportedReason.UNSUPPORTED_TYPE,
                            "Unsupported function or keyword: '$word'.",
                        )
                        word.length == 1 -> tokens += MathToken.Ident(word)
                        word.all { it in 'a'..'z' } && word.length <= 3 -> {
                            // E.g. `xy` or `ab` -> treat as implicit product of single-letter vars `x`, `y`.
                            // Wait: forbid obvious English words that aren't variables!
                            if (word in setOf("the", "for", "and", "not", "sum", "all", "are", "was", "has", "can")) {
                                throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Unexpected word '$word'.")
                            }
                            for (ch in word) tokens += MathToken.Ident(ch.toString())
                        }
                        else -> throw MathSyntaxException(
                            UnsupportedReason.UNPARSABLE,
                            "Unexpected word '$word' in expression.",
                        )
                    }
                }
                c in charArrayOf('+', '-', '*', '/', '^') -> {
                    tokens += MathToken.Op(c)
                    i++
                }
                c == '(' -> { tokens += MathToken.LParen; i++ }
                c == ')' -> { tokens += MathToken.RParen; i++ }
                c == '%' -> { tokens += MathToken.Percent; i++ }
                c == '=' -> { tokens += MathToken.Equals; i++ }
                c == ',' -> { tokens += MathToken.Comma; i++ }
                c == ';' -> { tokens += MathToken.Semicolon; i++ }
                c == '!' -> throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Factorials are not supported yet.")
                c == '√' -> { tokens += MathToken.Ident("sqrt"); i++ }
                c == '∫' || c == '⟨' || c == '⟩' || c == '[' || c == ']' || c == 'π' -> {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unsupported symbol '$c'.")
                }
                else -> throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Unexpected character '$c'.")
            }
        }
        return MathNormalizer.insertImplicitMultiplication(tokens)
    }
}

/**
 * Step 2 of Page 2: Strict parser -> typed [Task].
 * Never guesses. Anything outside the documented grammar in `docs/math-grammar.md` returns [MathParseResult.Unsupported].
 */
class MathParser(
    private val limits: MathLimits = MathLimits(),
) {
    private val polyCommandRegex = Regex(
        "^(?:(?:please|can\\s+you|could\\s+you)\\s+)*" +
            "(factori[sz]e|factor|find\\s+(?:the\\s+)?zeroe?s\\s+of|find\\s+(?:the\\s+)?roots?\\s+of|zeroe?s\\s+of|roots?\\s+of|find\\s+(?:the\\s+)?zero\\s+of)" +
            "\\s+(?:the\\s+(?:linear|quadratic|cubic)?\\s*polynomial\\s+)?(?:p\\([a-z]\\)\\s*=\\s*)?(.+)$",
        RegexOption.IGNORE_CASE,
    )

    private val percentageOfRegex = Regex(
        "^([0-9]+(?:\\.[0-9]+)?)\\s*%\\s+of\\s+([0-9]+(?:\\.[0-9]+)?)$",
        RegexOption.IGNORE_CASE,
    )
    private val percentageAdjustRegex = Regex(
        "^([0-9]+(?:\\.[0-9]+)?)\\s*([+-])\\s*([0-9]+(?:\\.[0-9]+)?)\\s*%$"
    )
    private val standalonePercentRegex = Regex("^([+-]?[0-9]+(?:\\.[0-9]+)?)\\s*%$")

    fun parse(raw: String): MathParseResult {
        if (raw.isBlank()) {
            return MathParseResult.Unsupported(UnsupportedReason.EMPTY, "Empty math input.")
        }
        if (raw.length > limits.maxExpressionLength) {
            return MathParseResult.Unsupported(
                UnsupportedReason.TOO_LONG,
                "Expression exceeds the maximum length of ${limits.maxExpressionLength} characters.",
            )
        }

        return try {
            val normalizedFull = MathNormalizer.normalize(raw)
            if (normalizedFull.isBlank()) {
                return MathParseResult.Unsupported(UnsupportedReason.EMPTY, "Empty math input.")
            }

            // 0. Check Phase 2b domain forms first (strictly matched, never guesses).
            DomainMathParser.tryParse(normalizedFull, raw, limits)?.let { return it }

            // 1. Check explicit polynomial commands (factorise, zeroes of, roots of).
            val polyMatch = polyCommandRegex.matchEntire(normalizedFull)
            if (polyMatch != null) {
                val cmdWord = polyMatch.groupValues[1].lowercase()
                val rawPolyStr = polyMatch.groupValues[2].trim()
                val polyStr = rawPolyStr.replace(
                    Regex("\\s+and\\s+verify\\s+(?:the\\s+)?(?:sum\\s+and\\s+product|relationship).*$", RegexOption.IGNORE_CASE),
                    "",
                ).trim()
                val op = when {
                    cmdWord.startsWith("factor") -> PolyOperation.FACTORISE
                    cmdWord.contains("zero") -> PolyOperation.ZEROES
                    else -> PolyOperation.ROOTS
                }
                return parsePolynomialTask(polyStr, op, raw, normalizedFull)
            }

            // 2. Strip harmless outer lead-in phrase (e.g., "What is", "Calculate", "Solve").
            val normalized = MathNormalizer.stripLeadingPhrase(normalizedFull)

            // 3. System of 2 linear equations separated by ',' or ';' (or newline normalized to ';').
            if (normalized.count { it == '=' } >= 2) {
                return parseSystem(normalized, raw)
            }

            // 4. Single equation (linear 1-var, or quadratic/cubic polynomial equation).
            if ('=' in normalized) {
                return parseSingleEquation(normalized, raw)
            }

            // 5. Percentage forms: "15% of 240", "200 + 10%", "15%".
            percentageOfRegex.matchEntire(normalized)?.let { m ->
                val p = Rational.fromDecimalLiteral(m.groupValues[1], limits.maxDigits)
                val base = Rational.fromDecimalLiteral(m.groupValues[2], limits.maxDigits)
                return MathParseResult.Parsed(
                    Task.Percentage(PercentageKind.OF, p, base, normalized = normalized, original = raw)
                )
            }
            percentageAdjustRegex.matchEntire(normalized)?.let { m ->
                val base = Rational.fromDecimalLiteral(m.groupValues[1], limits.maxDigits)
                val sign = m.groupValues[2]
                val p = Rational.fromDecimalLiteral(m.groupValues[3], limits.maxDigits)
                val kind = if (sign == "+") PercentageKind.INCREASE_BY else PercentageKind.DECREASE_BY
                return MathParseResult.Parsed(
                    Task.Percentage(kind, p, base, normalized = normalized, original = raw)
                )
            }
            standalonePercentRegex.matchEntire(normalized)?.let { m ->
                val p = Rational.fromDecimalLiteral(m.groupValues[1], limits.maxDigits)
                return MathParseResult.Parsed(
                    Task.Percentage(PercentageKind.STANDALONE, p, null, normalized = normalized, original = raw)
                )
            }

            // 6. Pure arithmetic expression (no free variables).
            val tokens = MathLexer.tokenize(normalized, limits)
            if (tokens.isEmpty()) {
                return MathParseResult.Unsupported(UnsupportedReason.EMPTY, "Empty math expression.")
            }
            if (tokens.any { it is MathToken.Comma || it is MathToken.Semicolon || it is MathToken.Equals }) {
                return MathParseResult.Unsupported(UnsupportedReason.UNPARSABLE, "Unexpected separator in expression.")
            }
            if (tokens.any { it is MathToken.Percent }) {
                return MathParseResult.Unsupported(
                    UnsupportedReason.UNSUPPORTED_TYPE,
                    "Unsupported percentage expression; try '15% of 240' or '200 + 10%'.",
                )
            }
            val expr = ExprParser(tokens).parseAll()
            val vars = collectVars(expr)
            if (vars.isNotEmpty()) {
                return MathParseResult.Unsupported(
                    UnsupportedReason.UNSUPPORTED_TYPE,
                    "Expression contains variable '${vars.first()}'. Did you mean an equation (=) or factorise command?",
                )
            }
            MathParseResult.Parsed(Task.Arithmetic(expr, normalized, raw))
        } catch (e: MathSyntaxException) {
            MathParseResult.Unsupported(e.reason, e.message ?: "Unable to parse math expression.")
        } catch (e: MathLimitException) {
            MathParseResult.Unsupported(UnsupportedReason.LIMIT_EXCEEDED, e.message ?: "Number exceeds limits.")
        } catch (e: MathDomainException) {
            MathParseResult.Unsupported(UnsupportedReason.DIVISION_BY_ZERO, e.message ?: "Invalid math operation.")
        } catch (_: IllegalArgumentException) {
            MathParseResult.Unsupported(UnsupportedReason.UNPARSABLE, "Unable to parse math expression.")
        }
    }

    private fun parseSystem(normalized: String, original: String): MathParseResult {
        val cleaned = normalized
            .replace(Regex("\\s+and\\s+", RegexOption.IGNORE_CASE), ";")
            .trim()
        val parts = cleaned.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size == 1 && normalized.count { it == '=' } >= 2) {
            return MathParseResult.Unsupported(
                UnsupportedReason.AMBIGUOUS,
                "Chained equations with multiple '=' signs are ambiguous.",
            )
        }
        if (parts.size != 2) {
            return MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Only systems of exactly 2 linear equations are supported.",
            )
        }
        val eqs = parts.map { eqStr ->
            val sides = eqStr.split('=')
            if (sides.size != 2 || sides[0].isBlank() || sides[1].isBlank()) {
                return MathParseResult.Unsupported(UnsupportedReason.UNPARSABLE, "Invalid equation: '$eqStr'.")
            }
            val left = ExprParser(MathLexer.tokenize(sides[0].trim(), limits)).parseAll()
            val right = ExprParser(MathLexer.tokenize(sides[1].trim(), limits)).parseAll()
            left to right
        }
        val allVars = (collectVars(eqs[0].first) + collectVars(eqs[0].second) +
            collectVars(eqs[1].first) + collectVars(eqs[1].second)).sorted()
        if (allVars.size != 2) {
            return MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "A system must contain exactly 2 variables.",
            )
        }
        val v1 = allVars[0]
        val v2 = allVars[1]
        // Ensure both equations are strictly linear in (v1, v2).
        extractLinearTwoVar(eqs[0].first, v1, v2)
        extractLinearTwoVar(eqs[0].second, v1, v2)
        extractLinearTwoVar(eqs[1].first, v1, v2)
        extractLinearTwoVar(eqs[1].second, v1, v2)

        return MathParseResult.Parsed(
            Task.LinearSystem(
                var1 = v1,
                var2 = v2,
                eq1Left = eqs[0].first,
                eq1Right = eqs[0].second,
                eq2Left = eqs[1].first,
                eq2Right = eqs[1].second,
                normalized = normalized,
                original = original,
            )
        )
    }

    private fun parseSingleEquation(normalized: String, original: String): MathParseResult {
        val sides = normalized.split('=')
        if (sides.size != 2) {
            return MathParseResult.Unsupported(
                UnsupportedReason.AMBIGUOUS,
                "Equations must have exactly one '=' sign.",
            )
        }
        if (sides[0].isBlank() || sides[1].isBlank()) {
            return MathParseResult.Unsupported(UnsupportedReason.UNPARSABLE, "Incomplete equation.")
        }
        val leftTokens = MathLexer.tokenize(sides[0].trim(), limits)
        val rightTokens = MathLexer.tokenize(sides[1].trim(), limits)
        if (leftTokens.any { it is MathToken.Comma || it is MathToken.Semicolon } ||
            rightTokens.any { it is MathToken.Comma || it is MathToken.Semicolon }
        ) {
            return MathParseResult.Unsupported(UnsupportedReason.UNPARSABLE, "Unexpected separator in equation.")
        }
        val left = ExprParser(leftTokens).parseAll()
        val right = ExprParser(rightTokens).parseAll()
        val vars = (collectVars(left) + collectVars(right)).sorted()
        if (vars.isEmpty()) {
            return MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Equation has no variable to solve for.",
            )
        }
        if (vars.size > 1) {
            return MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "A single equation can only have 1 variable (found ${vars.joinToString(", ")}).",
            )
        }
        val v = vars.first()
        val diff = Expr.Sub(left, right)
        val poly = extractPolynomial(diff, v, limits)
        val deg = poly.size - 1
        return when (deg) {
            0 -> MathParseResult.Unsupported(UnsupportedReason.NO_UNIQUE_SOLUTION, "The variable cancels out; no unique solution.")
            1 -> MathParseResult.Parsed(Task.LinearEquation(v, left, right, normalized, original))
            2, 3 -> MathParseResult.Parsed(
                Task.PolynomialTask(PolyOperation.ROOTS, v, poly, diff, normalized, original)
            )
            else -> MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Polynomials of degree $deg are not supported yet.",
            )
        }
    }

    private fun parsePolynomialTask(
        polyStr: String,
        operation: PolyOperation,
        original: String,
        normalized: String,
    ): MathParseResult {
        val cleaned = polyStr.trim().trimEnd('=', '?', '.', ' ')
        val tokens = MathLexer.tokenize(cleaned, limits)
        if (tokens.isEmpty()) {
            return MathParseResult.Unsupported(UnsupportedReason.EMPTY, "Empty polynomial.")
        }
        val expr = ExprParser(tokens).parseAll()
        val vars = collectVars(expr).sorted()
        if (vars.size != 1) {
            return MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Polynomial must have exactly 1 variable.",
            )
        }
        val v = vars.first()
        val poly = extractPolynomial(expr, v, limits)
        val deg = poly.size - 1
        if (deg !in 1..3) {
            return MathParseResult.Unsupported(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Only linear, quadratic, and cubic polynomials are supported (got degree $deg).",
            )
        }
        return MathParseResult.Parsed(
            Task.PolynomialTask(operation, v, poly, expr, normalized, original)
        )
    }

    companion object {
        fun collectVars(expr: Expr): Set<Char> = when (expr) {
            is Expr.Num -> emptySet()
            is Expr.Var -> setOf(expr.name)
            is Expr.UnaryMinus -> collectVars(expr.operand)
            is Expr.Add -> collectVars(expr.left) + collectVars(expr.right)
            is Expr.Sub -> collectVars(expr.left) + collectVars(expr.right)
            is Expr.Mul -> collectVars(expr.left) + collectVars(expr.right)
            is Expr.Div -> collectVars(expr.left) + collectVars(expr.right)
            is Expr.Pow -> collectVars(expr.base) + collectVars(expr.exponent)
            is Expr.Sqrt -> collectVars(expr.operand)
        }

        /**
         * Returns `(a, b, c)` representing `a*v1 + b*v2 + c`.
         * Throws [MathSyntaxException] if the expression is non-linear or uses unexpected ops.
         */
        fun extractLinearTwoVar(expr: Expr, v1: Char, v2: Char): Triple<Rational, Rational, Rational> = when (expr) {
            is Expr.Num -> Triple(Rational.ZERO, Rational.ZERO, expr.value)
            is Expr.Var -> when (expr.name) {
                v1 -> Triple(Rational.ONE, Rational.ZERO, Rational.ZERO)
                v2 -> Triple(Rational.ZERO, Rational.ONE, Rational.ZERO)
                else -> throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unexpected variable '${expr.name}'.")
            }
            is Expr.UnaryMinus -> {
                val (a, b, c) = extractLinearTwoVar(expr.operand, v1, v2)
                Triple(-a, -b, -c)
            }
            is Expr.Add -> {
                val (a1, b1, c1) = extractLinearTwoVar(expr.left, v1, v2)
                val (a2, b2, c2) = extractLinearTwoVar(expr.right, v1, v2)
                Triple(a1 + a2, b1 + b2, c1 + c2)
            }
            is Expr.Sub -> {
                val (a1, b1, c1) = extractLinearTwoVar(expr.left, v1, v2)
                val (a2, b2, c2) = extractLinearTwoVar(expr.right, v1, v2)
                Triple(a1 - a2, b1 - b2, c1 - c2)
            }
            is Expr.Mul -> {
                val (a1, b1, c1) = extractLinearTwoVar(expr.left, v1, v2)
                val (a2, b2, c2) = extractLinearTwoVar(expr.right, v1, v2)
                when {
                    a1.isZero && b1.isZero -> Triple(c1 * a2, c1 * b2, c1 * c2)
                    a2.isZero && b2.isZero -> Triple(a1 * c2, b1 * c2, c1 * c2)
                    else -> throw MathSyntaxException(
                        UnsupportedReason.UNSUPPORTED_TYPE,
                        "Non-linear term in linear equation system.",
                    )
                }
            }
            is Expr.Div -> {
                val (a2, b2, c2) = extractLinearTwoVar(expr.right, v1, v2)
                if (!a2.isZero || !b2.isZero) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Variable in denominator is not linear.")
                }
                val (a1, b1, c1) = extractLinearTwoVar(expr.left, v1, v2)
                Triple(a1 / c2, b1 / c2, c1 / c2)
            }
            is Expr.Pow -> throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Powers are not supported in linear systems.")
            is Expr.Sqrt -> {
                if (collectVars(expr.operand).isNotEmpty()) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Square root of a variable is not linear.")
                }
                val valNum = evalConstantRational(expr, MathLimits())
                Triple(Rational.ZERO, Rational.ZERO, valNum)
            }
        }

        /**
         * Returns polynomial coefficients in **descending** degree order `[a_n, ..., a_1, a_0]`.
         */
        fun extractPolynomial(expr: Expr, variable: Char, limits: MathLimits): List<Rational> {
            val asc = extractPolyAsc(expr, variable, limits)
            val trimmed = asc.dropLastWhile { it.isZero }.ifEmpty { listOf(Rational.ZERO) }
            return trimmed.reversed()
        }

        private fun extractPolyAsc(expr: Expr, v: Char, limits: MathLimits): List<Rational> = when (expr) {
            is Expr.Num -> listOf(expr.value)
            is Expr.Var -> if (expr.name == v) listOf(Rational.ZERO, Rational.ONE)
            else throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unexpected variable '${expr.name}'.")
            is Expr.UnaryMinus -> extractPolyAsc(expr.operand, v, limits).map { -it }
            is Expr.Add -> addPolyAsc(extractPolyAsc(expr.left, v, limits), extractPolyAsc(expr.right, v, limits))
            is Expr.Sub -> addPolyAsc(
                extractPolyAsc(expr.left, v, limits),
                extractPolyAsc(expr.right, v, limits).map { -it },
            )
            is Expr.Mul -> mulPolyAsc(extractPolyAsc(expr.left, v, limits), extractPolyAsc(expr.right, v, limits))
            is Expr.Div -> {
                val denom = extractPolyAsc(expr.right, v, limits)
                if (denom.size > 1 && denom.drop(1).any { !it.isZero }) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Variable in denominator is not a polynomial.")
                }
                val d = denom.firstOrNull() ?: Rational.ZERO
                extractPolyAsc(expr.left, v, limits).map { it / d }
            }
            is Expr.Pow -> {
                val expVars = collectVars(expr.exponent)
                if (expVars.isNotEmpty()) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Variable in exponent is not a polynomial.")
                }
                val expVal = evalConstantRational(expr.exponent, limits)
                if (!expVal.isInteger || expVal.signum < 0) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Polynomial exponent must be a non-negative integer.")
                }
                val e = expVal.num.toInt()
                if (e > 6) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Polynomial degree $e is not supported yet.")
                }
                val base = extractPolyAsc(expr.base, v, limits)
                var res = listOf(Rational.ONE)
                repeat(e) { res = mulPolyAsc(res, base) }
                res
            }
            is Expr.Sqrt -> {
                if (collectVars(expr.operand).isNotEmpty()) {
                    throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Square root of variable is not a polynomial.")
                }
                listOf(evalConstantRational(expr, limits))
            }
        }

        private fun addPolyAsc(a: List<Rational>, b: List<Rational>): List<Rational> {
            val len = maxOf(a.size, b.size)
            return List(len) { i -> (a.getOrElse(i) { Rational.ZERO }) + (b.getOrElse(i) { Rational.ZERO }) }
        }

        private fun mulPolyAsc(a: List<Rational>, b: List<Rational>): List<Rational> {
            val out = MutableList(a.size + b.size - 1) { Rational.ZERO }
            for (i in a.indices) {
                for (j in b.indices) {
                    out[i + j] = out[i + j] + a[i] * b[j]
                }
            }
            return out
        }

        private fun evalConstantRational(expr: Expr, limits: MathLimits): Rational = when (expr) {
            is Expr.Num -> expr.value
            is Expr.UnaryMinus -> -evalConstantRational(expr.operand, limits)
            is Expr.Add -> evalConstantRational(expr.left, limits) + evalConstantRational(expr.right, limits)
            is Expr.Sub -> evalConstantRational(expr.left, limits) - evalConstantRational(expr.right, limits)
            is Expr.Mul -> evalConstantRational(expr.left, limits) * evalConstantRational(expr.right, limits)
            is Expr.Div -> evalConstantRational(expr.left, limits) / evalConstantRational(expr.right, limits)
            is Expr.Pow -> {
                val b = evalConstantRational(expr.base, limits)
                val e = evalConstantRational(expr.exponent, limits)
                if (!e.isInteger) throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Non-integer exponent is not supported.")
                b.pow(e.num.toInt(), limits.maxExponent, limits.maxDigits)
            }
            is Expr.Sqrt -> {
                val inner = evalConstantRational(expr.operand, limits)
                inner.exactSqrtOrNull() ?: throw MathSyntaxException(
                    UnsupportedReason.UNSUPPORTED_TYPE,
                    "Irrational square root in polynomial/linear coefficient is not supported yet.",
                )
            }
            is Expr.Var -> throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unexpected variable '${expr.name}'.")
        }

        fun parseExpr(raw: String, limits: MathLimits): Expr =
            ExprParser(MathLexer.tokenize(raw, limits)).parseAll()
    }

    private class ExprParser(private val tokens: List<MathToken>) {
        private var pos = 0

        fun parseAll(): Expr {
            if (tokens.isEmpty()) throw MathSyntaxException(UnsupportedReason.EMPTY, "Empty expression.")
            val expr = parseExpr()
            if (pos < tokens.size) {
                throw MathSyntaxException(
                    UnsupportedReason.UNPARSABLE,
                    "Unexpected token '${describe(tokens[pos])}'.",
                )
            }
            return expr
        }

        private fun parseExpr(): Expr {
            var left = parseTerm()
            while (pos < tokens.size) {
                val tok = tokens[pos]
                if (tok is MathToken.Op && (tok.symbol == '+' || tok.symbol == '-')) {
                    pos++
                    val right = parseTerm()
                    left = if (tok.symbol == '+') Expr.Add(left, right) else Expr.Sub(left, right)
                } else break
            }
            return left
        }

        private fun parseTerm(): Expr {
            var left = parseUnary()
            while (pos < tokens.size) {
                val tok = tokens[pos]
                if (tok is MathToken.Op && (tok.symbol == '*' || tok.symbol == '/')) {
                    pos++
                    val right = parseUnary()
                    left = if (tok.symbol == '*') Expr.Mul(left, right) else Expr.Div(left, right)
                } else break
            }
            return left
        }

        private fun parseUnary(): Expr {
            if (pos < tokens.size) {
                val tok = tokens[pos]
                if (tok is MathToken.Op && tok.symbol == '-') {
                    pos++
                    return Expr.UnaryMinus(parseUnary())
                }
                if (tok is MathToken.Op && tok.symbol == '+') {
                    pos++
                    return parseUnary()
                }
            }
            return parsePower()
        }

        private fun parsePower(): Expr {
            val base = parsePrimary()
            if (pos < tokens.size) {
                val tok = tokens[pos]
                if (tok is MathToken.Op && tok.symbol == '^') {
                    pos++
                    val exp = parseUnary()
                    return Expr.Pow(base, exp)
                }
            }
            return base
        }

        private fun parsePrimary(): Expr {
            if (pos >= tokens.size) {
                throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Unexpected end of expression.")
            }
            return when (val tok = tokens[pos++]) {
                is MathToken.Number -> Expr.Num(tok.value)
                is MathToken.Ident -> when {
                    tok.name == "sqrt" -> {
                        val arg = if (pos < tokens.size && tokens[pos] is MathToken.LParen) {
                            pos++
                            val inner = parseExpr()
                            expectRParen()
                            inner
                        } else {
                            parsePower()
                        }
                        Expr.Sqrt(arg)
                    }
                    tok.name == "of" -> throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Unexpected 'of'.")
                    tok.name.length == 1 -> Expr.Var(tok.name[0])
                    else -> throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Unexpected identifier '${tok.name}'.")
                }
                is MathToken.LParen -> {
                    val inner = parseExpr()
                    expectRParen()
                    inner
                }
                else -> throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Unexpected token '${describe(tok)}'.")
            }
        }

        private fun expectRParen() {
            if (pos >= tokens.size || tokens[pos] !is MathToken.RParen) {
                throw MathSyntaxException(UnsupportedReason.UNPARSABLE, "Missing closing parenthesis ')'.")
            }
            pos++
        }

        private fun describe(tok: MathToken): String = when (tok) {
            is MathToken.Number -> tok.raw
            is MathToken.Ident -> tok.name
            is MathToken.Op -> tok.symbol.toString()
            MathToken.LParen -> "("
            MathToken.RParen -> ")"
            MathToken.Percent -> "%"
            MathToken.Equals -> "="
            MathToken.Comma -> ","
            MathToken.Semicolon -> ";"
        }
    }
}
