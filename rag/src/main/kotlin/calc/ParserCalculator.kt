package calc

import com.education.offlineslm.contracts.CalculationTrace
import text.ExpressionText
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode

/**
 * Recursive-descent parser over BigDecimal + exact Rational arithmetic and domain-level
 * mathematical engines (number theory, algebra/polynomials, arithmetic progressions,
 * financial math, geometry, and unit conversion). No eval, no scripting, no dependencies.
 *
 * Grammar (lowest to highest precedence):
 *   expr    := term (('+' | '-') term)*
 *   term    := unary (('*' | '/') unary | '(' ... | function ...)*    // last two = implicit multiplication
 *   unary   := ('-' | '+') unary | power
 *   power   := postfix ('^' unary)?                                    // right-associative
 *   postfix := primary ('%')* ('of' power)?                            // 15% of 240
 *   primary := number | '(' expr ')' | ('sqrt' | 'cbrt') (primary)
 */
class ParserCalculator(private val maxLength: Int = 200) : Calculator {

    override fun evaluate(expression: String): CalcResult {
        val expr = ExpressionText.normalize(expression).lowercase()
        if (expr.isEmpty()) return CalcResult.Failure(CalcErrorKind.SYNTAX, "Empty expression")
        if (expr.length > maxLength) return CalcResult.Failure(CalcErrorKind.SYNTAX, "Expression is too long")
        UnitConverter.tryConvert(expr)?.let { return it }
        NaturalMathQuery.tryExecute(expr, this)?.let { return it }
        if (expr.startsWith("fraction(") && expr.endsWith(")")) {
            val inner = expr.removePrefix("fraction(").removeSuffix(")").trim()
            return evaluateFraction(inner)
        }
        if (expr.contains('=')) {
            return evaluateEquationOrSystem(expr)
        }
        if (expr.startsWith("factorise ") || expr.startsWith("factorize ")) {
            val poly = expr.substringAfter(' ').trim()
            return evaluateFactorise(poly)
        }
        if (expr.startsWith("simplify ")) {
            val poly = expr.substringAfter(' ').trim()
            return evaluateSimplify(poly)
        }
        return try {
            val steps = mutableListOf<String>()
            val value = Parser(tokenize(expr), steps).parseAll()
            val formatted = format(value)
            val trace = CalculationTrace(
                formula = "Arithmetic Expression Evaluation",
                inputs = mapOf("expression" to expr),
                steps = steps.ifEmpty { listOf("Evaluate $expr = $formatted") },
                finalAnswer = formatted
            )
            CalcResult.Success(expr, formatted, trace)
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Syntax error")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Cannot calculate this")
        } catch (e: ArithmeticException) {
            CalcResult.Failure(CalcErrorKind.MATH, "Cannot calculate this")
        }
    }

    private fun evaluateEquationOrSystem(expr: String): CalcResult {
        return try {
            if (expr.contains(',')) {
                val eqs = expr.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (eqs.size != 2) {
                    return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
                }
                val vars = expr.filter { it in 'a'..'z' }.toSet().sorted()
                if (vars.size != 2) {
                    return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
                }
                val v1 = vars[0]
                val v2 = vars[1]
                val (a1, b1, c1) = parseLinearTwoVarEquation(eqs[0], v1, v2)
                val (a2, b2, c2) = parseLinearTwoVarEquation(eqs[1], v1, v2)
                val det = a1 * b2 - a2 * b1
                if (det.isZero()) {
                    return CalcResult.Failure(
                        CalcErrorKind.MATH,
                        "No unique solution: the two equations are parallel or coincident"
                    )
                }
                val xVal = (c1 * b2 - c2 * b1) / det
                val yVal = (a1 * c2 - a2 * c1) / det
                val answer = "$v1 = $xVal, $v2 = $yVal"
                val steps = listOf(
                    "System: (${a1})$v1 + (${b1})$v2 = $c1 and (${a2})$v1 + (${b2})$v2 = $c2",
                    "Determinant D = ($a1)($b2) - ($a2)($b1) = $det",
                    "$v1 = (($c1)($b2) - ($c2)($b1)) / $det = $xVal",
                    "$v2 = (($a1)($c2) - ($a2)($c1)) / $det = $yVal"
                )
                val trace = CalculationTrace(
                    formula = "2x2 Linear System (Cramer's Rule)",
                    inputs = mapOf("eq1" to eqs[0], "eq2" to eqs[1]),
                    steps = steps,
                    finalAnswer = answer
                )
                return CalcResult.Success(expr, answer, trace)
            }

            val sides = expr.split('=')
            if (sides.size != 2) {
                return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
            }
            val vars = expr.filter { it in 'a'..'z' }.toSet()
            if (vars.size != 1) {
                return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
            }
            val v = vars.first()
            val (l2, l1, l0) = parseQuadraticSide(sides[0], v)
            val (r2, r1, r0) = parseQuadraticSide(sides[1], v)
            val a = l2 - r2
            val b = l1 - r1
            val c = l0 - r0

            val rawResult = if (!a.isZero()) {
                polynomialEngine(
                    "quadratic_equation_solver",
                    mapOf("a" to "$a", "b" to "$b", "c" to "$c")
                )
            } else {
                polynomialEngine(
                    "linear_equation_solver",
                    mapOf("a" to "$b", "b" to "$c", "c" to "0")
                )
            }

            if (rawResult is CalcResult.Success && v != 'x') {
                val renamedAnswer = rawResult.result.replace("x", v.toString())
                val renamedTrace = rawResult.trace?.copy(
                    steps = rawResult.trace.steps.map { it.replace("x", v.toString()) },
                    finalAnswer = renamedAnswer
                )
                CalcResult.Success(expr, renamedAnswer, renamedTrace)
            } else if (rawResult is CalcResult.Success) {
                rawResult.copy(expression = expr)
            } else {
                rawResult
            }
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "I can't solve this type yet")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Cannot calculate this")
        } catch (_: Exception) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
        }
    }

    private fun evaluateFactorise(poly: String): CalcResult {
        return try {
            val vars = poly.filter { it in 'a'..'z' }.toSet()
            if (vars.size != 1) return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
            val v = vars.first()
            val (a, b, c) = parseQuadraticSide(poly, v)
            if (a.isZero()) {
                return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
            }
            val res = polynomialEngine(
                "polynomial_factorizer",
                mapOf("a" to "$a", "b" to "$b", "c" to "$c")
            )
            if (res is CalcResult.Success && v != 'x') {
                val renamed = res.result.replace("x", v.toString())
                res.copy(
                    expression = "factorise $poly",
                    result = renamed,
                    trace = res.trace?.copy(
                        steps = res.trace.steps.map { it.replace("x", v.toString()) },
                        finalAnswer = renamed
                    )
                )
            } else if (res is CalcResult.Success) {
                res.copy(expression = "factorise $poly")
            } else {
                res
            }
        } catch (_: Exception) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
        }
    }

    private fun evaluateSimplify(poly: String): CalcResult {
        return try {
            val vars = poly.filter { it in 'a'..'z' }.toSet()
            if (vars.isEmpty()) return evaluate(poly)
            if (vars.size != 1) return CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
            val v = vars.first()
            val (a, b, c) = parseQuadraticSide(poly, v)
            val terms = buildList {
                if (!a.isZero()) add(if (a == Rational.ONE) "${v}^2" else "${a}${v}^2")
                if (!b.isZero()) add(if (b == Rational.ONE) "$v" else "${b}$v")
                if (!c.isZero() || isEmpty()) add("$c")
            }.joinToString(" + ").replace("+ -", "- ")
            val trace = CalculationTrace(
                formula = "Combine Like Terms",
                inputs = mapOf("expression" to poly),
                steps = listOf("Collect coefficients of ${v}^2, $v, and constants", "Simplified: $terms"),
                finalAnswer = terms
            )
            CalcResult.Success("simplify $poly", terms, trace)
        } catch (_: Exception) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, "I can't solve this type yet")
        }
    }

    /** Parses a linear expression in [v1], [v2] on each side of '=' into (coeffV1, coeffV2, rhsConstant). */
    private fun parseLinearTwoVarEquation(eq: String, v1: Char, v2: Char): Triple<Rational, Rational, Rational> {
        val sides = eq.split('=')
        if (sides.size != 2) throw CalcSyntax("Expected '=' in equation")
        val lhs = parseLinearTwoVarSide(sides[0], v1, v2)
        val rhs = parseLinearTwoVarSide(sides[1], v1, v2)
        return Triple(
            lhs.first - rhs.first,
            lhs.second - rhs.second,
            rhs.third - lhs.third
        )
    }

    private fun parseLinearTwoVarSide(side: String, v1: Char, v2: Char): Triple<Rational, Rational, Rational> {
        val terms = splitAdditiveTerms(side)
        var c1 = Rational.ZERO
        var c2 = Rational.ZERO
        var c0 = Rational.ZERO
        for (term in terms) {
            when {
                term.endsWith(v1) -> {
                    val coeffStr = term.dropLast(1)
                    c1 += parseCoeff(coeffStr)
                }
                term.endsWith(v2) -> {
                    val coeffStr = term.dropLast(1)
                    c2 += parseCoeff(coeffStr)
                }
                term.none { it in 'a'..'z' } -> {
                    c0 += Rational.parse(term)
                }
                else -> throw CalcSyntax("Unsupported term '$term'")
            }
        }
        return Triple(c1, c2, c0)
    }

    /** Parses one side of a single-variable polynomial (up to degree 2) into (c2, c1, c0). */
    private fun parseQuadraticSide(side: String, v: Char): Triple<Rational, Rational, Rational> {
        val terms = splitAdditiveTerms(side)
        var c2 = Rational.ZERO
        var c1 = Rational.ZERO
        var c0 = Rational.ZERO
        for (term in terms) {
            val sqSuffix = "${v}^2"
            when {
                term.endsWith(sqSuffix) -> {
                    c2 += parseCoeff(term.dropLast(sqSuffix.length))
                }
                term.endsWith(v) -> {
                    c1 += parseCoeff(term.dropLast(1))
                }
                term.none { it in 'a'..'z' } -> {
                    c0 += Rational.parse(term)
                }
                else -> throw CalcSyntax("Unsupported term '$term'")
            }
        }
        return Triple(c2, c1, c0)
    }

    private fun splitAdditiveTerms(side: String): List<String> {
        val compact = side.replace(" ", "").replace("*", "")
        if (compact.isEmpty()) throw CalcSyntax("Empty equation side")
        val terms = mutableListOf<String>()
        var start = 0
        for (i in 1 until compact.length) {
            val ch = compact[i]
            if ((ch == '+' || ch == '-') && compact[i - 1] != '^' && compact[i - 1] != '/') {
                terms += compact.substring(start, i)
                start = i
            }
        }
        terms += compact.substring(start)
        return terms.map { it.removePrefix("+") }.filter { it.isNotEmpty() }
    }

    private fun parseCoeff(raw: String): Rational = when (raw) {
        "", "+" -> Rational.ONE
        "-" -> -Rational.ONE
        else -> Rational.parse(raw)
    }

    /**
     * Exact rational arithmetic evaluator for fractions (e.g. "1/3 + 1/3" -> "2/3").
     */
    fun evaluateFraction(expression: String): CalcResult {
        val expr = ExpressionText.normalize(expression).lowercase()
        if (expr.isEmpty()) return CalcResult.Failure(CalcErrorKind.SYNTAX, "Empty fraction expression")
        if (expr.length > maxLength) return CalcResult.Failure(CalcErrorKind.SYNTAX, "Expression is too long")
        return try {
            val steps = mutableListOf<String>()
            val result = RationalParser(tokenize(expr), steps).parseAll()
            val formatted = result.toString()
            val trace = CalculationTrace(
                formula = "Exact Rational Arithmetic",
                inputs = mapOf("expression" to expr),
                steps = steps.ifEmpty { listOf("Evaluate exact fraction $expr = $formatted") },
                intermediateResults = mapOf("decimal_approximation" to format(result.toBigDecimal())),
                finalAnswer = formatted
            )
            CalcResult.Success(expr, formatted, trace)
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Syntax error")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Cannot calculate this")
        } catch (e: ArithmeticException) {
            CalcResult.Failure(CalcErrorKind.MATH, "Cannot calculate this")
        }
    }

    /**
     * Structured domain-level dispatch: separates parameter extraction from validation and execution.
     */
    fun executeOperation(operation: String, parameters: Map<String, String>): CalcResult {
        return try {
            when (operation.trim().lowercase()) {
                // --- 1. Basic Arithmetic (+, -, *, /) ---
                "basic_arithmetic" -> {
                    val expr = parameters["expression"] ?: run {
                        val a = requireDecimal(parameters, "a")
                        val b = requireDecimal(parameters, "b")
                        val op = normalizeBinaryOp(requireParam(parameters, "op"))
                        "$a $op $b"
                    }
                    evaluate(expr)
                }
                // --- 2. Fraction Calculator (Exact Rational Arithmetic) ---
                "fraction_calculator" -> {
                    val expr = parameters["expression"] ?: run {
                        val a = requireParam(parameters, "a")
                        val b = requireParam(parameters, "b")
                        val op = normalizeBinaryOp(requireParam(parameters, "op"))
                        "($a) $op ($b)"
                    }
                    evaluateFraction(expr)
                }
                // --- 3. Power & Root Calculator ---
                "power_root_calculator" -> executePowerRoot(parameters)
                // --- 4. Percentage Calculator ---
                "percentage_calculator" -> executePercentage(parameters)
                // --- 5..10. Number Theory Module ---
                "prime_factorizer", "prime_checker", "gcd_hcf_calculator",
                "lcm_calculator", "euclidean_division", "divisibility_checker" ->
                    numberTheory(operation, parameters)
                // --- 11..18. Algebra & Polynomial Engine ---
                "linear_equation_solver", "quadratic_equation_solver",
                "polynomial_evaluator", "polynomial_factorizer", "polynomial_operations",
                "polynomial_roots", "polynomial_coefficient_relations", "polynomial_constructor" ->
                    polynomialEngine(operation, parameters)
                // --- 19..25. Sequence / Arithmetic Progression (AP) Engine ---
                "ap_validator", "ap_common_difference", "ap_nth_term",
                "ap_term_position", "ap_missing_terms", "ap_sum", "ap_term_count" ->
                    sequenceEngine(operation, parameters)
                // --- 26..28. Financial Math & Geometry Engine ---
                "simple_interest", "compound_growth", "geometry_calculator" ->
                    financeAndGeometry(operation, parameters)
                // --- 29. Unit Converter ---
                "unit_converter" -> {
                    val expr = parameters["expression"] ?: run {
                        val v = requireParam(parameters, "value")
                        val from = requireParam(parameters, "from")
                        val to = requireParam(parameters, "to")
                        "$v $from to $to"
                    }
                    when (val res = UnitConverter.tryConvert(ExpressionText.normalize(expr).lowercase())) {
                        is CalcResult.Success -> if (res.trace != null) res else res.copy(
                            trace = CalculationTrace(
                                formula = "Unit Conversion",
                                inputs = parameters.ifEmpty { mapOf("expression" to expr) },
                                steps = listOf("${res.expression} = ${res.result}"),
                                finalAnswer = res.result
                            )
                        )
                        is CalcResult.Failure -> res
                        null -> CalcResult.Failure(CalcErrorKind.SYNTAX, "Invalid unit conversion '$expr'")
                    }
                }
                // --- 30. Mathematical Tables (Multiples Table) ---
                "multiplication_table", "multiples" -> {
                    val n = requireDecimal(parameters, if (parameters.containsKey("n")) "n" else "number")
                    val upto = parameters["upto"]?.let { requireInt(parameters, "upto") } ?: 10
                    if (upto !in 1..50) throw CalcMath("Table size 'upto' must be between 1 and 50")
                    val table = MathTables.multiplesTable(n, upto)
                    val formatted = table.rows.joinToString(", ") { it[1] }
                    val trace = CalculationTrace(
                        formula = "n * k for k = 1..$upto",
                        inputs = mapOf("n" to format(n), "upto" to upto.toString()),
                        steps = table.toCompactLines(),
                        finalAnswer = formatted
                    )
                    CalcResult.Success("multiples(${format(n)}, 1..$upto)", formatted, trace)
                }
                // --- Domain-Level Module Aliases ---
                "number_theory" -> numberTheory(requireParam(parameters, "operation"), parameters)
                "polynomial_engine" -> polynomialEngine(requireParam(parameters, "operation"), parameters)
                "sequence_engine" -> sequenceEngine(requireParam(parameters, "operation"), parameters)
                "finance_and_geometry" -> financeAndGeometry(requireParam(parameters, "operation"), parameters)
                else -> CalcResult.Failure(CalcErrorKind.SYNTAX, "Unknown operation '$operation'")
            }
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Invalid parameters")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Math error")
        } catch (e: ArithmeticException) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Arithmetic error")
        }
    }

    private fun executePowerRoot(params: Map<String, String>): CalcResult {
        val mode = (params["mode"] ?: "power").trim().lowercase()
        return when (mode) {
            // 3a. Power: base^exponent
            "power" -> {
                val base = requireDecimal(params, "base")
                val exp = requireDecimal(params, "exponent")
                val res = power(base, exp)
                val formatted = format(res)
                val trace = CalculationTrace(
                    formula = "a^b",
                    inputs = mapOf("base" to format(base), "exponent" to format(exp)),
                    steps = listOf(
                        "Substitute base = ${format(base)}, exponent = ${format(exp)}",
                        "${format(base)} ^ ${format(exp)} = $formatted"
                    ),
                    finalAnswer = formatted
                )
                CalcResult.Success("${format(base)}^${format(exp)}", formatted, trace)
            }
            // 3b. Square Root: sqrt(x)
            "sqrt" -> {
                val x = requireDecimal(params, "value")
                val res = applyFn("sqrt", x)
                val formatted = format(res)
                val trace = CalculationTrace(
                    formula = "sqrt(x)",
                    inputs = mapOf("value" to format(x)),
                    steps = listOf("sqrt(${format(x)}) = $formatted"),
                    finalAnswer = formatted
                )
                CalcResult.Success("sqrt(${format(x)})", formatted, trace)
            }
            // 3c. Cube Root: cbrt(x)
            "cbrt" -> {
                val x = requireDecimal(params, "value")
                val res = applyFn("cbrt", x)
                val formatted = format(res)
                val trace = CalculationTrace(
                    formula = "cbrt(x)",
                    inputs = mapOf("value" to format(x)),
                    steps = listOf("cbrt(${format(x)}) = $formatted"),
                    finalAnswer = formatted
                )
                CalcResult.Success("cbrt(${format(x)})", formatted, trace)
            }
            // 3d. N-th Root: x^(1/n)
            "nth_root" -> {
                val x = requireDecimal(params, "value")
                val n = requireInt(params, "n")
                if (n <= 0) throw CalcMath("Root index n must be a positive integer")
                if (n % 2 == 0 && x.signum() < 0) throw CalcMath("Even root of a negative number is not real")
                val sign = if (x.signum() < 0) -1 else 1
                val mag = nthRoot(x.abs(), n)
                val res = if (sign < 0) mag.negate() else mag
                val formatted = format(res)
                val trace = CalculationTrace(
                    formula = "x^(1/n)",
                    inputs = mapOf("value" to format(x), "n" to n.toString()),
                    steps = listOf(
                        "Compute $n-th root of ${format(x)}",
                        "(${format(x)})^(1/$n) = $formatted"
                    ),
                    finalAnswer = formatted
                )
                CalcResult.Success("root($n, ${format(x)})", formatted, trace)
            }
            else -> throw CalcSyntax("Unknown power_root mode '$mode'")
        }
    }

    private fun executePercentage(params: Map<String, String>): CalcResult {
        val mode = (params["mode"] ?: "percent_of").trim().lowercase()
        val hundred = BigDecimal(100)
        return when (mode) {
            // 4a. Percentage of a Value: (P / 100) * V
            "percent_of" -> {
                val p = requireDecimal(params, "percent")
                val base = requireDecimal(params, "value")
                val res = fin(p.divide(hundred, MC34).multiply(base))
                val formatted = format(res)
                val trace = CalculationTrace(
                    formula = "(P / 100) * V",
                    inputs = mapOf("percent" to format(p), "value" to format(base)),
                    steps = listOf(
                        "(${format(p)} / 100) * ${format(base)}",
                        "${format(p.divide(hundred, MC34))} * ${format(base)} = $formatted"
                    ),
                    finalAnswer = formatted
                )
                CalcResult.Success("${format(p)}% of ${format(base)}", formatted, trace)
            }
            // 4b. Part as Percentage of Whole: (part / whole) * 100%
            "what_percent" -> {
                val part = requireDecimal(params, "part")
                val whole = requireDecimal(params, "whole")
                if (whole.signum() == 0) throw CalcMath("Whole cannot be zero")
                val res = fin(part.divide(whole, MC34).multiply(hundred))
                val formatted = "${format(res)}%"
                val trace = CalculationTrace(
                    formula = "(part / whole) * 100%",
                    inputs = mapOf("part" to format(part), "whole" to format(whole)),
                    steps = listOf(
                        "(${format(part)} / ${format(whole)}) * 100",
                        "= $formatted"
                    ),
                    finalAnswer = formatted
                )
                CalcResult.Success("${format(part)} as % of ${format(whole)}", formatted, trace)
            }
            // 4c. Percentage Change: ((new - old) / |old|) * 100%
            "percent_change" -> {
                val oldVal = requireDecimal(params, "old")
                val newVal = requireDecimal(params, "new")
                if (oldVal.signum() == 0) throw CalcMath("Original value cannot be zero")
                val diff = newVal.subtract(oldVal)
                val res = fin(diff.divide(oldVal.abs(), MC34).multiply(hundred))
                val formatted = "${format(res)}%"
                val trace = CalculationTrace(
                    formula = "((new - old) / |old|) * 100%",
                    inputs = mapOf("old" to format(oldVal), "new" to format(newVal)),
                    steps = listOf(
                        "Change = ${format(newVal)} - ${format(oldVal)} = ${format(diff)}",
                        "(${format(diff)} / ${format(oldVal.abs())}) * 100 = $formatted"
                    ),
                    intermediateResults = mapOf("change" to format(diff)),
                    finalAnswer = formatted
                )
                CalcResult.Success("percent_change(${format(oldVal)}, ${format(newVal)})", formatted, trace)
            }
            // 4d. Increase or Decrease Value by Percentage
            "increase_by", "decrease_by" -> {
                val base = requireDecimal(params, "value")
                val p = requireDecimal(params, "percent")
                val delta = fin(base.multiply(p).divide(hundred, MC34))
                val isInc = mode == "increase_by"
                val res = fin(if (isInc) base.add(delta) else base.subtract(delta))
                val formatted = format(res)
                val sign = if (isInc) "+" else "-"
                val trace = CalculationTrace(
                    formula = "V_new = V * (1 $sign P / 100)",
                    inputs = mapOf("value" to format(base), "percent" to format(p)),
                    steps = listOf(
                        "Delta = ${format(base)} * ${format(p)} / 100 = ${format(delta)}",
                        "Result = ${format(base)} $sign ${format(delta)} = $formatted"
                    ),
                    intermediateResults = mapOf("delta" to format(delta)),
                    finalAnswer = formatted
                )
                CalcResult.Success("${format(base)} $sign ${format(p)}%", formatted, trace)
            }
            else -> throw CalcSyntax("Unknown percentage mode '$mode'")
        }
    }

    /**
     * Phase 2: Domain-level Number Theory engine.
     */
    fun numberTheory(operation: String, parameters: Map<String, String>): CalcResult {
        return try {
            when (operation.trim().lowercase()) {
                // --- 5. Prime Factorizer (Prime Decomposition) ---
                "prime_factorizer" -> {
                    val n = requireBigInt(parameters, "n")
                    if (n < BigInteger.TWO) throw CalcMath("Prime factorisation requires an integer >= 2")
                    val factors = factorize(n)
                    val formatted = factors.entries.joinToString(" * ") { (p, e) ->
                        if (e == 1) "$p" else "$p^$e"
                    }
                    val steps = mutableListOf<String>()
                    var rem = n
                    for ((p, e) in factors) {
                        repeat(e) {
                            val next = rem.divide(p)
                            steps.add("$rem / $p = $next")
                            rem = next
                        }
                    }
                    steps.add("$n = $formatted")
                    val trace = CalculationTrace(
                        formula = "Fundamental Theorem of Arithmetic: n = p1^e1 * p2^e2 * ...",
                        inputs = mapOf("n" to n.toString()),
                        steps = steps,
                        finalAnswer = formatted
                    )
                    CalcResult.Success("prime_factorizer($n)", formatted, trace)
                }
                // --- 6. Prime Checker (Primality Validation) ---
                "prime_checker" -> {
                    val n = requireBigInt(parameters, "n")
                    if (n < BigInteger.TWO) {
                        val trace = CalculationTrace(
                            formula = "Prime Definition (integer > 1 with only divisors 1 and itself)",
                            inputs = mapOf("n" to n.toString()),
                            steps = listOf("$n < 2, so it is not prime"),
                            finalAnswer = "false"
                        )
                        return CalcResult.Success("is_prime($n)", "false", trace)
                    }
                    val smallestDiv = smallestDivisor(n)
                    val isPrime = smallestDiv == n
                    val steps = if (isPrime) {
                        listOf("Check divisors up to sqrt($n)", "No divisors found; $n is prime")
                    } else {
                        listOf("$n is divisible by $smallestDiv ($n = $smallestDiv * ${n.divide(smallestDiv)})", "$n is composite")
                    }
                    val trace = CalculationTrace(
                        formula = "Trial Division up to sqrt(n)",
                        inputs = mapOf("n" to n.toString()),
                        steps = steps,
                        intermediateResults = if (isPrime) emptyMap() else mapOf("smallest_factor" to smallestDiv.toString()),
                        finalAnswer = isPrime.toString()
                    )
                    CalcResult.Success("is_prime($n)", isPrime.toString(), trace)
                }
                // --- 7. GCD / HCF Calculator (Euclidean Algorithm) ---
                "gcd_hcf_calculator" -> {
                    val nums = if (parameters.containsKey("numbers")) {
                        requireBigIntList(parameters, "numbers")
                    } else {
                        listOf(requireBigInt(parameters, "a"), requireBigInt(parameters, "b"))
                    }
                    if (nums.size < 2) throw CalcSyntax("At least 2 integers are required for GCD/HCF")
                    val steps = mutableListOf<String>()
                    var current = nums[0].abs()
                    for (i in 1 until nums.size) {
                        val next = nums[i].abs()
                        current = gcdWithSteps(current, next, steps)
                    }
                    val formatted = current.toString()
                    val trace = CalculationTrace(
                        formula = "Euclidean Algorithm: gcd(a, b) = gcd(b, a mod b)",
                        inputs = mapOf("numbers" to nums.joinToString(", ")),
                        steps = steps.ifEmpty { listOf("gcd(${nums.joinToString(", ")}) = $formatted") },
                        finalAnswer = formatted
                    )
                    CalcResult.Success("gcd(${nums.joinToString(", ")})", formatted, trace)
                }
                // --- 8. LCM Calculator ---
                "lcm_calculator" -> {
                    val nums = if (parameters.containsKey("numbers")) {
                        requireBigIntList(parameters, "numbers")
                    } else {
                        listOf(requireBigInt(parameters, "a"), requireBigInt(parameters, "b"))
                    }
                    if (nums.size < 2) throw CalcSyntax("At least 2 integers are required for LCM")
                    val steps = mutableListOf<String>()
                    var current = nums[0].abs()
                    for (i in 1 until nums.size) {
                        val b = nums[i].abs()
                        if (current == BigInteger.ZERO || b == BigInteger.ZERO) {
                            current = BigInteger.ZERO
                            steps.add("lcm(..., 0) = 0")
                        } else {
                            val g = current.gcd(b)
                            val next = current.divide(g).multiply(b)
                            steps.add("lcm($current, $b) = ($current * $b) / gcd($current, $b) = ($current * $b) / $g = $next")
                            current = next
                        }
                    }
                    val formatted = current.toString()
                    val trace = CalculationTrace(
                        formula = "lcm(a, b) = |a * b| / gcd(a, b)",
                        inputs = mapOf("numbers" to nums.joinToString(", ")),
                        steps = steps,
                        finalAnswer = formatted
                    )
                    CalcResult.Success("lcm(${nums.joinToString(", ")})", formatted, trace)
                }
                // --- 9. Euclidean Division (Quotient & Remainder) ---
                "euclidean_division" -> {
                    val a = requireBigInt(parameters, "a")
                    val b = requireBigInt(parameters, "b")
                    if (b == BigInteger.ZERO) throw CalcMath("Division by zero is undefined")
                    val qr = a.divideAndRemainder(b)
                    var q = qr[0]
                    var r = qr[1]
                    if (r.signum() < 0) {
                        val absB = b.abs()
                        r = r.add(absB)
                        q = if (b.signum() > 0) q.subtract(BigInteger.ONE) else q.add(BigInteger.ONE)
                    }
                    val formatted = "q = $q, r = $r"
                    val trace = CalculationTrace(
                        formula = "a = b * q + r, 0 <= r < |b|",
                        inputs = mapOf("a" to a.toString(), "b" to b.toString()),
                        steps = listOf("$a = ($b) * ($q) + $r"),
                        intermediateResults = mapOf("quotient" to q.toString(), "remainder" to r.toString()),
                        finalAnswer = formatted
                    )
                    CalcResult.Success("euclidean_division($a, $b)", formatted, trace)
                }
                // --- 10. Divisibility Checker ---
                "divisibility_checker" -> {
                    val a = requireBigInt(parameters, "a")
                    val b = requireBigInt(parameters, "b")
                    if (b == BigInteger.ZERO) throw CalcMath("Divisibility by zero is undefined")
                    val rem = a.remainder(b)
                    val divisible = rem == BigInteger.ZERO
                    val steps = if (divisible) {
                        listOf("$a / $b = ${a.divide(b)} with remainder 0", "$a is divisible by $b")
                    } else {
                        listOf("$a mod $b = ${rem.abs()} != 0", "$a is not divisible by $b")
                    }
                    val trace = CalculationTrace(
                        formula = "b | a iff a mod b == 0",
                        inputs = mapOf("a" to a.toString(), "b" to b.toString()),
                        steps = steps,
                        intermediateResults = mapOf("remainder" to rem.toString()),
                        finalAnswer = divisible.toString()
                    )
                    CalcResult.Success("divisible($a, $b)", divisible.toString(), trace)
                }
                else -> throw CalcSyntax("Unknown number_theory operation '$operation'")
            }
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Invalid parameters")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Math error")
        }
    }

    /**
     * Phase 3: Domain-level Algebra and Polynomial engine.
     */
    fun polynomialEngine(operation: String, parameters: Map<String, String>): CalcResult {
        return try {
            when (operation.trim().lowercase()) {
                // --- 11. Linear Equation Solver (ax + b = c) ---
                "linear_equation_solver" -> {
                    // ax + b = c (c defaults to 0)
                    val a = requireRational(parameters, "a")
                    val b = requireRational(parameters, "b")
                    val c = parameters["c"]?.let { Rational.parse(it) } ?: Rational.ZERO
                    if (a.isZero()) {
                        return if (b == c) {
                            val trace = CalculationTrace(
                                formula = "ax + b = c",
                                inputs = mapOf("a" to "$a", "b" to "$b", "c" to "$c"),
                                steps = listOf("0x + $b = $c", "Identity: infinitely many solutions"),
                                finalAnswer = "Infinitely many solutions"
                            )
                            CalcResult.Success("${a}x + $b = $c", "Infinitely many solutions", trace)
                        } else {
                            throw CalcMath("No solution: $b != $c when a = 0")
                        }
                    }
                    val rhs = c - b
                    val x = rhs / a
                    val trace = CalculationTrace(
                        formula = "x = (c - b) / a",
                        inputs = mapOf("a" to "$a", "b" to "$b", "c" to "$c"),
                        steps = listOf(
                            "${a}x + $b = $c",
                            "${a}x = $c - $b = $rhs",
                            "x = $rhs / $a = $x"
                        ),
                        intermediateResults = mapOf("c_minus_b" to "$rhs"),
                        finalAnswer = "x = $x"
                    )
                    CalcResult.Success("${a}x + $b = $c", "x = $x", trace)
                }
                // --- 12. Quadratic Equation Solver (ax^2 + bx + c = 0) ---
                "quadratic_equation_solver" -> {
                    val a = requireRational(parameters, "a")
                    val b = requireRational(parameters, "b")
                    val c = requireRational(parameters, "c")
                    if (a.isZero()) throw CalcMath("Coefficient 'a' must be non-zero for a quadratic equation")
                    val d = b * b - Rational.of(BigInteger.valueOf(4)) * a * c
                    val twoA = Rational.of(BigInteger.TWO) * a
                    val steps = mutableListOf(
                        "Equation: (${a})x^2 + (${b})x + ($c) = 0",
                        "Discriminant D = b^2 - 4ac = (${b})^2 - 4(${a})(${c}) = $d"
                    )
                    val formatted: String
                    if (d.signum() > 0) {
                        val sqrtD = d.exactSqrtOrNull()
                        if (sqrtD != null) {
                            val x1 = (-b + sqrtD) / twoA
                            val x2 = (-b - sqrtD) / twoA
                            steps.add("sqrt(D) = $sqrtD (exact)")
                            steps.add("x1 = (-$b + $sqrtD) / $twoA = $x1")
                            steps.add("x2 = (-$b - $sqrtD) / $twoA = $x2")
                            formatted = if (x1 == x2) "x = $x1" else "x1 = $x1, x2 = $x2"
                        } else {
                            val dDec = d.toBigDecimal()
                            val sqrtDec = sqrt(dDec)
                            val bDec = b.toBigDecimal()
                            val twoADec = twoA.toBigDecimal()
                            val x1 = format(bDec.negate().add(sqrtDec).divide(twoADec, MC))
                            val x2 = format(bDec.negate().subtract(sqrtDec).divide(twoADec, MC))
                            steps.add("sqrt(D) â‰ˆ ${format(sqrtDec)}")
                            steps.add("x1 = $x1, x2 = $x2")
                            formatted = "x1 = $x1, x2 = $x2"
                        }
                    } else if (d.isZero()) {
                        val x = -b / twoA
                        steps.add("D = 0, repeated root: x = -b / (2a) = $x")
                        formatted = "x = $x"
                    } else {
                        val absD = -d
                        val sqrtAbsD = absD.exactSqrtOrNull()?.toBigDecimal() ?: sqrt(absD.toBigDecimal())
                        val real = format((-b / twoA).toBigDecimal())
                        val imag = format(sqrtAbsD.divide(twoA.toBigDecimal().abs(), MC))
                        steps.add("D < 0, complex conjugate roots")
                        steps.add("x = $real Â± ${imag}i")
                        formatted = "x1 = $real + ${imag}i, x2 = $real - ${imag}i"
                    }
                    val trace = CalculationTrace(
                        formula = "x = (-b Â± sqrt(b^2 - 4ac)) / (2a)",
                        inputs = mapOf("a" to "$a", "b" to "$b", "c" to "$c"),
                        steps = steps,
                        intermediateResults = mapOf("discriminant" to "$d"),
                        finalAnswer = formatted
                    )
                    CalcResult.Success("(${a})x^2 + (${b})x + ($c) = 0", formatted, trace)
                }
                // --- 13. Polynomial Evaluator (Horner's Method) ---
                "polynomial_evaluator" -> {
                    val poly = Polynomial.parse(requireParam(parameters, "coefficients"))
                    val x = requireRational(parameters, "x")
                    val steps = mutableListOf("P(x) = $poly, evaluate at x = $x")
                    var acc = poly.coeffs.first()
                    steps.add("Horner start: $acc")
                    for (i in 1 until poly.coeffs.size) {
                        val next = acc * x + poly.coeffs[i]
                        steps.add("($acc) * ($x) + (${poly.coeffs[i]}) = $next")
                        acc = next
                    }
                    val trace = CalculationTrace(
                        formula = "Horner's Method for P(x)",
                        inputs = mapOf("coefficients" to poly.coeffs.joinToString(", "), "x" to "$x"),
                        steps = steps,
                        finalAnswer = acc.toString()
                    )
                    CalcResult.Success("P($x)", acc.toString(), trace)
                }
                // --- 14. Polynomial Operations (Add, Subtract, Multiply, Divide) ---
                "polynomial_operations" -> {
                    val p1 = Polynomial.parse(requireParam(parameters, "p"))
                    val p2 = Polynomial.parse(requireParam(parameters, "q"))
                    val op = requireParam(parameters, "op").lowercase()
                    val steps = mutableListOf("P(x) = $p1", "Q(x) = $p2")
                    val formatted: String
                    val intermediates = mutableMapOf<String, String>()
                    when (op) {
                        "add", "+" -> {
                            val res = p1 + p2
                            steps.add("P(x) + Q(x) = $res")
                            formatted = res.toString()
                        }
                        "subtract", "sub", "-" -> {
                            val res = p1 - p2
                            steps.add("P(x) - Q(x) = $res")
                            formatted = res.toString()
                        }
                        "multiply", "mul", "*" -> {
                            val res = p1 * p2
                            steps.add("P(x) * Q(x) = $res")
                            formatted = res.toString()
                        }
                        "divide", "div", "/" -> {
                            val (q, r) = p1.divideWithRemainder(p2)
                            steps.add("Quotient = $q")
                            steps.add("Remainder = $r")
                            intermediates["quotient"] = q.toString()
                            intermediates["remainder"] = r.toString()
                            formatted = if (r.isZero()) q.toString() else "Q = $q, R = $r"
                        }
                        else -> throw CalcSyntax("Unknown polynomial operation '$op'")
                    }
                    val trace = CalculationTrace(
                        formula = "Polynomial $op",
                        inputs = mapOf("p" to p1.toString(), "q" to p2.toString(), "op" to op),
                        steps = steps,
                        intermediateResults = intermediates,
                        finalAnswer = formatted
                    )
                    CalcResult.Success("($p1) $op ($p2)", formatted, trace)
                }
                // --- 15. Polynomial Roots (Find Zeroes) ---
                "polynomial_roots" -> {
                    val poly = Polynomial.parse(requireParam(parameters, "coefficients"))
                    if (poly.degree() <= 0) throw CalcMath("Constant polynomial has no variable roots")
                    val steps = mutableListOf("P(x) = $poly")
                    val (roots, rem) = poly.findRationalRoots(steps)
                    val allRoots = roots.toMutableList()
                    if (rem.degree() == 2) {
                        val a = rem.coeffs[0]; val b = rem.coeffs[1]; val c = rem.coeffs[2]
                        val d = b * b - Rational.of(BigInteger.valueOf(4)) * a * c
                        val twoA = Rational.of(BigInteger.TWO) * a
                        if (d.signum() > 0) {
                            val sd = d.exactSqrtOrNull()
                            if (sd != null) {
                                allRoots.add((-b + sd) / twoA)
                                allRoots.add((-b - sd) / twoA)
                            }
                        } else if (d.isZero()) {
                            allRoots.add(-b / twoA)
                        }
                    }
                    val formatted = if (allRoots.isEmpty()) "No rational roots" else allRoots.joinToString(", ")
                    val trace = CalculationTrace(
                        formula = "Rational Root Theorem + Synthetic Division",
                        inputs = mapOf("coefficients" to poly.coeffs.joinToString(", ")),
                        steps = steps,
                        intermediateResults = mapOf("remaining_factor" to rem.toString()),
                        finalAnswer = formatted
                    )
                    CalcResult.Success("roots($poly)", formatted, trace)
                }
                // --- 16. Polynomial Factorizer (Symbolic Factorization) ---
                "polynomial_factorizer" -> {
                    val poly = Polynomial.parse(requireParam(parameters, "coefficients"))
                    if (poly.degree() <= 0) {
                        val trace = CalculationTrace(
                            formula = "Polynomial Factorization",
                            inputs = mapOf("coefficients" to poly.coeffs.joinToString(", ")),
                            steps = listOf("Constant polynomial: $poly"),
                            finalAnswer = poly.toString()
                        )
                        return CalcResult.Success("factor($poly)", poly.toString(), trace)
                    }
                    val steps = mutableListOf("P(x) = $poly")
                    val (roots, rem) = poly.findRationalRoots(steps)
                    val leading = rem.leadingCoeff()
                    val monicRem = if (leading != Rational.ONE) rem.scale(Rational.ONE / leading) else rem
                    val factorParts = mutableListOf<String>()
                    if (leading != Rational.ONE) {
                        factorParts.add(if (leading == -Rational.ONE) "-" else leading.toString())
                    }
                    for (r in roots) {
                        factorParts.add(formatLinearFactor(r))
                    }
                    if (monicRem.degree() > 0) {
                        factorParts.add("($monicRem)")
                    }
                    val formatted = factorParts.joinToString("")
                    steps.add("Factored form: $formatted")
                    val trace = CalculationTrace(
                        formula = "P(x) = a * prod(x - r_i) * Q(x)",
                        inputs = mapOf("coefficients" to poly.coeffs.joinToString(", ")),
                        steps = steps,
                        finalAnswer = formatted
                    )
                    CalcResult.Success("factor($poly)", formatted, trace)
                }
                // --- 17. Polynomial Coefficient Relations (Vieta's Formulas) ---
                "polynomial_coefficient_relations" -> {
                    val poly = Polynomial.parse(requireParam(parameters, "coefficients"))
                    val n = poly.degree()
                    if (n < 1) throw CalcMath("Polynomial degree must be at least 1")
                    val a = poly.coeffs[0]
                    val sumOfRoots = -poly.coeffs[1] / a
                    val sign = if (n % 2 == 0) Rational.ONE else -Rational.ONE
                    val productOfRoots = sign * (poly.coeffs.last() / a)
                    val steps = mutableListOf(
                        "P(x) = $poly (degree $n, leading coeff a_n = $a)",
                        "Sum of zeroes = -(${poly.coeffs[1]}) / $a = $sumOfRoots"
                    )
                    val intermediates = mutableMapOf("sum" to "$sumOfRoots", "product" to "$productOfRoots")
                    if (n >= 3) {
                        val pairwiseSum = poly.coeffs[2] / a
                        intermediates["pairwise_product_sum"] = "$pairwiseSum"
                        steps.add("Sum of pairwise products = (${poly.coeffs[2]}) / $a = $pairwiseSum")
                    }
                    steps.add("Product of zeroes = (${sign}) * (${poly.coeffs.last()}) / $a = $productOfRoots")
                    val formatted = "sum = $sumOfRoots, product = $productOfRoots"
                    val trace = CalculationTrace(
                        formula = "Vieta's Formulas: sum = -a_{n-1}/a_n, product = (-1)^n * a_0/a_n",
                        inputs = mapOf("coefficients" to poly.coeffs.joinToString(", ")),
                        steps = steps,
                        intermediateResults = intermediates,
                        finalAnswer = formatted
                    )
                    CalcResult.Success("vieta($poly)", formatted, trace)
                }
                // --- 18. Polynomial Constructor (Build from Roots) ---
                "polynomial_constructor" -> {
                    val rawRoots = requireParam(parameters, "roots")
                    val roots = rawRoots.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                        .map { Rational.parse(it) }
                    if (roots.isEmpty()) throw CalcSyntax("At least one root is required")
                    val scale = parameters["a"]?.let { Rational.parse(it) } ?: Rational.ONE
                    var poly = Polynomial(listOf(scale))
                    val steps = mutableListOf("Start with leading coefficient a = $scale")
                    for (r in roots) {
                        val factor = Polynomial(listOf(Rational.ONE, -r))
                        poly *= factor
                        steps.add("Multiply by ${formatLinearFactor(r)} -> $poly")
                    }
                    val formatted = poly.toString()
                    val trace = CalculationTrace(
                        formula = "P(x) = a * prod(x - r_i)",
                        inputs = mapOf("roots" to roots.joinToString(", "), "a" to "$scale"),
                        steps = steps,
                        finalAnswer = formatted
                    )
                    CalcResult.Success("polynomial_from_roots(${roots.joinToString(", ")})", formatted, trace)
                }
                else -> throw CalcSyntax("Unknown polynomial_engine operation '$operation'")
            }
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Invalid parameters")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Math error")
        }
    }

    /**
     * Phase 4: Domain-level Arithmetic Progression (AP) / Sequence engine.
     */
    fun sequenceEngine(operation: String, parameters: Map<String, String>): CalcResult {
        return try {
            when (operation.trim().lowercase()) {
                // --- 19. AP Validator (Check Arithmetic Progression) ---
                "ap_validator" -> {
                    val seq = requireParam(parameters, "sequence").split(",")
                        .map { it.trim() }.filter { it.isNotEmpty() }.map { Rational.parse(it) }
                    if (seq.size < 2) throw CalcSyntax("AP validation requires at least 2 terms")
                    val diffs = (0 until seq.size - 1).map { seq[it + 1] - seq[it] }
                    val firstDiff = diffs[0]
                    val isAp = diffs.all { it == firstDiff }
                    val steps = diffs.mapIndexed { idx, diff ->
                        "a_${idx + 2} - a_${idx + 1} = ${seq[idx + 1]} - ${seq[idx]} = $diff"
                    }
                    val trace = CalculationTrace(
                        formula = "a_{k+1} - a_k = d (constant)",
                        inputs = mapOf("sequence" to seq.joinToString(", ")),
                        steps = steps + if (isAp) "All differences equal $firstDiff -> valid AP" else "Differences are not constant -> not an AP",
                        intermediateResults = if (isAp) mapOf("common_difference" to "$firstDiff") else emptyMap(),
                        finalAnswer = isAp.toString()
                    )
                    CalcResult.Success("is_ap(${seq.joinToString(", ")})", isAp.toString(), trace)
                }
                // --- 20. AP Common Difference (d) ---
                "ap_common_difference" -> {
                    val d: Rational
                    val steps: List<String>
                    val inputs: Map<String, String>
                    if (parameters.containsKey("sequence")) {
                        val seq = parameters["sequence"]!!.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map { Rational.parse(it) }
                        if (seq.size < 2) throw CalcSyntax("At least 2 terms required")
                        d = seq[1] - seq[0]
                        for (i in 1 until seq.size - 1) {
                            if (seq[i + 1] - seq[i] != d) throw CalcMath("Sequence is not an arithmetic progression")
                        }
                        inputs = mapOf("sequence" to seq.joinToString(", "))
                        steps = listOf("d = a_2 - a_1 = ${seq[1]} - ${seq[0]} = $d")
                    } else {
                        val a = requireRational(parameters, "a")
                        val an = requireRational(parameters, "an")
                        val n = requireInt(parameters, "n")
                        if (n <= 1) throw CalcMath("Number of terms n must be > 1 to determine common difference")
                        d = (an - a) / Rational.of(BigInteger.valueOf((n - 1).toLong()))
                        inputs = mapOf("a" to "$a", "an" to "$an", "n" to "$n")
                        steps = listOf("d = (a_n - a) / (n - 1) = ($an - $a) / (${n - 1}) = $d")
                    }
                    val trace = CalculationTrace(
                        formula = "d = a_{n} - a_{n-1} = (a_n - a) / (n - 1)",
                        inputs = inputs,
                        steps = steps,
                        finalAnswer = d.toString()
                    )
                    CalcResult.Success("ap_common_difference", d.toString(), trace)
                }
                // --- 21. AP N-th Term (a_n) ---
                "ap_nth_term" -> {
                    val a = requireRational(parameters, "a")
                    val d = requireRational(parameters, "d")
                    val n = requireInt(parameters, "n")
                    if (n < 1) throw CalcMath("Term index n must be >= 1")
                    val nMinus1 = Rational.of(BigInteger.valueOf((n - 1).toLong()))
                    val an = a + nMinus1 * d
                    val trace = CalculationTrace(
                        formula = "a_n = a + (n - 1) * d",
                        inputs = mapOf("a" to "$a", "d" to "$d", "n" to "$n"),
                        steps = listOf(
                            "a_$n = $a + ($n - 1) * ($d)",
                            "a_$n = $a + ${nMinus1 * d} = $an"
                        ),
                        finalAnswer = an.toString()
                    )
                    CalcResult.Success("ap_nth_term(a=$a, d=$d, n=$n)", an.toString(), trace)
                }
                // --- 22. AP Term Position (Find n for Value) ---
                "ap_term_position" -> {
                    val a = requireRational(parameters, "a")
                    val d = requireRational(parameters, "d")
                    val value = requireRational(parameters, "value")
                    if (d.isZero()) {
                        if (a == value) {
                            val trace = CalculationTrace(
                                formula = "a_n = a + (n - 1) * d",
                                inputs = mapOf("a" to "$a", "d" to "0", "value" to "$value"),
                                steps = listOf("Every term equals $a when d = 0"),
                                finalAnswer = "1 (all terms equal $a)"
                            )
                            return CalcResult.Success("ap_term_position", "1", trace)
                        }
                        throw CalcMath("Common difference d = 0 and value $value != a ($a)")
                    }
                    val nRat = (value - a) / d + Rational.ONE
                    if (nRat.den != BigInteger.ONE || nRat.num <= BigInteger.ZERO) {
                        throw CalcMath("$value is not a term of the AP (computed n = $nRat)")
                    }
                    val n = nRat.num.toString()
                    val trace = CalculationTrace(
                        formula = "n = ((a_n - a) / d) + 1",
                        inputs = mapOf("a" to "$a", "d" to "$d", "value" to "$value"),
                        steps = listOf(
                            "$value = $a + (n - 1) * ($d)",
                            "n - 1 = ($value - $a) / ($d) = ${(value - a) / d}",
                            "n = $n"
                        ),
                        finalAnswer = n
                    )
                    CalcResult.Success("ap_term_position(value=$value)", n, trace)
                }
                // --- 23. AP Missing Terms (Interpolate Terms) ---
                "ap_missing_terms" -> {
                    val start = requireRational(parameters, "start")
                    val end = requireRational(parameters, "end")
                    val count = requireInt(parameters, "count")
                    if (count < 1) throw CalcMath("Number of missing terms 'count' must be >= 1")
                    val gaps = Rational.of(BigInteger.valueOf((count + 1).toLong()))
                    val d = (end - start) / gaps
                    val missing = (1..count).map { i ->
                        start + Rational.of(BigInteger.valueOf(i.toLong())) * d
                    }
                    val formatted = missing.joinToString(", ")
                    val trace = CalculationTrace(
                        formula = "d = (end - start) / (count + 1)",
                        inputs = mapOf("start" to "$start", "end" to "$end", "count" to "$count"),
                        steps = listOf(
                            "Common difference d = ($end - $start) / ($count + 1) = $d",
                            "Missing terms: $formatted"
                        ),
                        intermediateResults = mapOf("common_difference" to "$d"),
                        finalAnswer = formatted
                    )
                    CalcResult.Success("ap_missing_terms($start .. $end)", formatted, trace)
                }
                // --- 24. AP Sum of Terms (S_n) ---
                "ap_sum" -> {
                    val a = requireRational(parameters, "a")
                    val n = requireInt(parameters, "n")
                    if (n < 1) throw CalcMath("Number of terms n must be >= 1")
                    val nRat = Rational.of(BigInteger.valueOf(n.toLong()))
                    val two = Rational.of(BigInteger.TWO)
                    val sum: Rational
                    val formula: String
                    val steps: List<String>
                    val inputs: MutableMap<String, String> = mutableMapOf("a" to "$a", "n" to "$n")
                    if (parameters.containsKey("l")) {
                        val l = requireRational(parameters, "l")
                        inputs["l"] = "$l"
                        sum = (nRat / two) * (a + l)
                        formula = "S_n = (n / 2) * (a + l)"
                        steps = listOf("S_$n = ($n / 2) * ($a + $l) = $sum")
                    } else {
                        val d = requireRational(parameters, "d")
                        inputs["d"] = "$d"
                        val nMinus1 = Rational.of(BigInteger.valueOf((n - 1).toLong()))
                        sum = (nRat / two) * (two * a + nMinus1 * d)
                        formula = "S_n = (n / 2) * (2a + (n - 1) * d)"
                        steps = listOf(
                            "S_$n = ($n / 2) * (2($a) + ($n - 1) * ($d))",
                            "S_$n = ${nRat / two} * (${two * a + nMinus1 * d}) = $sum"
                        )
                    }
                    val trace = CalculationTrace(
                        formula = formula,
                        inputs = inputs,
                        steps = steps,
                        finalAnswer = sum.toString()
                    )
                    CalcResult.Success("ap_sum(n=$n)", sum.toString(), trace)
                }
                // --- 25. AP Term Count (Find n from First/Last/d) ---
                "ap_term_count" -> {
                    val a = requireRational(parameters, "a")
                    val l = requireRational(parameters, "l")
                    val d = requireRational(parameters, "d")
                    if (d.isZero()) throw CalcMath("Common difference d cannot be zero when counting terms from a and l")
                    val nRat = (l - a) / d + Rational.ONE
                    if (nRat.den != BigInteger.ONE || nRat.num <= BigInteger.ZERO) {
                        throw CalcMath("No valid integer term count n exists (computed n = $nRat)")
                    }
                    val n = nRat.num.toString()
                    val trace = CalculationTrace(
                        formula = "n = ((l - a) / d) + 1",
                        inputs = mapOf("a" to "$a", "l" to "$l", "d" to "$d"),
                        steps = listOf(
                            "n = (($l - $a) / ($d)) + 1",
                            "n = ${(l - a) / d} + 1 = $n"
                        ),
                        finalAnswer = n
                    )
                    CalcResult.Success("ap_term_count(a=$a, l=$l, d=$d)", n, trace)
                }
                else -> throw CalcSyntax("Unknown sequence_engine operation '$operation'")
            }
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Invalid parameters")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Math error")
        }
    }

    /**
     * Phase 5: Financial mathematics and Geometry engine.
     */
    fun financeAndGeometry(operation: String, parameters: Map<String, String>): CalcResult {
        return try {
            when (operation.trim().lowercase()) {
                // --- 26. Simple Interest (SI = P*R*T/100) ---
                "simple_interest" -> {
                    val p = requireDecimal(parameters, "principal")
                    val r = requireDecimal(parameters, "rate")
                    val t = requireDecimal(parameters, "time")
                    if (p.signum() < 0 || r.signum() < 0 || t.signum() < 0) {
                        throw CalcMath("Principal, rate, and time must be non-negative")
                    }
                    val si = fin(p.multiply(r).multiply(t).divide(BigDecimal(100), MC34))
                    val amount = fin(p.add(si))
                    val siStr = format(si)
                    val amtStr = format(amount)
                    val trace = CalculationTrace(
                        formula = "SI = (P * R * T) / 100, Amount = P + SI",
                        inputs = mapOf("principal" to format(p), "rate" to format(r), "time" to format(t)),
                        steps = listOf(
                            "SI = (${format(p)} * ${format(r)} * ${format(t)}) / 100 = $siStr",
                            "Amount = ${format(p)} + $siStr = $amtStr"
                        ),
                        intermediateResults = mapOf("interest" to siStr, "amount" to amtStr),
                        finalAnswer = "SI = $siStr, Amount = $amtStr"
                    )
                    CalcResult.Success("simple_interest(P=${format(p)}, R=${format(r)}, T=${format(t)})", "SI = $siStr, Amount = $amtStr", trace)
                }
                // --- 27. Compound Growth (A = P*(1 + R/(100n))^(nT)) ---
                "compound_growth" -> {
                    val p = requireDecimal(parameters, "principal")
                    val r = requireDecimal(parameters, "rate")
                    val t = requireDecimal(parameters, "time")
                    val n = parameters["n"]?.let { requireInt(parameters, "n") } ?: 1
                    if (p.signum() < 0 || r.signum() < 0 || t.signum() < 0 || n <= 0) {
                        throw CalcMath("Principal, rate, time must be non-negative and n > 0")
                    }
                    val ratePerPeriod = r.divide(BigDecimal(100L * n), MC34)
                    val factor = BigDecimal.ONE.add(ratePerPeriod)
                    val exponent = t.multiply(BigDecimal(n))
                    val amount = fin(p.multiply(power(factor, exponent)))
                    val ci = fin(amount.subtract(p))
                    val amtStr = format(amount)
                    val ciStr = format(ci)
                    val trace = CalculationTrace(
                        formula = "A = P * (1 + R / (100 * n))^(n * T), CI = A - P",
                        inputs = mapOf("principal" to format(p), "rate" to format(r), "time" to format(t), "n" to n.toString()),
                        steps = listOf(
                            "Rate per period = ${format(r)} / (100 * $n) = ${format(ratePerPeriod)}",
                            "A = ${format(p)} * (1 + ${format(ratePerPeriod)})^(${format(exponent)}) = $amtStr",
                            "CI = $amtStr - ${format(p)} = $ciStr"
                        ),
                        intermediateResults = mapOf("amount" to amtStr, "compound_interest" to ciStr),
                        finalAnswer = "Amount = $amtStr, CI = $ciStr"
                    )
                    CalcResult.Success("compound_growth(P=${format(p)}, R=${format(r)}, T=${format(t)}, n=$n)", "Amount = $amtStr, CI = $ciStr", trace)
                }
                // --- 28. Geometry Calculator (Area, Perimeter, Surface Area, Volume) ---
                "geometry_calculator" -> executeGeometry(parameters)
                else -> throw CalcSyntax("Unknown finance/geometry operation '$operation'")
            }
        } catch (e: CalcSyntax) {
            CalcResult.Failure(CalcErrorKind.SYNTAX, e.message ?: "Invalid parameters")
        } catch (e: CalcMath) {
            CalcResult.Failure(CalcErrorKind.MATH, e.message ?: "Math error")
        }
    }

    private fun executeGeometry(params: Map<String, String>): CalcResult {
        val shape = requireParam(params, "shape").lowercase()
        val metric = requireParam(params, "metric").lowercase()
        val pi = BigDecimal("3.14159265358979323846")
        fun positive(key: String): BigDecimal {
            val v = requireDecimal(params, key)
            if (v.signum() <= 0) throw CalcMath("Dimension '$key' must be positive")
            return v
        }
        val formula: String
        val result: BigDecimal
        val step: String
        val inputs = mutableMapOf("shape" to shape, "metric" to metric)
        when (shape to metric) {
            "circle" to "area" -> {
                val r = positive("radius"); inputs["radius"] = format(r)
                formula = "A = pi * r^2"
                result = fin(pi.multiply(r).multiply(r))
                step = "A = pi * ${format(r)}^2 = ${format(result)}"
            }
            "circle" to "circumference", "circle" to "perimeter" -> {
                val r = positive("radius"); inputs["radius"] = format(r)
                formula = "C = 2 * pi * r"
                result = fin(BigDecimal(2).multiply(pi).multiply(r))
                step = "C = 2 * pi * ${format(r)} = ${format(result)}"
            }
            "rectangle" to "area" -> {
                val l = positive("length"); val w = positive("width")
                inputs["length"] = format(l); inputs["width"] = format(w)
                formula = "A = l * w"
                result = fin(l.multiply(w))
                step = "A = ${format(l)} * ${format(w)} = ${format(result)}"
            }
            "rectangle" to "perimeter" -> {
                val l = positive("length"); val w = positive("width")
                inputs["length"] = format(l); inputs["width"] = format(w)
                formula = "P = 2 * (l + w)"
                result = fin(BigDecimal(2).multiply(l.add(w)))
                step = "P = 2 * (${format(l)} + ${format(w)}) = ${format(result)}"
            }
            "square" to "area" -> {
                val s = positive("side"); inputs["side"] = format(s)
                formula = "A = s^2"
                result = fin(s.multiply(s))
                step = "A = ${format(s)}^2 = ${format(result)}"
            }
            "square" to "perimeter" -> {
                val s = positive("side"); inputs["side"] = format(s)
                formula = "P = 4 * s"
                result = fin(BigDecimal(4).multiply(s))
                step = "P = 4 * ${format(s)} = ${format(result)}"
            }
            "triangle" to "area" -> {
                val b = positive("base"); val h = positive("height")
                inputs["base"] = format(b); inputs["height"] = format(h)
                formula = "A = (1/2) * b * h"
                result = fin(b.multiply(h).divide(BigDecimal(2), MC34))
                step = "A = 0.5 * ${format(b)} * ${format(h)} = ${format(result)}"
            }
            "triangle" to "perimeter" -> {
                val a = positive("a"); val b = positive("b"); val c = positive("c")
                inputs["a"] = format(a); inputs["b"] = format(b); inputs["c"] = format(c)
                formula = "P = a + b + c"
                result = fin(a.add(b).add(c))
                step = "P = ${format(a)} + ${format(b)} + ${format(c)} = ${format(result)}"
            }
            "cube" to "surface_area" -> {
                val s = positive("side"); inputs["side"] = format(s)
                formula = "SA = 6 * s^2"
                result = fin(BigDecimal(6).multiply(s.pow(2)))
                step = "SA = 6 * ${format(s)}^2 = ${format(result)}"
            }
            "cuboid" to "surface_area" -> {
                val l = positive("length"); val w = positive("width"); val h = positive("height")
                inputs["length"] = format(l); inputs["width"] = format(w); inputs["height"] = format(h)
                formula = "SA = 2 * (lw + wh + hl)"
                result = fin(BigDecimal(2).multiply(l.multiply(w).add(w.multiply(h)).add(h.multiply(l))))
                step = "SA = 2 * (${format(l)}*${format(w)} + ${format(w)}*${format(h)} + ${format(h)}*${format(l)}) = ${format(result)}"
            }
            "cylinder" to "surface_area" -> {
                val r = positive("radius"); val h = positive("height")
                inputs["radius"] = format(r); inputs["height"] = format(h)
                formula = "SA = 2 * pi * r * (r + h)"
                result = fin(BigDecimal(2).multiply(pi).multiply(r).multiply(r.add(h)))
                step = "SA = 2 * pi * ${format(r)} * (${format(r)} + ${format(h)}) = ${format(result)}"
            }
            "sphere" to "surface_area" -> {
                val r = positive("radius"); inputs["radius"] = format(r)
                formula = "SA = 4 * pi * r^2"
                result = fin(BigDecimal(4).multiply(pi).multiply(r.pow(2)))
                step = "SA = 4 * pi * ${format(r)}^2 = ${format(result)}"
            }
            "cube" to "volume" -> {
                val s = positive("side"); inputs["side"] = format(s)
                formula = "V = s^3"
                result = fin(s.pow(3))
                step = "V = ${format(s)}^3 = ${format(result)}"
            }
            "cuboid" to "volume" -> {
                val l = positive("length"); val w = positive("width"); val h = positive("height")
                inputs["length"] = format(l); inputs["width"] = format(w); inputs["height"] = format(h)
                formula = "V = l * w * h"
                result = fin(l.multiply(w).multiply(h))
                step = "V = ${format(l)} * ${format(w)} * ${format(h)} = ${format(result)}"
            }
            "cylinder" to "volume" -> {
                val r = positive("radius"); val h = positive("height")
                inputs["radius"] = format(r); inputs["height"] = format(h)
                formula = "V = pi * r^2 * h"
                result = fin(pi.multiply(r).multiply(r).multiply(h))
                step = "V = pi * ${format(r)}^2 * ${format(h)} = ${format(result)}"
            }
            "cone" to "volume" -> {
                val r = positive("radius"); val h = positive("height")
                inputs["radius"] = format(r); inputs["height"] = format(h)
                formula = "V = (1/3) * pi * r^2 * h"
                result = fin(pi.multiply(r).multiply(r).multiply(h).divide(BigDecimal(3), MC34))
                step = "V = (1/3) * pi * ${format(r)}^2 * ${format(h)} = ${format(result)}"
            }
            "sphere" to "volume" -> {
                val r = positive("radius"); inputs["radius"] = format(r)
                formula = "V = (4/3) * pi * r^3"
                result = fin(BigDecimal(4).multiply(pi).multiply(r.pow(3)).divide(BigDecimal(3), MC34))
                step = "V = (4/3) * pi * ${format(r)}^3 = ${format(result)}"
            }
            else -> throw CalcSyntax("Unsupported geometry calculation: $shape $metric")
        }
        val formatted = format(result)
        val trace = CalculationTrace(
            formula = formula,
            inputs = inputs,
            steps = listOf(step),
            finalAnswer = formatted
        )
        return CalcResult.Success("geometry($shape, $metric)", formatted, trace)
    }
}

