package com.education.offlineslm.math

/**
 * Step 4 of Page 2: Independent verification.
 * Any failure MUST result in `UNSUPPORTED_MATH` — never return an unverified number!
 *
 * Methods:
 * - Arithmetic: independent shunting-yard RPN evaluator over exact [Rational]
 * - Percentage: independent rational percentage formula
 * - Linear equation: exact substitution back into original left & right ASTs
 * - Linear system: exact substitution back into both original equations
 * - Polynomial factorise: expand factored form and compare every coefficient
 * - Polynomial roots/zeroes: exact substitution P(r) == 0, or Vieta's sum & product for surds
 */
open class MathVerifier(
    private val limits: MathLimits = MathLimits(),
) {
    open fun verify(task: Task, value: SolvedValue): VerificationResult {
        return try {
            when (task) {
                is Task.Arithmetic -> verifyArithmetic(task, value)
                is Task.Percentage -> verifyPercentage(task, value)
                is Task.LinearEquation -> verifyLinearEquation(task, value)
                is Task.LinearSystem -> verifyLinearSystem(task, value)
                is Task.PolynomialTask -> verifyPolynomial(task, value)
                else -> DomainMathVerifier.verify(task, value, limits)
            }
        } catch (e: Throwable) {
            VerificationResult(
                method = "exception",
                passed = false,
                detail = "Verification error: ${e.message ?: e::class.simpleName}",
            )
        }
    }

    private fun verifyArithmetic(task: Task.Arithmetic, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.ExactRational) {
            return VerificationResult("rpn_independent_eval", false, "Expected rational result.")
        }
        val tokens = MathLexer.tokenize(task.normalized, limits)
        val rpn = toRpn(tokens)
        val recomputed = evalRpn(rpn)
        val ok = recomputed == value.value
        return VerificationResult(
            method = "rpn_independent_eval",
            passed = ok,
            detail = if (ok) "RPN agrees: $recomputed" else "Mismatch: solver=${value.value}, rpn=$recomputed",
        )
    }

    private fun verifyPercentage(task: Task.Percentage, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.ExactRational) {
            return VerificationResult("percentage_recompute", false, "Expected rational result.")
        }
        val p = task.percent
        val expected = when (task.kind) {
            PercentageKind.STANDALONE -> p / Rational.of(100)
            PercentageKind.OF -> (task.base!! * p) / Rational.of(100)
            PercentageKind.INCREASE_BY -> task.base!! * (Rational.of(100) + p) / Rational.of(100)
            PercentageKind.DECREASE_BY -> task.base!! * (Rational.of(100) - p) / Rational.of(100)
            PercentageKind.WHAT_PERCENT -> (p * Rational.of(100)) / task.base!!
            PercentageKind.PERCENT_CHANGE -> ((p - task.base!!) * Rational.of(100)) / task.base.abs()
        }
        val ok = expected == value.value
        return VerificationResult(
            method = "percentage_recompute",
            passed = ok,
            detail = if (ok) "Recomputed agrees: $expected" else "Mismatch: solver=${value.value}, recomputed=$expected",
        )
    }

    private fun verifyLinearEquation(task: Task.LinearEquation, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.LinearSolution) {
            return VerificationResult("exact_substitution", false, "Expected linear solution.")
        }
        val env = mapOf(task.variable to value.value)
        val lhs = evalIndependent(task.left, env)
        val rhs = evalIndependent(task.right, env)
        val ok = lhs == rhs
        return VerificationResult(
            method = "exact_substitution",
            passed = ok,
            detail = if (ok) "LHS ($lhs) == RHS ($rhs) for ${task.variable}=${value.value}"
            else "Substitution failed: LHS=$lhs, RHS=$rhs",
        )
    }

    private fun verifyLinearSystem(task: Task.LinearSystem, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.SystemSolution) {
            return VerificationResult("exact_system_substitution", false, "Expected system solution.")
        }
        val env = mapOf(value.var1 to value.val1, value.var2 to value.val2)
        val l1 = evalIndependent(task.eq1Left, env)
        val r1 = evalIndependent(task.eq1Right, env)
        val l2 = evalIndependent(task.eq2Left, env)
        val r2 = evalIndependent(task.eq2Right, env)
        val ok = (l1 == r1) && (l2 == r2)
        return VerificationResult(
            method = "exact_system_substitution",
            passed = ok,
            detail = if (ok) "Both equations satisfied: ($l1=$r1, $l2=$r2)"
            else "Substitution failed: eq1($l1 vs $r1), eq2($l2 vs $r2)",
        )
    }

    private fun verifyPolynomial(task: Task.PolynomialTask, value: SolvedValue): VerificationResult {
        val c = task.coeffsDesc
        return when (value) {
            is SolvedValue.FactoredPolynomial -> {
                // Expand leadingScale * Π (a*v + b) and compare every coefficient against original.
                var expandedAsc = listOf(value.leadingScale)
                for (f in value.factors) {
                    expandedAsc = mulPolyAsc(expandedAsc, listOf(f.b, f.a))
                }
                val expandedDesc = expandedAsc.dropLastWhile { it.isZero }.ifEmpty { listOf(Rational.ZERO) }.reversed()
                val ok = expandedDesc == c
                VerificationResult(
                    method = "expand_and_compare",
                    passed = ok,
                    detail = if (ok) "Expanded factors match original coefficients."
                    else "Mismatch: expected=$c, expanded=$expandedDesc",
                )
            }
            is SolvedValue.LinearSolution -> {
                val at = evalPolyHorner(c, value.value)
                val ok = at.isZero
                VerificationResult(
                    method = "polynomial_substitution",
                    passed = ok,
                    detail = if (ok) "P(${value.value}) = 0" else "P(${value.value}) = $at != 0",
                )
            }
            is SolvedValue.QuadraticRoots -> {
                val a = c[0]; val b = c[1]; val d = c[2]
                if (value.root1.isPureRational && value.root2.isPureRational) {
                    val r1 = value.root1.toPureRational()
                    val r2 = value.root2.toPureRational()
                    val p1 = evalPolyHorner(c, r1)
                    val p2 = evalPolyHorner(c, r2)
                    val ok = p1.isZero && p2.isZero
                    VerificationResult(
                        method = "polynomial_substitution",
                        passed = ok,
                        detail = if (ok) "P($r1)=0 and P($r2)=0" else "Mismatch: P($r1)=$p1, P($r2)=$p2",
                    )
                } else {
                    // Exact symbolic Vieta check on conjugate surds: r1 + r2 == -b/a and r1 * r2 == c/a.
                    val sum = value.root1 + value.root2
                    val prod = value.root1.timesConjugate(value.root2)
                    val expectedSum = -b / a
                    val expectedProd = d / a
                    val ok = sum.isPureRational && sum.toPureRational() == expectedSum && prod == expectedProd
                    VerificationResult(
                        method = "vieta_sum_product",
                        passed = ok,
                        detail = if (ok) "Sum=$expectedSum and Product=$expectedProd match Vieta's formulas."
                        else "Vieta mismatch: sum=$sum (exp $expectedSum), prod=$prod (exp $expectedProd)",
                    )
                }
            }
            is SolvedValue.CubicRoots -> {
                if (value.roots.isEmpty()) {
                    return VerificationResult("cubic_verification", false, "No roots returned.")
                }
                val r0 = value.roots.first()
                if (!r0.isPureRational) {
                    return VerificationResult("cubic_verification", false, "First cubic root must be rational.")
                }
                val p0 = evalPolyHorner(c, r0.toPureRational())
                if (!p0.isZero) {
                    return VerificationResult("cubic_verification", false, "P(${r0.formatExact()}) = $p0 != 0")
                }
                // Check remaining roots by substitution (if rational) or Vieta against deflated quadratic.
                if (value.roots.size == 1) {
                    return VerificationResult("polynomial_substitution", true, "Verified rational root P(${r0.formatExact()})=0.")
                }
                val r = r0.toPureRational()
                val q0 = c[0]
                val q1 = c[1] + q0 * r
                val q2 = c[2] + q1 * r
                val r1 = value.roots[1]
                val r2 = value.roots[2]
                val ok = if (r1.isPureRational && r2.isPureRational) {
                    evalPolyHorner(c, r1.toPureRational()).isZero && evalPolyHorner(c, r2.toPureRational()).isZero
                } else {
                    val sum = r1 + r2
                    val prod = r1.timesConjugate(r2)
                    sum.isPureRational && sum.toPureRational() == (-q1 / q0) && prod == (q2 / q0)
                }
                VerificationResult(
                    method = "cubic_substitution_and_vieta",
                    passed = ok,
                    detail = if (ok) "All cubic roots verified." else "Cubic root verification failed.",
                )
            }
            is SolvedValue.NoRealRoots -> {
                val a = c[0]; val b = c[1]; val d = c[2]
                val recomputedDisc = b * b - Rational.of(4) * a * d
                val ok = recomputedDisc == value.discriminant && recomputedDisc.signum < 0
                VerificationResult(
                    method = "discriminant_recompute",
                    passed = ok,
                    detail = if (ok) "Confirmed Δ = $recomputedDisc < 0" else "Discriminant mismatch: $recomputedDisc",
                )
            }
            else -> VerificationResult("polynomial_check", false, "Unexpected value type for polynomial task.")
        }
    }

    // ---- Independent Shunting-Yard RPN Evaluator for Arithmetic ----

    private sealed interface RpnTok {
        data class Num(val v: Rational) : RpnTok
        data class BinOp(val op: Char) : RpnTok
        data object Neg : RpnTok
        data object Sqrt : RpnTok
    }

    private fun toRpn(tokens: List<MathToken>): List<RpnTok> {
        val output = mutableListOf<RpnTok>()
        val ops = ArrayDeque<String>()

        var expectUnary = true
        for (tok in tokens) {
            when (tok) {
                is MathToken.Number -> {
                    output += RpnTok.Num(tok.value)
                    expectUnary = false
                }
                is MathToken.Ident -> {
                    if (tok.name == "sqrt") {
                        ops.addLast("sqrt")
                        expectUnary = true
                    } else {
                        error("Unexpected identifier in arithmetic RPN: ${tok.name}")
                    }
                }
                MathToken.LParen -> {
                    ops.addLast("(")
                    expectUnary = true
                }
                MathToken.RParen -> {
                    while (ops.isNotEmpty() && ops.last() != "(") {
                        output += popOp(ops.removeLast())
                    }
                    if (ops.isEmpty()) error("Mismatched parentheses")
                    ops.removeLast()
                    if (ops.isNotEmpty() && ops.last() == "sqrt") {
                        output += popOp(ops.removeLast())
                    }
                    expectUnary = false
                }
                is MathToken.Op -> {
                    if (expectUnary && tok.symbol == '-') {
                        ops.addLast("u-")
                    } else if (expectUnary && tok.symbol == '+') {
                        // Unary plus is a no-op.
                    } else {
                        val opStr = tok.symbol.toString()
                        while (ops.isNotEmpty() && ops.last() != "(" && shouldPop(ops.last(), opStr)) {
                            output += popOp(ops.removeLast())
                        }
                        ops.addLast(opStr)
                    }
                    expectUnary = true
                }
                else -> error("Unsupported token in arithmetic RPN: $tok")
            }
        }
        while (ops.isNotEmpty()) {
            val top = ops.removeLast()
            if (top == "(") error("Mismatched parentheses")
            output += popOp(top)
        }
        return output
    }

    private fun precedence(op: String): Int = when (op) {
        "+", "-" -> 1
        "*", "/" -> 2
        "u-" -> 3
        "^" -> 4
        "sqrt" -> 5
        else -> 0
    }

    private fun isRightAssoc(op: String): Boolean = op == "^" || op == "u-" || op == "sqrt"

    private fun shouldPop(stackTop: String, incoming: String): Boolean {
        val topP = precedence(stackTop)
        val inP = precedence(incoming)
        return if (isRightAssoc(incoming)) topP > inP else topP >= inP
    }

    private fun popOp(op: String): RpnTok = when (op) {
        "u-" -> RpnTok.Neg
        "sqrt" -> RpnTok.Sqrt
        else -> RpnTok.BinOp(op[0])
    }

    private fun evalRpn(rpn: List<RpnTok>): Rational {
        val stack = ArrayDeque<Rational>()
        for (tok in rpn) {
            when (tok) {
                is RpnTok.Num -> stack.addLast(tok.v)
                RpnTok.Neg -> stack.addLast(-stack.removeLast())
                RpnTok.Sqrt -> {
                    val x = stack.removeLast()
                    stack.addLast(x.exactSqrtOrNull() ?: error("Non-exact sqrt"))
                }
                is RpnTok.BinOp -> {
                    val r = stack.removeLast()
                    val l = stack.removeLast()
                    val res = when (tok.op) {
                        '+' -> l + r
                        '-' -> l - r
                        '*' -> l * r
                        '/' -> l / r
                        '^' -> {
                            if (r.isInteger) l.pow(r.num.toInt(), limits.maxExponent, limits.maxDigits)
                            else if (r == Rational.of(1, 2)) l.exactSqrtOrNull() ?: error("Non-exact power")
                            else error("Unsupported exponent")
                        }
                        else -> error("Unknown op ${tok.op}")
                    }
                    stack.addLast(res)
                }
            }
        }
        check(stack.size == 1) { "Invalid RPN stack state" }
        return stack.last()
    }

    private fun evalIndependent(expr: Expr, env: Map<Char, Rational>): Rational = when (expr) {
        is Expr.Num -> expr.value
        is Expr.Var -> env[expr.name] ?: error("Missing var ${expr.name}")
        is Expr.UnaryMinus -> -evalIndependent(expr.operand, env)
        is Expr.Add -> evalIndependent(expr.left, env) + evalIndependent(expr.right, env)
        is Expr.Sub -> evalIndependent(expr.left, env) - evalIndependent(expr.right, env)
        is Expr.Mul -> evalIndependent(expr.left, env) * evalIndependent(expr.right, env)
        is Expr.Div -> evalIndependent(expr.left, env) / evalIndependent(expr.right, env)
        is Expr.Pow -> {
            val b = evalIndependent(expr.base, env)
            val e = evalIndependent(expr.exponent, env)
            b.pow(e.num.toInt(), limits.maxExponent, limits.maxDigits)
        }
        is Expr.Sqrt -> evalIndependent(expr.operand, env).exactSqrtOrNull() ?: error("Non-exact sqrt")
    }

    private fun evalPolyHorner(coeffsDesc: List<Rational>, x: Rational): Rational {
        var acc = Rational.ZERO
        for (coeff in coeffsDesc) {
            acc = acc * x + coeff
        }
        return acc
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
}
