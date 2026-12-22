package com.education.offlineslm.math

import java.math.BigInteger

/**
 * Optional fault injector used ONLY by negative unit tests to verify that
 * [MathVerifier] catches solver bugs and forces [UnsupportedReason.VERIFICATION_FAILED].
 */
fun interface SolverFaultInjector {
    fun maybeCorrupt(task: Task, value: SolvedValue): SolvedValue
}

/**
 * Step 3 of Page 2: Exact solver backed strictly by [BigInteger] rationals and [ExactSurd].
 * Zero floating-point arithmetic is used in solving.
 */
class MathSolver(
    private val limits: MathLimits = MathLimits(),
    private val faultInjector: SolverFaultInjector? = null,
) {
    fun solve(task: Task): Pair<SolvedValue, List<MathStep>> {
        val steps = StepRecorder(limits.maxSteps, System.nanoTime() + limits.timeoutMs * 1_000_000L)
        val rawValue = when (task) {
            is Task.Arithmetic -> {
                val r = evalExpr(task.expr, emptyMap(), steps)
                SolvedValue.ExactRational(r)
            }
            is Task.Percentage -> solvePercentage(task, steps)
            is Task.LinearEquation -> solveLinearEquation(task, steps)
            is Task.LinearSystem -> solveLinearSystem(task, steps)
            is Task.PolynomialTask -> solvePolynomial(task, steps)
            else -> DomainMathSolver.solve(task, limits, { d, e -> steps.add(d, e) }, steps.deadlineNanos)
        }
        val finalValue = faultInjector?.maybeCorrupt(task, rawValue) ?: rawValue
        return finalValue to steps.toList()
    }

    private fun solvePercentage(task: Task.Percentage, steps: StepRecorder): SolvedValue {
        val hundred = Rational.of(100)
        return when (task.kind) {
            PercentageKind.STANDALONE -> {
                val frac = task.percent / hundred
                steps.add("Convert percentage to a fraction: ${task.percent}% = $frac")
                SolvedValue.ExactRational(frac.checkDigits(limits.maxDigits))
            }
            PercentageKind.OF -> {
                val frac = task.percent / hundred
                val base = task.base!!
                val r = frac * base
                steps.add("Convert percentage to a fraction: ${task.percent}% = $frac")
                steps.add("Multiply by base: $frac × $base = $r")
                SolvedValue.ExactRational(r.checkDigits(limits.maxDigits))
            }
            PercentageKind.INCREASE_BY -> {
                val frac = task.percent / hundred
                val base = task.base!!
                val delta = frac * base
                val r = base + delta
                steps.add("Convert percentage to a fraction: ${task.percent}% = $frac")
                steps.add("Compute increase: $frac × $base = $delta")
                steps.add("Add to base: $base + $delta = $r")
                SolvedValue.ExactRational(r.checkDigits(limits.maxDigits))
            }
            PercentageKind.DECREASE_BY -> {
                val frac = task.percent / hundred
                val base = task.base!!
                val delta = frac * base
                val r = base - delta
                steps.add("Convert percentage to a fraction: ${task.percent}% = $frac")
                steps.add("Compute decrease: $frac × $base = $delta")
                steps.add("Subtract from base: $base - $delta = $r")
                SolvedValue.ExactRational(r.checkDigits(limits.maxDigits))
            }
            PercentageKind.WHAT_PERCENT -> {
                val part = task.percent
                val whole = task.base!!
                if (whole.isZero) throw MathDomainException("Whole cannot be zero.")
                val r = (part / whole) * hundred
                steps.add("Compute ($part / $whole) × 100%", "$r%")
                SolvedValue.ExactRational(r.checkDigits(limits.maxDigits), suffix = "%")
            }
            PercentageKind.PERCENT_CHANGE -> {
                val newVal = task.percent
                val oldVal = task.base!!
                if (oldVal.isZero) throw MathDomainException("Original value cannot be zero.")
                val diff = newVal - oldVal
                val r = (diff / oldVal.abs()) * hundred
                steps.add("Change = $newVal - $oldVal = $diff")
                steps.add("($diff / |${oldVal}|) × 100%", "$r%")
                SolvedValue.ExactRational(r.checkDigits(limits.maxDigits), suffix = "%")
            }
        }
    }

    private fun solveLinearEquation(task: Task.LinearEquation, steps: StepRecorder): SolvedValue {
        val v = task.variable
        val diff = Expr.Sub(task.left, task.right)
        val polyDesc = MathParser.extractPolynomial(diff, v, limits)
        if (polyDesc.size != 2 || polyDesc[0].isZero) {
            throw MathDomainException("Equation is not a unique linear equation in $v.")
        }
        val a = polyDesc[0]
        val b = polyDesc[1]
        steps.add("Move all terms to one side: ${formatCoeffTerm(a, v)} + ($b) = 0")
        val rhs = -b
        steps.add("Isolate the variable term: ${formatCoeffTerm(a, v)} = $rhs")
        val x = (rhs / a).checkDigits(limits.maxDigits)
        steps.add("Divide both sides by $a: $v = $x")
        return SolvedValue.LinearSolution(v, x)
    }

    private fun solveLinearSystem(task: Task.LinearSystem, steps: StepRecorder): SolvedValue {
        val v1 = task.var1
        val v2 = task.var2
        val (l1a, l1b, l1c) = MathParser.extractLinearTwoVar(task.eq1Left, v1, v2)
        val (r1a, r1b, r1c) = MathParser.extractLinearTwoVar(task.eq1Right, v1, v2)
        val a1 = l1a - r1a
        val b1 = l1b - r1b
        val c1 = r1c - l1c

        val (l2a, l2b, l2c) = MathParser.extractLinearTwoVar(task.eq2Left, v1, v2)
        val (r2a, r2b, r2c) = MathParser.extractLinearTwoVar(task.eq2Right, v1, v2)
        val a2 = l2a - r2a
        val b2 = l2b - r2b
        val c2 = r2c - l2c

        steps.add("Standard form: ($a1)$v1 + ($b1)$v2 = $c1 and ($a2)$v1 + ($b2)$v2 = $c2")
        val det = a1 * b2 - a2 * b1
        steps.add("Compute determinant D = ($a1)($b2) - ($a2)($b1) = $det")
        if (det.isZero) {
            throw MathSyntaxException(
                UnsupportedReason.NO_UNIQUE_SOLUTION,
                "No unique solution: determinant is zero (parallel or identical lines).",
            )
        }
        val xVal = ((c1 * b2 - c2 * b1) / det).checkDigits(limits.maxDigits)
        val yVal = ((a1 * c2 - a2 * c1) / det).checkDigits(limits.maxDigits)
        steps.add("By Cramer's rule: $v1 = (($c1)($b2) - ($c2)($b1)) / $det = $xVal")
        steps.add("By Cramer's rule: $v2 = (($a1)($c2) - ($a2)($c1)) / $det = $yVal")
        return SolvedValue.SystemSolution(v1, xVal, v2, yVal)
    }

    private fun solvePolynomial(task: Task.PolynomialTask, steps: StepRecorder): SolvedValue {
        val v = task.variable
        val c = task.coeffsDesc
        return when (c.size) {
            2 -> {
                // Linear polynomial a*x + b
                val a = c[0]
                val b = c[1]
                when (task.operation) {
                    PolyOperation.FACTORISE -> {
                        val (lead, factor) = makePrimitiveFactor(a, b, v)
                        steps.add("Factor out constant: ${formatFactored(lead, listOf(factor))}")
                        SolvedValue.FactoredPolynomial(v, lead, listOf(factor), c)
                    }
                    PolyOperation.ZEROES, PolyOperation.ROOTS -> {
                        val r = (-b / a).checkDigits(limits.maxDigits)
                        steps.add("Set ${formatCoeffTerm(a, v)} + ($b) = 0 → $v = $r")
                        SolvedValue.LinearSolution(v, r)
                    }
                }
            }
            3 -> solveQuadratic(c[0], c[1], c[2], v, task.operation, steps)
            4 -> solveCubic(c[0], c[1], c[2], c[3], v, task.operation, steps)
            else -> throw MathSyntaxException(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Polynomial degree ${c.size - 1} is not supported yet.",
            )
        }
    }

    private fun solveQuadratic(
        a: Rational,
        b: Rational,
        c: Rational,
        v: Char,
        op: PolyOperation,
        steps: StepRecorder,
    ): SolvedValue {
        steps.add("Identify quadratic coefficients: a = $a, b = $b, c = $c")
        val disc = (b * b - Rational.of(4) * a * c).checkDigits(limits.maxDigits)
        steps.add("Compute discriminant Δ = b² - 4ac = ($b)² - 4($a)($c) = $disc")

        if (disc.signum < 0) {
            steps.add("Since Δ < 0, there are no real roots.")
            return SolvedValue.NoRealRoots(v, disc)
        }

        val twoA = Rational.TWO * a
        // Simplify √disc exactly: disc = num / den -> √(num*den) / den
        val exactSqrt = disc.exactSqrtOrNull()
        if (exactSqrt != null) {
            val r1 = ((-b - exactSqrt) / twoA).checkDigits(limits.maxDigits)
            val r2 = ((-b + exactSqrt) / twoA).checkDigits(limits.maxDigits)
            val ordered = if (r1 <= r2) r1 to r2 else r2 to r1
            steps.add("Discriminant is a perfect square: √$disc = $exactSqrt")
            steps.add("Roots: $v = (-($b) ± $exactSqrt) / ($twoA) → ${ordered.first}, ${ordered.second}")

            return if (op == PolyOperation.FACTORISE) {
                val f1 = makeLinearFactorForRoot(ordered.first, v)
                val f2 = makeLinearFactorForRoot(ordered.second, v)
                val lead = a / (f1.a * f2.a)
                steps.add("Write factored form: ${formatFactored(lead, listOf(f1, f2))}")
                SolvedValue.FactoredPolynomial(v, lead, listOf(f1, f2), listOf(a, b, c))
            } else {
                SolvedValue.QuadraticRoots(
                    variable = v,
                    discriminant = disc,
                    root1 = ExactSurd.pure(ordered.first),
                    root2 = ExactSurd.pure(ordered.second),
                )
            }
        }

        // Irrational real roots as simplified surds.
        if (op == PolyOperation.FACTORISE) {
            throw MathSyntaxException(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "This quadratic does not factor into rational linear factors (Δ = $disc).",
            )
        }
        val combined = disc.num.multiply(disc.den).checkSafeSqrtSize()
        val (k, d) = Rational.simplifySqrt(combined, deadlineNanos = steps.deadlineNanos)
        val sqrtCoeff = Rational.of(k, disc.den)
        val ratPart = -b / twoA
        val surdPart = sqrtCoeff / twoA
        val r1 = ExactSurd(ratPart, -surdPart.abs(), d)
        val r2 = ExactSurd(ratPart, surdPart.abs(), d)
        steps.add("Simplify √Δ = √$disc = ${sqrtCoeff.toPlainString()}√$d")
        steps.add("Roots: $v = ${r1.formatExact()} and $v = ${r2.formatExact()}")
        return SolvedValue.QuadraticRoots(v, disc, r1, r2)
    }

    private fun solveCubic(
        a: Rational,
        b: Rational,
        c: Rational,
        d: Rational,
        v: Char,
        op: PolyOperation,
        steps: StepRecorder,
    ): SolvedValue {
        // Clear denominators to integer coefficients for Rational Root Theorem.
        val commonDen = lcm(lcm(a.den, b.den), lcm(c.den, d.den))
        val ai = a.num.multiply(commonDen.divide(a.den))
        val bi = b.num.multiply(commonDen.divide(b.den))
        val ci = c.num.multiply(commonDen.divide(c.den))
        val di = d.num.multiply(commonDen.divide(d.den))

        val rationalRoot = if (di == BigInteger.ZERO) {
            Rational.ZERO
        } else {
            findRationalRoot(ai, bi, ci, di, steps)
        } ?: throw MathSyntaxException(
            UnsupportedReason.UNSUPPORTED_TYPE,
            "No rational root found for this cubic polynomial.",
        )

        steps.add("Found rational root by Rational Root Theorem: $v = $rationalRoot")

        // Synthetic division by (v - rationalRoot):
        val q0 = a
        val q1 = b + q0 * rationalRoot
        val q2 = c + q1 * rationalRoot
        val rem = d + q2 * rationalRoot
        if (!rem.isZero) {
            throw MathSyntaxException(UnsupportedReason.VERIFICATION_FAILED, "Synthetic division remainder was non-zero.")
        }
        steps.add("Divide by ($v - ($rationalRoot)) → quotient: ($q0)$v² + ($q1)$v + ($q2)")

        return if (op == PolyOperation.FACTORISE) {
            val f0 = makeLinearFactorForRoot(rationalRoot, v)
            val quadSolved = solveQuadratic(q0, q1, q2, v, PolyOperation.FACTORISE, steps)
            if (quadSolved is SolvedValue.FactoredPolynomial) {
                val allFactors = listOf(f0) + quadSolved.factors
                val lead = a / allFactors.fold(Rational.ONE) { acc, f -> acc * f.a }
                steps.add("Factored form: ${formatFactored(lead, allFactors)}")
                SolvedValue.FactoredPolynomial(v, lead, allFactors, listOf(a, b, c, d))
            } else {
                throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Cubic cannot be fully factored over rationals.")
            }
        } else {
            val quadSolved = solveQuadratic(q0, q1, q2, v, PolyOperation.ROOTS, steps)
            when (quadSolved) {
                is SolvedValue.QuadraticRoots -> SolvedValue.CubicRoots(
                    variable = v,
                    roots = listOf(ExactSurd.pure(rationalRoot), quadSolved.root1, quadSolved.root2),
                )
                is SolvedValue.NoRealRoots -> SolvedValue.CubicRoots(
                    variable = v,
                    roots = listOf(ExactSurd.pure(rationalRoot)),
                )
                else -> throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unexpected quadratic result.")
            }
        }
    }

    private fun findRationalRoot(
        a: BigInteger,
        b: BigInteger,
        c: BigInteger,
        d: BigInteger,
        steps: StepRecorder,
    ): Rational? {
        val pDivs = Rational.divisorsOf(d, deadlineNanos = steps.deadlineNanos)
        val qDivs = Rational.divisorsOf(a, deadlineNanos = steps.deadlineNanos)
        val seen = HashSet<Rational>()
        for (p in pDivs) {
            for (q in qDivs) {
                steps.tick()
                for (cand in listOf(Rational.of(p, q), Rational.of(p.negate(), q))) {
                    if (!seen.add(cand)) continue
                    val valAt = Rational.of(a) * cand.pow(3, limits.maxExponent, limits.maxDigits) +
                        Rational.of(b) * cand.pow(2, limits.maxExponent, limits.maxDigits) +
                        Rational.of(c) * cand +
                        Rational.of(d)
                    if (valAt.isZero) return cand
                }
            }
        }
        return null
    }

    private fun evalExpr(expr: Expr, env: Map<Char, Rational>, steps: StepRecorder): Rational {
        steps.tick()
        return when (expr) {
            is Expr.Num -> expr.value.checkDigits(limits.maxDigits)
            is Expr.Var -> env[expr.name] ?: throw MathSyntaxException(
                UnsupportedReason.UNPARSABLE,
                "Unbound variable '${expr.name}'.",
            )
            is Expr.UnaryMinus -> {
                val v = evalExpr(expr.operand, env, steps)
                val r = -v
                steps.add("Apply unary minus: -($v) = $r")
                r
            }
            is Expr.Add -> {
                val l = evalExpr(expr.left, env, steps)
                val r = evalExpr(expr.right, env, steps)
                val res = (l + r).checkDigits(limits.maxDigits)
                steps.add("Add: $l + $r = $res")
                res
            }
            is Expr.Sub -> {
                val l = evalExpr(expr.left, env, steps)
                val r = evalExpr(expr.right, env, steps)
                val res = (l - r).checkDigits(limits.maxDigits)
                steps.add("Subtract: $l - $r = $res")
                res
            }
            is Expr.Mul -> {
                val l = evalExpr(expr.left, env, steps)
                val r = evalExpr(expr.right, env, steps)
                val res = (l * r).checkDigits(limits.maxDigits)
                steps.add("Multiply: $l × $r = $res")
                res
            }
            is Expr.Div -> {
                val l = evalExpr(expr.left, env, steps)
                val r = evalExpr(expr.right, env, steps)
                val res = (l / r).checkDigits(limits.maxDigits)
                steps.add("Divide: $l ÷ $r = $res")
                res
            }
            is Expr.Pow -> {
                val b = evalExpr(expr.base, env, steps)
                val e = evalExpr(expr.exponent, env, steps)
                val res = evalPowerExact(b, e, steps)
                steps.add("Power: ($b)^($e) = $res")
                res
            }
            is Expr.Sqrt -> {
                val v = evalExpr(expr.operand, env, steps)
                if (v.signum < 0) throw MathDomainException("Square root of a negative number is not real.")
                val exact = v.exactSqrtOrNull() ?: throw MathSyntaxException(
                    UnsupportedReason.UNSUPPORTED_TYPE,
                    "√($v) is irrational; exact arithmetic square roots are supported for perfect squares.",
                )
                steps.add("Square root: √($v) = $exact")
                exact
            }
        }
    }

    private fun evalPowerExact(base: Rational, exp: Rational, steps: StepRecorder): Rational {
        if (exp.isInteger) {
            val e = try {
                exp.num.intValueExact()
            } catch (_: ArithmeticException) {
                throw MathLimitException("Exponent $exp exceeds the limit (${limits.maxExponent}).")
            }
            return base.pow(e, limits.maxExponent, limits.maxDigits)
        }
        // Support exact square root via exponent 1/2 (or -1/2) when base is a perfect square.
        if (exp == Rational.of(1, 2)) {
            return base.exactSqrtOrNull() ?: throw MathSyntaxException(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "($base)^(1/2) is irrational and not supported as a rational result.",
            )
        }
        throw MathSyntaxException(
            UnsupportedReason.UNSUPPORTED_TYPE,
            "Fractional exponent ($exp) is not supported yet.",
        )
    }

    private fun makeLinearFactorForRoot(root: Rational, variable: Char): LinearFactor =
        LinearFactor(variable, Rational.of(root.den), Rational.of(root.num.negate()))

    private fun makePrimitiveFactor(a: Rational, b: Rational, variable: Char): Pair<Rational, LinearFactor> {
        val d = lcm(a.den, b.den)
        val ai = a.num.multiply(d.divide(a.den))
        val bi = b.num.multiply(d.divide(b.den))
        val g = ai.abs().gcd(bi.abs()).let { if (it == BigInteger.ZERO) BigInteger.ONE else it }
        val sign = if (ai.signum() < 0) BigInteger.ONE.negate() else BigInteger.ONE
        val fa = Rational.of(ai.divide(g).multiply(sign))
        val fb = Rational.of(bi.divide(g).multiply(sign))
        val lead = Rational.of(g.multiply(sign), d)
        return lead to LinearFactor(variable, fa, fb)
    }

    private fun BigInteger.checkSafeSqrtSize(): BigInteger {
        if (abs().toString().length > limits.maxDigits) {
            throw MathLimitException("Discriminant exceeds the ${limits.maxDigits}-digit limit.")
        }
        return this
    }

    private fun lcm(a: BigInteger, b: BigInteger): BigInteger {
        if (a == BigInteger.ZERO || b == BigInteger.ZERO) return BigInteger.ONE
        return a.abs().multiply(b.abs()).divide(a.abs().gcd(b.abs()))
    }

    private fun formatCoeffTerm(coeff: Rational, v: Char): String = when {
        coeff.isOne -> "$v"
        coeff == Rational.MINUS_ONE -> "-$v"
        else -> "${coeff.toPlainString()}$v"
    }

    companion object {
        fun formatFactored(leadingScale: Rational, factors: List<LinearFactor>): String {
            val fStr = factors.joinToString("") { it.format() }
            return when {
                leadingScale.isOne -> fStr
                leadingScale == Rational.MINUS_ONE -> "-$fStr"
                else -> "${leadingScale.toPlainString()}$fStr"
            }
        }
    }

    private class StepRecorder(
        private val maxSteps: Int,
        val deadlineNanos: Long,
    ) {
        private val steps = mutableListOf<MathStep>()
        private var ticks = 0

        fun add(description: String, expression: String? = null) {
            tick()
            if (steps.size < maxSteps) {
                steps += MathStep(description, expression)
            }
        }

        fun tick() {
            ticks++
            if (System.nanoTime() > deadlineNanos) {
                throw MathTimeoutException("Math solver exceeded time limit.")
            }
            if (ticks > maxSteps * 50) {
                throw MathLimitException("Calculation exceeded step limit.")
            }
        }

        fun toList(): List<MathStep> = steps.toList()
    }
}