private class CalcSyntax(message: String) : Exception(message)
private class CalcMath(message: String) : Exception(message)

// ---------- tokens ----------
private sealed interface Tok
private data class Num(val v: BigDecimal) : Tok
private data class Op(val c: Char) : Tok
private object LP : Tok
private object RP : Tok
private data class Fn(val name: String) : Tok
private object OfTok : Tok

private fun describe(t: Tok): String = when (t) {
    is Num -> t.v.toPlainString()
    is Op -> t.c.toString()
    LP -> "("
    RP -> ")"
    is Fn -> t.name
    OfTok -> "of"
}

private fun tokenize(s: String): List<Tok> {
    val out = ArrayList<Tok>()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c == ' ' -> i++
            c in '0'..'9' || c == '.' -> {
                val start = i
                var dots = 0
                while (i < s.length && (s[i] in '0'..'9' || s[i] == '.')) {
                    if (s[i] == '.') dots++
                    i++
                }
                val text = s.substring(start, i)
                if (dots > 1 || text == ".") throw CalcSyntax("Invalid number '$text'")
                out.add(Num(BigDecimal(text)))
            }
            c in 'a'..'z' -> {
                val start = i
                while (i < s.length && s[i] in 'a'..'z') i++
                when (val name = s.substring(start, i)) {
                    "sqrt", "cbrt" -> out.add(Fn(name))
                    "of" -> out.add(OfTok)
                    else -> throw CalcSyntax("Unknown word '$name'")
                }
            }
            c == '(' -> { out.add(LP); i++ }
            c == ')' -> { out.add(RP); i++ }
            c == '*' && i + 1 < s.length && s[i + 1] == '*' -> { out.add(Op('^')); i += 2 }
            c in "+-*/^%" -> { out.add(Op(c)); i++ }
            else -> throw CalcSyntax("Unexpected character '$c'")
        }
    }
    return out
}

// ---------- numbers ----------
private val MC = MathContext(20, RoundingMode.HALF_UP)
private val MC34 = MathContext(34, RoundingMode.HALF_UP)

/** Reject absurdly large results; round only when the number has grown past what exact output needs. */
private fun fin(x: BigDecimal): BigDecimal {
    if (x.signum() != 0 && x.precision() - x.scale() > 300) throw CalcMath("The number is too large to show")
    return if (x.precision() > 220) x.round(MC34) else x
}

private fun format(x: BigDecimal): String {
    var r = x
    if (r.scale() > 10) r = r.setScale(10, RoundingMode.HALF_UP)
    r = r.stripTrailingZeros()
    return if (r.signum() == 0) "0" else r.toPlainString()
}

private fun power(base: BigDecimal, exp: BigDecimal): BigDecimal {
    val isInteger = exp.signum() == 0 || exp.stripTrailingZeros().scale() <= 0
    if (isInteger) {
        val n = exp.toBigInteger()
        if (n.abs() > BigInteger.valueOf(1000)) throw CalcMath("The exponent is too large")
        val k = n.toInt()
        if (k < 0 && base.signum() == 0) throw CalcMath("Zero cannot be raised to a negative power")
        val m = Math.abs(k)
        val pw = if (base.precision().toLong() * m <= 200) base.pow(m) else base.pow(m, MC34)
        return fin(if (k >= 0) pw else BigDecimal.ONE.divide(pw, MC))
    }
    if (base.signum() < 0) throw CalcMath("A negative number cannot be raised to a fractional power")
    val r = Math.pow(base.toDouble(), exp.toDouble())
    if (r.isNaN() || r.isInfinite()) throw CalcMath("The number is too large to show")
    return fin(BigDecimal.valueOf(r))
}

private fun sqrt(x: BigDecimal): BigDecimal {
    if (x.signum() == 0) return BigDecimal.ZERO
    var g = BigDecimal(Math.sqrt(x.toDouble())).let { if (it.signum() == 0) BigDecimal.ONE else it }
    val two = BigDecimal(2)
    repeat(100) {
        val next = g.add(x.divide(g, MC34)).divide(two, MC34)
        if (next.compareTo(g) == 0) return next.round(MC)
        g = next
    }
    return g.round(MC)
}

private fun cbrt(x: BigDecimal): BigDecimal {
    if (x.signum() == 0) return BigDecimal.ZERO
    var g = BigDecimal(Math.cbrt(x.toDouble())).let { if (it.signum() == 0) BigDecimal.ONE else it }
    val two = BigDecimal(2)
    val three = BigDecimal(3)
    repeat(100) {
        val next = g.multiply(two).add(x.divide(g.multiply(g), MC34)).divide(three, MC34)
        if (next.compareTo(g) == 0) return next.round(MC)
        g = next
    }
    return g.round(MC)
}

private fun nthRoot(x: BigDecimal, n: Int): BigDecimal {
    if (n == 1) return x
    if (n == 2) return sqrt(x)
    if (n == 3) return cbrt(x)
    if (x.signum() == 0) return BigDecimal.ZERO
    val nBd = BigDecimal(n)
    val nMinus1 = BigDecimal(n - 1)
    var g = BigDecimal(Math.pow(x.toDouble(), 1.0 / n)).let { if (it.signum() == 0) BigDecimal.ONE else it }
    repeat(120) {
        val gPow = g.pow(n - 1, MC34)
        val next = g.multiply(nMinus1).add(x.divide(gPow, MC34)).divide(nBd, MC34)
        if (next.compareTo(g) == 0) return next.round(MC)
        g = next
    }
    return g.round(MC)
}

private fun applyFn(name: String, x: BigDecimal): BigDecimal = when (name) {
    "sqrt" -> {
        if (x.signum() < 0) throw CalcMath("The square root of a negative number is not a real number")
        fin(sqrt(x))
    }
    "cbrt" -> {
        val r = cbrt(x.abs())
        fin(if (x.signum() < 0) r.negate() else r)
    }
    else -> throw CalcSyntax("Unknown function '$name'")
}

// ---------- number theory helpers ----------
private fun smallestDivisor(n: BigInteger): BigInteger {
    if (n.mod(BigInteger.TWO) == BigInteger.ZERO) return BigInteger.TWO
    val three = BigInteger.valueOf(3)
    if (n.mod(three) == BigInteger.ZERO) return three
    var d = BigInteger.valueOf(5)
    val six = BigInteger.valueOf(6)
    while (d.multiply(d) <= n) {
        if (n.mod(d) == BigInteger.ZERO) return d
        val dPlus2 = d.add(BigInteger.TWO)
        if (n.mod(dPlus2) == BigInteger.ZERO) return dPlus2
        d = d.add(six)
    }
    return n
}

private fun factorize(n: BigInteger): Map<BigInteger, Int> {
    val map = linkedMapOf<BigInteger, Int>()
    var rem = n
    var count = 0
    while (rem.mod(BigInteger.TWO) == BigInteger.ZERO) {
        rem = rem.divide(BigInteger.TWO)
        count++
    }
    if (count > 0) map[BigInteger.TWO] = count
    var d = BigInteger.valueOf(3)
    while (d.multiply(d) <= rem) {
        var c = 0
        while (rem.mod(d) == BigInteger.ZERO) {
            rem = rem.divide(d)
            c++
        }
        if (c > 0) map[d] = c
        d = d.add(BigInteger.TWO)
    }
    if (rem > BigInteger.ONE) map[rem] = 1
    return map
}

private fun gcdWithSteps(a: BigInteger, b: BigInteger, steps: MutableList<String>): BigInteger {
    var x = a.abs()
    var y = b.abs()
    while (y != BigInteger.ZERO) {
        val rem = x.mod(y)
        steps.add("$x = $y * ${x.divide(y)} + $rem")
        x = y
        y = rem
    }
    return x
}

// ---------- parameter helpers ----------
private fun normalizeBinaryOp(raw: String): String = when (raw.trim().lowercase()) {
    "add", "plus", "+" -> "+"
    "subtract", "sub", "minus", "-" -> "-"
    "multiply", "mul", "times", "*", "x", "Ã—" -> "*"
    "divide", "div", "/", "Ã·" -> "/"
    else -> raw.trim()
}

private fun requireParam(params: Map<String, String>, key: String): String =
    params[key]?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw CalcSyntax("Missing required parameter '$key'")

private fun requireDecimal(params: Map<String, String>, key: String): BigDecimal {
    val raw = ExpressionText.normalize(requireParam(params, key))
    return raw.toBigDecimalOrNull() ?: throw CalcSyntax("Invalid number '$raw' for '$key'")
}

private fun requireInt(params: Map<String, String>, key: String): Int {
    val raw = ExpressionText.normalize(requireParam(params, key))
    return raw.toIntOrNull() ?: throw CalcSyntax("Invalid integer '$raw' for '$key'")
}

private fun requireBigInt(params: Map<String, String>, key: String): BigInteger {
    val raw = ExpressionText.normalize(requireParam(params, key))
    return raw.toBigIntegerOrNull() ?: throw CalcSyntax("Invalid integer '$raw' for '$key'")
}

private fun requireDecimalList(params: Map<String, String>, key: String): List<BigDecimal> {
    val raw = requireParam(params, key)
    val parts = raw.split(",").map { ExpressionText.normalize(it).trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) throw CalcSyntax("Parameter '$key' must not be empty")
    return parts.map { it.toBigDecimalOrNull() ?: throw CalcSyntax("Invalid number '$it' in '$key'") }
}

private fun requireBigIntList(params: Map<String, String>, key: String): List<BigInteger> {
    val raw = requireParam(params, key)
    val parts = raw.split(",").map { ExpressionText.normalize(it).trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) throw CalcSyntax("Parameter '$key' must not be empty")
    return parts.map { it.toBigIntegerOrNull() ?: throw CalcSyntax("Invalid integer '$it' in '$key'") }
}

private fun requireRational(params: Map<String, String>, key: String): Rational =
    Rational.parse(requireParam(params, key))

// ---------- exact rational arithmetic ----------
private class Rational private constructor(val num: BigInteger, val den: BigInteger) : Comparable<Rational> {
    operator fun plus(other: Rational): Rational = of(
        num.multiply(other.den).add(other.num.multiply(den)),
        den.multiply(other.den)
    )

    operator fun minus(other: Rational): Rational = of(
        num.multiply(other.den).subtract(other.num.multiply(den)),
        den.multiply(other.den)
    )

    operator fun times(other: Rational): Rational = of(
        num.multiply(other.num),
        den.multiply(other.den)
    )

    operator fun div(other: Rational): Rational {
        if (other.num == BigInteger.ZERO) throw CalcMath("Division by zero is undefined")
        return of(num.multiply(other.den), den.multiply(other.num))
    }

    operator fun unaryMinus(): Rational = Rational(num.negate(), den)

    fun pow(exp: Int): Rational {
        if (Math.abs(exp) > 1000) throw CalcMath("The exponent is too large")
        return when {
            exp == 0 -> ONE
            exp > 0 -> of(num.pow(exp), den.pow(exp))
            else -> {
                if (num == BigInteger.ZERO) throw CalcMath("Zero cannot be raised to a negative power")
                val m = -exp
                of(den.pow(m), num.pow(m))
            }
        }
    }

    fun isZero(): Boolean = num == BigInteger.ZERO
    fun signum(): Int = num.signum()
    fun abs(): Rational = if (num.signum() < 0) -this else this
    fun toBigDecimal(): BigDecimal = BigDecimal(num).divide(BigDecimal(den), MC)

    fun exactSqrtOrNull(): Rational? {
        if (num.signum() < 0) return null
        if (num == BigInteger.ZERO) return ZERO
        val sn = intSqrtOrNull(num) ?: return null
        val sd = intSqrtOrNull(den) ?: return null
        return of(sn, sd)
    }

    override fun compareTo(other: Rational): Int =
        num.multiply(other.den).compareTo(other.num.multiply(den))

    override fun equals(other: Any?): Boolean =
        other is Rational && num == other.num && den == other.den

    override fun hashCode(): Int = 31 * num.hashCode() + den.hashCode()

    override fun toString(): String = if (den == BigInteger.ONE) num.toString() else "$num/$den"

    companion object {
        val ZERO = Rational(BigInteger.ZERO, BigInteger.ONE)
        val ONE = Rational(BigInteger.ONE, BigInteger.ONE)

        fun of(n: BigInteger, d: BigInteger = BigInteger.ONE): Rational {
            if (d == BigInteger.ZERO) throw CalcMath("Division by zero is undefined")
            if (n == BigInteger.ZERO) return ZERO
            val sign = if (d.signum() < 0) -1 else 1
            val sn = if (sign < 0) n.negate() else n
            val sd = d.abs()
            val g = sn.abs().gcd(sd)
            return Rational(sn.divide(g), sd.divide(g))
        }

        fun fromBigDecimal(bd: BigDecimal): Rational {
            val s = bd.stripTrailingZeros()
            val scale = s.scale()
            return if (scale <= 0) {
                of(s.toBigIntegerExact(), BigInteger.ONE)
            } else {
                of(s.unscaledValue(), BigInteger.TEN.pow(scale))
            }
        }

        fun parse(raw: String): Rational {
            val t = ExpressionText.normalize(raw).trim()
            if ('/' in t) {
                val parts = t.split('/')
                if (parts.size != 2) throw CalcSyntax("Invalid fraction '$raw'")
                val n = parts[0].trim().toBigDecimalOrNull() ?: throw CalcSyntax("Invalid numerator in '$raw'")
                val d = parts[1].trim().toBigDecimalOrNull() ?: throw CalcSyntax("Invalid denominator in '$raw'")
                return fromBigDecimal(n) / fromBigDecimal(d)
            }
            val bd = t.toBigDecimalOrNull() ?: throw CalcSyntax("Invalid rational number '$raw'")
            return fromBigDecimal(bd)
        }
    }
}

private fun intSqrtOrNull(n: BigInteger): BigInteger? {
    if (n.signum() < 0) return null
    if (n == BigInteger.ZERO || n == BigInteger.ONE) return n
    val root = n.sqrt()
    return if (root.multiply(root) == n) root else null
}

private fun formatLinearFactor(root: Rational): String = when {
    root.isZero() -> "x"
    root.signum() > 0 -> "(x - $root)"
    else -> "(x + ${-root})"
}

// ---------- symbolic polynomial over Q ----------
private class Polynomial(rawCoeffs: List<Rational>) {
    val coeffs: List<Rational> = run {
        val trimmed = rawCoeffs.dropWhile { it.isZero() }
        if (trimmed.isEmpty()) listOf(Rational.ZERO) else trimmed
    }

    fun degree(): Int = if (isZero()) 0 else coeffs.size - 1
    fun isZero(): Boolean = coeffs.size == 1 && coeffs[0].isZero()
    fun leadingCoeff(): Rational = coeffs[0]

    fun scale(k: Rational): Polynomial = Polynomial(coeffs.map { it * k })

    operator fun plus(other: Polynomial): Polynomial {
        val len = maxOf(coeffs.size, other.coeffs.size)
        val out = MutableList(len) { Rational.ZERO }
        for (i in coeffs.indices) {
            out[len - coeffs.size + i] = out[len - coeffs.size + i] + coeffs[i]
        }
        for (i in other.coeffs.indices) {
            out[len - other.coeffs.size + i] = out[len - other.coeffs.size + i] + other.coeffs[i]
        }
        return Polynomial(out)
    }

    operator fun minus(other: Polynomial): Polynomial = this + other.scale(-Rational.ONE)

    operator fun times(other: Polynomial): Polynomial {
        if (isZero() || other.isZero()) return Polynomial(listOf(Rational.ZERO))
        val out = MutableList(coeffs.size + other.coeffs.size - 1) { Rational.ZERO }
        for (i in coeffs.indices) {
            for (j in other.coeffs.indices) {
                out[i + j] = out[i + j] + coeffs[i] * other.coeffs[j]
            }
        }
        return Polynomial(out)
    }

    fun divideWithRemainder(divisor: Polynomial): Pair<Polynomial, Polynomial> {
        if (divisor.isZero()) throw CalcMath("Division by zero polynomial is undefined")
        if (degree() < divisor.degree() || isZero()) {
            return Polynomial(listOf(Rational.ZERO)) to this
        }
        val rem = coeffs.toMutableList()
        val degDiff = degree() - divisor.degree()
        val quot = MutableList(degDiff + 1) { Rational.ZERO }
        val leadDiv = divisor.leadingCoeff()
        for (i in 0..degDiff) {
            val factor = rem[i] / leadDiv
            quot[i] = factor
            if (!factor.isZero()) {
                for (j in divisor.coeffs.indices) {
                    rem[i + j] = rem[i + j] - factor * divisor.coeffs[j]
                }
            }
        }
        return Polynomial(quot) to Polynomial(rem)
    }

    fun evaluate(x: Rational): Rational {
        var acc = coeffs[0]
        for (i in 1 until coeffs.size) {
            acc = acc * x + coeffs[i]
        }
        return acc
    }

    fun findRationalRoots(steps: MutableList<String>): Pair<List<Rational>, Polynomial> {
        var current = this
        val roots = mutableListOf<Rational>()
        // Factor out x = 0 first
        while (current.degree() >= 1 && current.coeffs.last().isZero()) {
            roots.add(Rational.ZERO)
            current = Polynomial(current.coeffs.dropLast(1))
            steps.add("Factor out x (root 0) -> $current")
        }
        while (current.degree() >= 1) {
            // Clear denominators to apply Rational Root Theorem over Z
            var lcmDen = BigInteger.ONE
            for (c in current.coeffs) {
                lcmDen = lcmDen.divide(lcmDen.gcd(c.den)).multiply(c.den)
            }
            val intCoeffs = current.coeffs.map { (it * Rational.of(lcmDen)).num }
            val a0 = intCoeffs.last().abs()
            val an = intCoeffs.first().abs()
            val pDivs = positiveDivisors(a0)
            val qDivs = positiveDivisors(an)
            var found: Rational? = null
            outer@ for (p in pDivs) {
                for (q in qDivs) {
                    for (cand in listOf(Rational.of(p, q), Rational.of(p.negate(), q))) {
                        if (current.evaluate(cand).isZero()) {
                            found = cand
                            break@outer
                        }
                    }
                }
            }
            if (found == null) break
            roots.add(found)
            val (quot, _) = current.divideWithRemainder(Polynomial(listOf(Rational.ONE, -found)))
            steps.add("Found rational root x = $found; divide by ${formatLinearFactor(found)} -> $quot")
            current = quot
        }
        return roots to current
    }

    override fun toString(): String {
        if (isZero()) return "0"
        val deg = degree()
        val sb = StringBuilder()
        for (i in coeffs.indices) {
            val c = coeffs[i]
            if (c.isZero()) continue
            val pwr = deg - i
            val neg = c.signum() < 0
            val absC = c.abs()
            if (sb.isEmpty()) {
                if (neg) sb.append("-")
            } else {
                sb.append(if (neg) " - " else " + ")
            }
            val showCoeff = pwr == 0 || absC != Rational.ONE
            if (showCoeff) sb.append(absC)
            when {
                pwr == 1 -> sb.append("x")
                pwr > 1 -> sb.append("x^$pwr")
            }
        }
        return sb.toString()
    }

    companion object {
        fun parse(raw: String): Polynomial {
            val parts = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty()) throw CalcSyntax("Polynomial coefficients must not be empty")
            return Polynomial(parts.map { Rational.parse(it) })
        }

        private fun positiveDivisors(n: BigInteger): List<BigInteger> {
            if (n == BigInteger.ZERO) return listOf(BigInteger.ONE)
            val limit = 10000L
            val divs = mutableListOf<BigInteger>()
            var d = BigInteger.ONE
            while (d.multiply(d) <= n && d.toLong() <= limit) {
                if (n.mod(d) == BigInteger.ZERO) {
                    divs.add(d)
                    val other = n.divide(d)
                    if (other != d) divs.add(other)
                }
                d = d.add(BigInteger.ONE)
            }
            return divs.sorted()
        }
    }
}

// ---------- rational parser ----------
private class RationalParser(
    private val t: List<Tok>,
    private val steps: MutableList<String>? = null
) {
    private var p = 0

    private fun peek(): Tok? = t.getOrNull(p)
    private fun isOp(c: Char): Boolean {
        val x = peek()
        return x is Op && x.c == c
    }

    fun parseAll(): Rational {
        val v = parseExpr()
        if (p < t.size) throw CalcSyntax("Unexpected '${describe(t[p])}'")
        return v
    }

    private fun parseExpr(): Rational {
        var v = parseTerm()
        while (true) {
            if (isOp('+')) {
                p++
                val rhs = parseTerm()
                val res = v + rhs
                steps?.add("$v + $rhs = $res")
                v = res
            } else if (isOp('-')) {
                p++
                val rhs = parseTerm()
                val res = v - rhs
                steps?.add("$v - $rhs = $res")
                v = res
            } else return v
        }
    }

    private fun parseTerm(): Rational {
        var v = parseUnary()
        while (true) {
            val x = peek()
            v = when {
                x is Op && x.c == '*' -> {
                    p++
                    val rhs = parseUnary()
                    val res = v * rhs
                    steps?.add("$v * $rhs = $res")
                    res
                }
                x is Op && x.c == '/' -> {
                    p++
                    val rhs = parseUnary()
                    val res = v / rhs
                    steps?.add("$v / $rhs = $res")
                    res
                }
                x === LP -> {
                    val rhs = parseUnary()
                    val res = v * rhs
                    steps?.add("$v * $rhs = $res")
                    res
                }
                else -> return v
            }
        }
    }

    private fun parseUnary(): Rational = when {
        isOp('-') -> { p++; -parseUnary() }
        isOp('+') -> { p++; parseUnary() }
        else -> parsePower()
    }

    private fun parsePower(): Rational {
        val base = parsePrimary()
        if (isOp('^')) {
            p++
            val exp = parseUnary()
            if (exp.den != BigInteger.ONE) throw CalcMath("Rational exponent '$exp' is not supported in exact fraction mode")
            val res = base.pow(exp.num.toInt())
            steps?.add("($base)^$exp = $res")
            return res
        }
        return base
    }

    private fun parseBracketed(): Rational {
        val v = parseExpr()
        if (peek() !== RP) throw CalcSyntax("Missing closing bracket")
        p++
        return v
    }

    private fun parsePrimary(): Rational {
        val x = peek() ?: throw CalcSyntax("The expression ended unexpectedly")
        p++
        return when {
            x is Num -> Rational.fromBigDecimal(x.v)
            x === LP -> parseBracketed()
            x === RP -> throw CalcSyntax("Unexpected closing bracket")
            else -> throw CalcSyntax("Unexpected '${describe(x)}'")
        }
    }
}

// ---------- parser ----------
private class Parser(
    private val t: List<Tok>,
    private val steps: MutableList<String>? = null
) {
    private var p = 0

    private fun peek(): Tok? = t.getOrNull(p)
    private fun isOp(c: Char): Boolean {
        val x = peek()
        return x is Op && x.c == c
    }

    fun parseAll(): BigDecimal {
        val v = parseExpr()
        if (p < t.size) throw CalcSyntax("Unexpected '${describe(t[p])}'")
        return v
    }

    private fun parseExpr(): BigDecimal {
        var v = parseTerm()
        while (true) {
            if (isOp('+')) {
                p++
                val rhs = parseTerm()
                val res = fin(v.add(rhs))
                steps?.add("${format(v)} + ${format(rhs)} = ${format(res)}")
                v = res
            } else if (isOp('-')) {
                p++
                val rhs = parseTerm()
                val res = fin(v.subtract(rhs))
                steps?.add("${format(v)} - ${format(rhs)} = ${format(res)}")
                v = res
            } else return v
        }
    }

    private fun parseTerm(): BigDecimal {
        var v = parseUnary()
        while (true) {
            val x = peek()
            v = when {
                x is Op && x.c == '*' -> {
                    p++
                    val rhs = parseUnary()
                    val res = fin(v.multiply(rhs))
                    steps?.add("${format(v)} * ${format(rhs)} = ${format(res)}")
                    res
                }
                x is Op && x.c == '/' -> {
                    p++
                    val d = parseUnary()
                    if (d.signum() == 0) throw CalcMath("Division by zero is undefined")
                    val res = fin(v.divide(d, MC))
                    steps?.add("${format(v)} / ${format(d)} = ${format(res)}")
                    res
                }
                x === LP || x is Fn -> {
                    val rhs = parseUnary()
                    val res = fin(v.multiply(rhs))
                    steps?.add("${format(v)} * ${format(rhs)} = ${format(res)}")
                    res
                }
                else -> return v
            }
        }
    }

    private fun parseUnary(): BigDecimal = when {
        isOp('-') -> { p++; parseUnary().negate() }
        isOp('+') -> { p++; parseUnary() }
        else -> parsePower()
    }

    private fun parsePower(): BigDecimal {
        val base = parsePostfix()
        if (isOp('^')) {
            p++
            val exp = parseUnary()
            val res = power(base, exp)
            steps?.add("${format(base)} ^ ${format(exp)} = ${format(res)}")
            return res
        }
        return base
    }

    private fun parsePostfix(): BigDecimal {
        var v = parsePrimary()
        var percent = false
        while (isOp('%')) { p++; v = v.movePointLeft(2); percent = true }
        if (percent && peek() === OfTok) {
            p++
            val target = parsePower()
            val res = fin(v.multiply(target))
            steps?.add("${format(v.movePointRight(2))}% of ${format(target)} = ${format(res)}")
            v = res
        }
        return v
    }

    private fun parseBracketed(): BigDecimal {
        // the opening bracket has already been consumed
        val v = parseExpr()
        if (peek() !== RP) throw CalcSyntax("Missing closing bracket")
        p++
        return v
    }

    private fun parsePrimary(): BigDecimal {
        val x = peek() ?: throw CalcSyntax("The expression ended unexpectedly")
        p++
        return when {
            x is Num -> x.v
            x === LP -> parseBracketed()
            x is Fn -> {
                val arg = if (peek() === LP) { p++; parseBracketed() } else parsePrimary()
                val res = applyFn(x.name, arg)
                steps?.add("${x.name}(${format(arg)}) = ${format(res)}")
                res
            }
            x === RP -> throw CalcSyntax("Unexpected closing bracket")
            else -> throw CalcSyntax("Unexpected '${describe(x)}'")
        }
    }
}
