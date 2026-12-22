package com.education.offlineslm.math

import java.math.BigDecimal
import java.math.BigInteger
import kotlin.math.abs

/**
 * Exact (Tier A) and approximate (Tier B) solvers for Phase 2b domain tasks.
 * Zero Android imports, zero calls to legacy ParserCalculator.
 */
object DomainMathSolver {
    fun solve(
        task: Task,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): SolvedValue = when (task) {
        is Task.PowerRoot -> solvePowerRoot(task, limits, addStep)
        is Task.PrimeFactorize -> solvePrimeFactorize(task, limits, addStep, deadlineNanos)
        is Task.PrimeCheck -> solvePrimeCheck(task, limits, addStep, deadlineNanos)
        is Task.GcdHcf -> solveGcdHcf(task, limits, addStep, deadlineNanos)
        is Task.Lcm -> solveLcm(task, limits, addStep, deadlineNanos)
        is Task.GcdAndLcm -> solveGcdAndLcm(task, limits, addStep, deadlineNanos)
        is Task.LcmFromGcd -> solveLcmFromGcd(task, limits, addStep)
        is Task.EuclideanDivision -> solveEuclideanDivision(task, addStep)
        is Task.DivisibilityCheck -> solveDivisibilityCheck(task, addStep)
        is Task.PolynomialEval -> solvePolynomialEval(task, limits, addStep)
        is Task.PolynomialBinary -> solvePolynomialBinary(task, limits, addStep)
        is Task.PolynomialSimplify -> solvePolynomialSimplify(task, addStep)
        is Task.PolynomialVieta -> solvePolynomialVieta(task, limits, addStep)
        is Task.PolynomialConstructFromRoots -> solvePolynomialFromRoots(task, limits, addStep)
        is Task.PolynomialConstructFromSumProduct -> solvePolynomialFromSumProduct(task, addStep)
        is Task.ArithmeticProgression -> solveAp(task, limits, addStep)
        is Task.MultiplicationTable -> solveMultiplicationTable(task, limits, addStep)
        is Task.SimpleInterest -> solveSimpleInterest(task, limits, addStep)
        is Task.CompoundGrowth -> solveCompoundGrowth(task, limits, addStep)
        is Task.Geometry -> solveGeometry(task, limits, addStep)
        is Task.UnitConversion -> solveUnitConversion(task, limits, addStep)
        else -> throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unsupported task: ${task.taskType}")
    }

    private fun solvePowerRoot(
        task: Task.PowerRoot,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        return when (task.mode) {
            PowerRootMode.POWER -> {
                val base = task.value
                val exp = task.param
                if (exp.isInteger) {
                    val e = try {
                        exp.num.intValueExact()
                    } catch (_: ArithmeticException) {
                        throw MathLimitException("Exponent $exp exceeds the limit (${limits.maxExponent}).")
                    }
                    if (abs(e) > limits.maxExponent) {
                        throw MathLimitException("Exponent $e exceeds the limit (${limits.maxExponent}).")
                    }
                    val res = base.pow(e, limits.maxExponent, limits.maxDigits)
                    addStep("Compute exact power: ($base)^($e) = $res", null)
                    SolvedValue.ExactRational(res)
                } else {
                    if (base.signum < 0) {
                        throw MathDomainException("A negative number cannot be raised to a fractional power.")
                    }
                    val bDouble = DomainMathHelpers.rationalToBigDecimal(base).toDouble()
                    val eDouble = DomainMathHelpers.rationalToBigDecimal(exp).toDouble()
                    val resDouble = Math.pow(bDouble, eDouble)
                    if (!resDouble.isFinite()) {
                        throw MathLimitException("Result is too large to represent safely.")
                    }
                    val res = BigDecimal.valueOf(resDouble)
                    addStep("Compute fractional power: ($base)^($exp) ≈ ${DomainMathHelpers.formatDecimal(res, limits.decimalPlaces)}", null)
                    SolvedValue.ApproxDecimal(res, isExact = false)
                }
            }
            PowerRootMode.SQRT, PowerRootMode.CBRT, PowerRootMode.NTH_ROOT -> {
                val n = when (task.mode) {
                    PowerRootMode.SQRT -> 2
                    PowerRootMode.CBRT -> 3
                    PowerRootMode.NTH_ROOT -> {
                        if (!task.param.isInteger) throw MathDomainException("Root index n must be a positive integer.")
                        try {
                            task.param.num.intValueExact()
                        } catch (_: ArithmeticException) {
                            throw MathLimitException("Root index exceeds safe limit.")
                        }
                    }
                    else -> 2
                }
                if (n <= 0) throw MathDomainException("Root index n must be a positive integer.")
                if (n > limits.maxExponent) throw MathLimitException("Root index $n exceeds limit (${limits.maxExponent}).")
                if (n % 2 == 0 && task.value.signum < 0) {
                    throw MathDomainException("Even root of a negative number is not a real number.")
                }
                val exact = DomainMathHelpers.exactRationalNthRootOrNull(task.value, n)
                if (exact != null) {
                    addStep("Find exact $n-th root of ${task.value}", "$exact (since ($exact)^$n = ${task.value})")
                    SolvedValue.ExactRational(exact)
                } else {
                    val bd = DomainMathHelpers.rationalToBigDecimal(task.value)
                    val root = DomainMathHelpers.bigDecimalNthRoot(bd, n, DomainMathHelpers.MC_HIGH)
                    val surd = if (n == 2 && task.value.signum > 0) {
                        val combined = task.value.num.multiply(task.value.den)
                        val (k, d) = Rational.simplifySqrt(combined)
                        if (d > BigInteger.ONE) {
                            ExactSurd(Rational.ZERO, Rational.of(k, task.value.den), d)
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                    val approxStr = DomainMathHelpers.formatDecimal(root, limits.decimalPlaces)
                    val stepResult = if (surd != null) {
                        "${surd.formatExact()} ≈ $approxStr"
                    } else {
                        "≈ $approxStr"
                    }
                    addStep(
                        if (surd != null) "Simplify surd and compute decimal $n-th root" else "No exact rational $n-th root; compute via Newton's method",
                        stepResult,
                    )
                    SolvedValue.ApproxDecimal(root, isExact = false, exactSurd = surd)
                }
            }
        }
    }

    private fun solvePrimeFactorize(
        task: Task.PrimeFactorize,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): SolvedValue {
        val n = task.n
        checkDigits(n, limits.maxDigits)
        if (n < BigInteger.valueOf(2)) throw MathDomainException("Prime factorisation requires an integer ≥ 2.")
        val factors = DomainMathHelpers.factorize(n, limits.maxPrimeFactorTrial, deadlineNanos)
        var rem = n
        for ((p, e) in factors) {
            repeat(e) {
                val next = rem.divide(p)
                addStep("Divide $rem by prime factor $p", "$rem ÷ $p = $next")
                rem = next
            }
        }
        addStep("Write product of prime factors", "$n = ${DomainMathHelpers.formatFactorMap(factors)}")
        return SolvedValue.PrimeFactorization(n, factors)
    }

    private fun solvePrimeCheck(
        task: Task.PrimeCheck,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): SolvedValue {
        val n = task.n
        checkDigits(n, limits.maxDigits)
        if (n < BigInteger.valueOf(2)) {
            addStep("Integers less than 2 are not prime", "$n < 2 → not prime")
            return SolvedValue.BooleanFact(false, "$n is not a prime number.")
        }
        val d = DomainMathHelpers.smallestDivisor(n, limits.maxPrimeFactorTrial, deadlineNanos)
        return if (d == n) {
            addStep("No divisor found up to √$n", "$n is prime")
            SolvedValue.BooleanFact(true, "$n is a prime number.")
        } else {
            val q = n.divide(d)
            addStep("Found divisor $d: $n = $d × $q", "$n is composite (not prime)")
            SolvedValue.BooleanFact(false, "$n is not prime (divisible by $d).", witness = d)
        }
    }

    private fun solveGcdHcf(
        task: Task.GcdHcf,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): SolvedValue {
        if (task.numbers.size < 2) throw MathDomainException("At least 2 integers are required for HCF/GCD.")
        task.numbers.forEach { checkDigits(it, limits.maxDigits) }
        var cur = task.numbers[0].abs()
        for (i in 1 until task.numbers.size) {
            val next = task.numbers[i].abs()
            cur = gcdWithSteps(cur, next, addStep, deadlineNanos)
        }
        addStep("Final HCF/GCD", "HCF(${task.numbers.joinToString(", ")}) = $cur")
        return SolvedValue.BigIntValue(cur)
    }

    private fun solveLcm(
        task: Task.Lcm,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): SolvedValue {
        if (task.numbers.size < 2) throw MathDomainException("At least 2 integers are required for LCM.")
        task.numbers.forEach { checkDigits(it, limits.maxDigits) }
        var cur = task.numbers[0].abs()
        for (i in 1 until task.numbers.size) {
            val b = task.numbers[i].abs()
            if (cur == BigInteger.ZERO || b == BigInteger.ZERO) {
                cur = BigInteger.ZERO
                addStep("LCM with 0 is 0", "0")
            } else {
                val g = gcdWithSteps(cur, b, addStep, deadlineNanos)
                val next = cur.divide(g).multiply(b)
                checkDigits(next, limits.maxDigits)
                addStep("Apply LCM = (a × b) ÷ HCF", "LCM($cur, $b) = ($cur × $b) ÷ $g = $next")
                cur = next
            }
        }
        return SolvedValue.BigIntValue(cur)
    }

    private fun solveGcdAndLcm(
        task: Task.GcdAndLcm,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): SolvedValue {
        if (task.numbers.size < 2) throw MathDomainException("At least 2 integers are required for HCF and LCM.")
        task.numbers.forEach { checkDigits(it, limits.maxDigits) }
        var g = task.numbers[0].abs()
        for (i in 1 until task.numbers.size) {
            g = gcdWithSteps(g, task.numbers[i].abs(), addStep, deadlineNanos)
        }
        var l = task.numbers[0].abs()
        for (i in 1 until task.numbers.size) {
            val b = task.numbers[i].abs()
            l = if (l == BigInteger.ZERO || b == BigInteger.ZERO) {
                BigInteger.ZERO
            } else {
                val pairGcd = l.gcd(b)
                l.divide(pairGcd).multiply(b).also { checkDigits(it, limits.maxDigits) }
            }
        }
        addStep("HCF(${task.numbers.joinToString(", ")}) = $g", null)
        addStep("LCM(${task.numbers.joinToString(", ")}) = $l", null)
        if (task.numbers.size == 2) {
            val prod = task.numbers[0].abs().multiply(task.numbers[1].abs())
            addStep("Check: HCF × LCM = $g × $l = $prod = |a × b|", null)
        }
        return SolvedValue.GcdAndLcmValue(g, l)
    }

    private fun solveLcmFromGcd(
        task: Task.LcmFromGcd,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        checkDigits(task.a, limits.maxDigits)
        checkDigits(task.b, limits.maxDigits)
        val g = task.givenGcd.abs()
        if (g == BigInteger.ZERO) throw MathDomainException("HCF cannot be zero.")
        val actualGcd = task.a.abs().gcd(task.b.abs())
        if (g != actualGcd) {
            throw MathDomainException("Given HCF($g) does not match actual HCF(${task.a}, ${task.b}) = $actualGcd.")
        }
        val prod = task.a.abs().multiply(task.b.abs())
        val lcm = prod.divide(g)
        checkDigits(lcm, limits.maxDigits)
        addStep("Use HCF × LCM = |a × b|", "LCM = (${task.a.abs()} × ${task.b.abs()}) ÷ $g")
        addStep("Simplify", "$prod ÷ $g = $lcm")
        return SolvedValue.BigIntValue(lcm)
    }

    private fun solveEuclideanDivision(
        task: Task.EuclideanDivision,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        if (task.b == BigInteger.ZERO) throw MathDomainException("Division by zero is undefined.")
        val qr = task.a.divideAndRemainder(task.b)
        var q = qr[0]
        var r = qr[1]
        if (r.signum() < 0) {
            r = r.add(task.b.abs())
            q = if (task.b.signum() > 0) q.subtract(BigInteger.ONE) else q.add(BigInteger.ONE)
        }
        addStep("Apply Euclidean division a = b·q + r with 0 ≤ r < |b|", "${task.a} = (${task.b}) × ($q) + $r")
        return SolvedValue.DivisionResult(task.a, task.b, q, r)
    }

    private fun solveDivisibilityCheck(
        task: Task.DivisibilityCheck,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        if (task.b == BigInteger.ZERO) throw MathDomainException("Divisibility by zero is undefined.")
        val rem = task.a.remainder(task.b)
        val divisible = rem == BigInteger.ZERO
        return if (divisible) {
            val q = task.a.divide(task.b)
            addStep("Divide ${task.a} by ${task.b}", "${task.a} ÷ ${task.b} = $q (remainder 0)")
            SolvedValue.BooleanFact(true, "${task.a} is divisible by ${task.b}.", witness = q)
        } else {
            addStep("Compute remainder", "${task.a} mod ${task.b} = ${rem.abs()} ≠ 0")
            SolvedValue.BooleanFact(false, "${task.a} is not divisible by ${task.b} (remainder ${rem.abs()}).", witness = rem.abs())
        }
    }

    private fun solvePolynomialEval(
        task: Task.PolynomialEval,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        val c = DomainMathHelpers.trimPolyDesc(task.coeffsDesc)
        val polyStr = DomainMathHelpers.formatPolyDesc(c, task.variable)
        addStep("Evaluate P(${task.variable}) = $polyStr at ${task.variable} = ${task.x} (Horner's method)", null)
        var acc = c.first()
        addStep("Start with leading coefficient", "$acc")
        for (i in 1 until c.size) {
            val next = acc * task.x + c[i]
            checkDigits(next.num, limits.maxDigits)
            checkDigits(next.den, limits.maxDigits)
            addStep("($acc) × (${task.x}) + (${c[i]})", "$next")
            acc = next
        }
        return SolvedValue.ExactRational(acc)
    }

    private fun solvePolynomialBinary(
        task: Task.PolynomialBinary,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        val v = task.variable
        addStep("P($v) = ${DomainMathHelpers.formatPolyDesc(task.pCoeffsDesc, v)}", null)
        addStep("Q($v) = ${DomainMathHelpers.formatPolyDesc(task.qCoeffsDesc, v)}", null)
        return when (task.op) {
            PolyBinaryOp.ADD -> {
                val res = DomainMathHelpers.addPolyDesc(task.pCoeffsDesc, task.qCoeffsDesc)
                addStep("Add like terms", DomainMathHelpers.formatPolyDesc(res, v))
                SolvedValue.PolynomialValue(v, res)
            }
            PolyBinaryOp.SUB -> {
                val res = DomainMathHelpers.subPolyDesc(task.pCoeffsDesc, task.qCoeffsDesc)
                addStep("Subtract like terms", DomainMathHelpers.formatPolyDesc(res, v))
                SolvedValue.PolynomialValue(v, res)
            }
            PolyBinaryOp.MUL -> {
                val res = DomainMathHelpers.mulPolyDesc(task.pCoeffsDesc, task.qCoeffsDesc)
                res.forEach { checkDigits(it.num, limits.maxDigits); checkDigits(it.den, limits.maxDigits) }
                addStep("Multiply and combine like terms", DomainMathHelpers.formatPolyDesc(res, v))
                SolvedValue.PolynomialValue(v, res)
            }
            PolyBinaryOp.DIV -> {
                val (q, r) = DomainMathHelpers.divPolyDesc(task.pCoeffsDesc, task.qCoeffsDesc)
                addStep("Polynomial long division", "Quotient = ${DomainMathHelpers.formatPolyDesc(q, v)}, Remainder = ${DomainMathHelpers.formatPolyDesc(r, v)}")
                SolvedValue.PolynomialDivision(v, q, r)
            }
        }
    }

    private fun solvePolynomialSimplify(
        task: Task.PolynomialSimplify,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        val trimmed = DomainMathHelpers.trimPolyDesc(task.coeffsDesc)
        val formatted = DomainMathHelpers.formatPolyDesc(trimmed, task.variable)
        addStep("Collect and combine like terms", formatted)
        return SolvedValue.PolynomialValue(task.variable, trimmed)
    }

    private fun solvePolynomialVieta(
        task: Task.PolynomialVieta,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        val c = DomainMathHelpers.trimPolyDesc(task.coeffsDesc)
        val deg = c.size - 1
        if (deg < 1) throw MathDomainException("Polynomial degree must be at least 1 for Vieta's formulas.")
        val a = c[0]
        val sum = (-c[1] / a).also { checkDigits(it.num, limits.maxDigits); checkDigits(it.den, limits.maxDigits) }
        val sign = if (deg % 2 == 0) Rational.ONE else Rational.MINUS_ONE
        val product = (sign * (c.last() / a)).also { checkDigits(it.num, limits.maxDigits); checkDigits(it.den, limits.maxDigits) }
        val pairwiseSum = if (deg >= 3) (c[2] / a) else null
        addStep("Polynomial P(${task.variable}) = ${DomainMathHelpers.formatPolyDesc(c, task.variable)} (degree $deg)", null)
        addStep("Sum of zeroes = -(${c[1]}) / ($a)", "$sum")
        if (pairwiseSum != null) {
            addStep("Pairwise product sum = (${c[2]}) / ($a)", "$pairwiseSum")
        }
        addStep("Product of zeroes = ($sign) × (${c.last()}) / ($a)", "$product")
        val sumSq = if (task.askSumOfSquares && deg == 2) {
            val s2 = sum * sum - Rational.of(2) * product
            addStep("α² + β² = (α + β)² - 2αβ = ($sum)² - 2($product)", "$s2")
            s2
        } else null
        return SolvedValue.VietaRelations(task.variable, deg, sum, product, pairwiseSum, sumSq)
    }

    private fun solvePolynomialFromRoots(
        task: Task.PolynomialConstructFromRoots,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        if (task.roots.isEmpty()) throw MathDomainException("At least one root is required.")
        var poly = listOf(task.leadingScale)
        addStep("Start with leading coefficient k = ${task.leadingScale}", null)
        for (r in task.roots) {
            poly = DomainMathHelpers.mulPolyDesc(poly, listOf(Rational.ONE, -r))
            addStep("Multiply by (${task.variable} - ($r))", DomainMathHelpers.formatPolyDesc(poly, task.variable))
        }
        poly.forEach { checkDigits(it.num, limits.maxDigits); checkDigits(it.den, limits.maxDigits) }
        return SolvedValue.PolynomialValue(task.variable, poly)
    }

    private fun solvePolynomialFromSumProduct(
        task: Task.PolynomialConstructFromSumProduct,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        val raw = listOf(Rational.ONE, -task.sum, task.product)
        val clearedDen = if (task.leadingScale.isOne) {
            val lcmDen = raw.fold(BigInteger.ONE) { acc, r ->
                acc.divide(acc.gcd(r.den)).multiply(r.den)
            }
            Rational.of(lcmDen)
        } else {
            task.leadingScale
        }
        val poly = raw.map { it * clearedDen }
        addStep("Use k·(${task.variable}² - (sum)·${task.variable} + product)", "sum = ${task.sum}, product = ${task.product}")
        addStep("Choose k = $clearedDen to clear denominators", DomainMathHelpers.formatPolyDesc(poly, task.variable))
        return SolvedValue.PolynomialValue(task.variable, poly)
    }

    private fun solveAp(
        task: Task.ArithmeticProgression,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        return when (task.kind) {
            ApTaskKind.VALIDATE -> {
                val seq = task.sequence
                if (seq.size < 2) throw MathDomainException("AP validation requires at least 2 terms.")
                val diffs = (0 until seq.size - 1).map { seq[it + 1] - seq[it] }
                val firstDiff = diffs[0]
                val isAp = diffs.all { it == firstDiff }
                diffs.forEachIndexed { idx, df ->
                    addStep("a_${idx + 2} - a_${idx + 1} = ${seq[idx + 1]} - ${seq[idx]} = $df", null)
                }
                val msg = if (isAp) {
                    "Yes, it is an AP with common difference d = $firstDiff."
                } else {
                    "No, differences are not constant, so it is not an AP."
                }
                SolvedValue.BooleanFact(isAp, msg)
            }
            ApTaskKind.COMMON_DIFF -> {
                val d = if (task.sequence.size >= 2) {
                    val seq = task.sequence
                    val diff = seq[1] - seq[0]
                    for (i in 1 until seq.size - 1) {
                        if (seq[i + 1] - seq[i] != diff) {
                            throw MathDomainException("Sequence is not an arithmetic progression (differences vary).")
                        }
                    }
                    addStep("d = a₂ - a₁ = ${seq[1]} - (${seq[0]})", "$diff")
                    diff
                } else {
                    val a = task.a ?: throw MathDomainException("Missing first term a.")
                    val an = task.last ?: throw MathDomainException("Missing term a_n.")
                    val n = task.n ?: throw MathDomainException("Missing term index n.")
                    if (n <= 1) throw MathDomainException("n must be > 1 to determine common difference.")
                    val diff = (an - a) / Rational.of((n - 1).toLong())
                    addStep("d = (aₙ - a) / (n - 1) = ($an - ($a)) / (${n - 1})", "$diff")
                    diff
                }
                SolvedValue.ExactRational(d)
            }
            ApTaskKind.NTH_TERM -> {
                val (a, d) = resolveAd(task)
                val n = task.n ?: throw MathDomainException("Missing term index n.")
                if (n < 1) throw MathDomainException("Term index n must be ≥ 1.")
                val an = a + Rational.of((n - 1).toLong()) * d
                addStep("Use aₙ = a + (n - 1)d", "a_$n = $a + (${n - 1}) × ($d)")
                addStep("Simplify", "$an")
                SolvedValue.ExactRational(an)
            }
            ApTaskKind.FIRST_N_TERMS -> {
                val (a, d) = resolveAd(task)
                val count = (task.n ?: 4).coerceAtLeast(1)
                if (count > limits.maxTableRows) throw MathLimitException("Too many terms requested (max ${limits.maxTableRows}).")
                val terms = (0 until count).map { i -> a + Rational.of(i.toLong()) * d }
                terms.forEachIndexed { idx, t ->
                    addStep("a_${idx + 1} = $a + $idx × ($d)", "$t")
                }
                SolvedValue.RationalList(terms, label = "First $count terms")
            }
            ApTaskKind.TERM_POSITION -> {
                val (a, d) = resolveAd(task)
                val value = task.targetValue ?: throw MathDomainException("Missing target term value.")
                if (d.isZero) {
                    return if (a == value) {
                        addStep("All terms equal $a when d = 0", "n = 1")
                        SolvedValue.BigIntValue(BigInteger.ONE)
                    } else {
                        SolvedValue.ApTermNotFound(value, Rational.ZERO)
                    }
                }
                val nRat = (value - a) / d + Rational.ONE
                addStep("Solve a + (n - 1)d = $value", "n = (($value - ($a)) / ($d)) + 1 = $nRat")
                if (!nRat.isInteger || nRat.signum <= 0) {
                    return SolvedValue.ApTermNotFound(value, nRat)
                }
                SolvedValue.BigIntValue(nRat.num)
            }
            ApTaskKind.MISSING_TERMS -> {
                val start = task.a ?: throw MathDomainException("Missing start term.")
                val end = task.last ?: throw MathDomainException("Missing end term.")
                val count = task.missingCount ?: throw MathDomainException("Missing count.")
                if (count < 1 || count > limits.maxTableRows) throw MathLimitException("Invalid missing term count: $count")
                val d = (end - start) / Rational.of((count + 1).toLong())
                addStep("d = (end - start) / (count + 1) = ($end - ($start)) / (${count + 1})", "$d")
                val terms = (1..count).map { i -> start + Rational.of(i.toLong()) * d }
                addStep("Interpolated terms", terms.joinToString(", "))
                SolvedValue.RationalList(terms, label = "Missing terms")
            }
            ApTaskKind.SUM -> {
                val two = Rational.of(2)
                if (task.a != null && task.last != null && task.n != null) {
                    val n = task.n
                    if (n < 1) throw MathDomainException("Number of terms n must be ≥ 1.")
                    val sum = (Rational.of(n.toLong()) / two) * (task.a + task.last)
                    addStep("Use Sₙ = (n / 2)(a + l)", "S_$n = ($n / 2)(${task.a} + ${task.last}) = $sum")
                    return SolvedValue.ExactRational(sum)
                }
                val (a, d) = resolveAd(task)
                val n = if (task.n != null) {
                    task.n
                } else if (task.last != null) {
                    if (d.isZero) throw MathDomainException("Common difference cannot be zero when inferring n from last term.")
                    val nRat = (task.last - a) / d + Rational.ONE
                    if (!nRat.isInteger || nRat.signum <= 0) {
                        throw MathDomainException("${task.last} is not a valid last term of this AP (n = $nRat).")
                    }
                    nRat.num.intValueExact()
                } else {
                    throw MathDomainException("Missing number of terms n or last term l.")
                }
                if (n < 1) throw MathDomainException("Number of terms n must be ≥ 1.")
                val nRat = Rational.of(n.toLong())
                val sum = (nRat / two) * (two * a + Rational.of((n - 1).toLong()) * d)
                addStep("Use Sₙ = (n / 2)(2a + (n - 1)d)", "S_$n = ($n / 2)(2($a) + (${n - 1})($d))")
                addStep("Simplify", "$sum")
                SolvedValue.ExactRational(sum)
            }
            ApTaskKind.TERM_COUNT -> {
                val a = task.a ?: throw MathDomainException("Missing first term a.")
                val l = task.last ?: throw MathDomainException("Missing last term l.")
                val d = task.d ?: throw MathDomainException("Missing common difference d.")
                if (d.isZero) throw MathDomainException("Common difference d cannot be zero.")
                val nRat = (l - a) / d + Rational.ONE
                addStep("Use n = ((l - a) / d) + 1", "n = (($l - ($a)) / ($d)) + 1 = $nRat")
                if (!nRat.isInteger || nRat.signum <= 0) {
                    throw MathDomainException("No valid positive integer term count exists (n = $nRat).")
                }
                SolvedValue.BigIntValue(nRat.num)
            }
        }
    }

    private fun resolveAd(task: Task.ArithmeticProgression): Pair<Rational, Rational> {
        if (task.a != null && task.d != null) return task.a to task.d
        if (task.sequence.size >= 2) {
            val a = task.sequence[0]
            val d = task.sequence[1] - a
            for (i in 1 until task.sequence.size - 1) {
                if (task.sequence[i + 1] - task.sequence[i] != d) {
                    throw MathDomainException("Sequence is not a valid arithmetic progression.")
                }
            }
            return a to d
        }
        throw MathDomainException("Need either (a, d) or at least 2 terms of the AP.")
    }

    private fun solveMultiplicationTable(
        task: Task.MultiplicationTable,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        if (task.upto !in 1..limits.maxTableRows) {
            throw MathLimitException("Table size must be between 1 and ${limits.maxTableRows}.")
        }
        val entries = (1..task.upto).map { k ->
            val prod = task.base * Rational.of(k.toLong())
            addStep("${task.base} × $k", "$prod")
            k to prod
        }
        return SolvedValue.MultiplicationTableValue(task.base, task.upto, entries)
    }

    private fun solveSimpleInterest(
        task: Task.SimpleInterest,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        if (task.principal.signum < 0 || task.rate.signum < 0 || task.time.signum < 0) {
            throw MathDomainException("Principal, rate, and time must be non-negative.")
        }
        val siRat = (task.principal * task.rate * task.time) / Rational.of(100)
        val amtRat = task.principal + siRat
        val pBd = DomainMathHelpers.rationalToBigDecimal(task.principal)
        val siBd = DomainMathHelpers.rationalToBigDecimal(siRat)
        val amtBd = DomainMathHelpers.rationalToBigDecimal(amtRat)
        addStep("SI = (P × R × T) / 100", "(${task.principal} × ${task.rate} × ${task.time}) / 100 = ${DomainMathHelpers.formatDecimal(siBd, limits.decimalPlaces)}")
        addStep("Amount = P + SI", DomainMathHelpers.formatDecimal(amtBd, limits.decimalPlaces))
        return SolvedValue.FinanceValue(isCompound = false, principal = pBd, interest = siBd, amount = amtBd, isApproximate = true)
    }

    private fun solveCompoundGrowth(
        task: Task.CompoundGrowth,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        if (task.principal.signum < 0 || task.rate.signum < 0 || task.time.signum < 0 || task.compoundingPerYear <= 0) {
            throw MathDomainException("Principal, rate, time must be non-negative and compounding frequency > 0.")
        }
        val n = task.compoundingPerYear
        val ratePerPeriod = task.rate / Rational.of(100L * n)
        val factor = Rational.ONE + ratePerPeriod
        val totalPeriods = task.time * Rational.of(n.toLong())
        val pBd = DomainMathHelpers.rationalToBigDecimal(task.principal)
        val amtBd = if (totalPeriods.isInteger) {
            val exp = try {
                totalPeriods.num.intValueExact()
            } catch (_: ArithmeticException) {
                throw MathLimitException("Compounding periods exceed limit.")
            }
            if (exp > limits.maxExponent) throw MathLimitException("Compounding periods ($exp) exceed limit (${limits.maxExponent}).")
            val factorBd = DomainMathHelpers.rationalToBigDecimal(factor)
            pBd.multiply(factorBd.pow(exp, DomainMathHelpers.MC_HIGH), DomainMathHelpers.MC_HIGH)
        } else {
            val fDouble = DomainMathHelpers.rationalToBigDecimal(factor).toDouble()
            val eDouble = DomainMathHelpers.rationalToBigDecimal(totalPeriods).toDouble()
            val powVal = Math.pow(fDouble, eDouble)
            if (!powVal.isFinite()) throw MathLimitException("Compound growth result overflowed.")
            pBd.multiply(BigDecimal.valueOf(powVal), DomainMathHelpers.MC_HIGH)
        }
        val ciBd = amtBd.subtract(pBd, DomainMathHelpers.MC_HIGH)
        addStep(
            "A = P × (1 + R / (100n))^(nT)",
            "≈ ${DomainMathHelpers.formatDecimal(amtBd, limits.decimalPlaces)}",
        )
        addStep("CI = A - P", "≈ ${DomainMathHelpers.formatDecimal(ciBd, limits.decimalPlaces)}")
        return SolvedValue.FinanceValue(isCompound = true, principal = pBd, interest = ciBd, amount = amtBd, isApproximate = true)
    }

    private fun solveGeometry(
        task: Task.Geometry,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        fun pos(key: String): Rational {
            val v = task.dims[key] ?: throw MathDomainException("Missing dimension '$key'.")
            if (v.signum <= 0) throw MathDomainException("Dimension '$key' must be positive.")
            return v
        }
        val pi = DomainMathHelpers.PI_MACHIN
        val mc = DomainMathHelpers.MC_HIGH
        val dp = limits.decimalPlaces
        return when (task.shape to task.metric) {
            GeometryShape.RECTANGLE to GeometryMetric.AREA -> {
                val l = pos("length"); val w = pos("width")
                val r = l * w
                addStep("Area = length × width", "$l × $w = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.RECTANGLE to GeometryMetric.PERIMETER -> {
                val l = pos("length"); val w = pos("width")
                val r = Rational.of(2) * (l + w)
                addStep("Perimeter = 2(length + width)", "2($l + $w) = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.SQUARE to GeometryMetric.AREA -> {
                val s = pos("side"); val r = s * s
                addStep("Area = side²", "$s² = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.SQUARE to GeometryMetric.PERIMETER -> {
                val s = pos("side"); val r = Rational.of(4) * s
                addStep("Perimeter = 4 × side", "4 × $s = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.TRIANGLE to GeometryMetric.AREA -> {
                val b = pos("base"); val h = pos("height"); val r = (b * h) / Rational.of(2)
                addStep("Area = (1/2) × base × height", "(1/2) × $b × $h = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.TRIANGLE to GeometryMetric.PERIMETER -> {
                val a = pos("a"); val b = pos("b"); val c = pos("c"); val r = a + b + c
                addStep("Perimeter = a + b + c", "$a + $b + $c = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.CUBE to GeometryMetric.SURFACE_AREA -> {
                val s = pos("side"); val r = Rational.of(6) * s * s
                addStep("Surface area = 6 × side²", "6 × $s² = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.CUBE to GeometryMetric.VOLUME -> {
                val s = pos("side"); val r = s * s * s
                addStep("Volume = side³", "$s³ = $r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.CUBOID to GeometryMetric.SURFACE_AREA -> {
                val l = pos("length"); val w = pos("width"); val h = pos("height")
                val r = Rational.of(2) * (l * w + w * h + h * l)
                addStep("Surface area = 2(lw + wh + hl)", "$r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.CUBOID to GeometryMetric.VOLUME -> {
                val l = pos("length"); val w = pos("width"); val h = pos("height")
                val r = l * w * h
                addStep("Volume = l × w × h", "$r")
                SolvedValue.ExactRational(r)
            }
            GeometryShape.CIRCLE to GeometryMetric.AREA -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val res = pi.multiply(r, mc).multiply(r, mc)
                addStep("Area = πr²", "π × ${pos("radius")}² ≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            GeometryShape.CIRCLE to GeometryMetric.CIRCUMFERENCE, GeometryShape.CIRCLE to GeometryMetric.PERIMETER -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val res = BigDecimal(2).multiply(pi, mc).multiply(r, mc)
                addStep("Circumference = 2πr", "2π × ${pos("radius")} ≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            GeometryShape.CYLINDER to GeometryMetric.SURFACE_AREA -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val h = DomainMathHelpers.rationalToBigDecimal(pos("height"))
                val res = BigDecimal(2).multiply(pi, mc).multiply(r, mc).multiply(r.add(h, mc), mc)
                addStep("Surface area = 2πr(r + h)", "≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            GeometryShape.CYLINDER to GeometryMetric.VOLUME -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val h = DomainMathHelpers.rationalToBigDecimal(pos("height"))
                val res = pi.multiply(r, mc).multiply(r, mc).multiply(h, mc)
                addStep("Volume = πr²h", "≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            GeometryShape.CONE to GeometryMetric.VOLUME -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val h = DomainMathHelpers.rationalToBigDecimal(pos("height"))
                val res = pi.multiply(r, mc).multiply(r, mc).multiply(h, mc).divide(BigDecimal(3), mc)
                addStep("Volume = (1/3)πr²h", "≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            GeometryShape.SPHERE to GeometryMetric.SURFACE_AREA -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val res = BigDecimal(4).multiply(pi, mc).multiply(r, mc).multiply(r, mc)
                addStep("Surface area = 4πr²", "≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            GeometryShape.SPHERE to GeometryMetric.VOLUME -> {
                val r = DomainMathHelpers.rationalToBigDecimal(pos("radius"))
                val res = BigDecimal(4).multiply(pi, mc).multiply(r.pow(3, mc), mc).divide(BigDecimal(3), mc)
                addStep("Volume = (4/3)πr³", "≈ ${DomainMathHelpers.formatDecimal(res, dp)}")
                SolvedValue.ApproxDecimal(res, isExact = false)
            }
            else -> throw MathSyntaxException(
                UnsupportedReason.UNSUPPORTED_TYPE,
                "Unsupported geometry calculation: ${task.shape} ${task.metric}.",
            )
        }
    }

    private fun solveUnitConversion(
        task: Task.UnitConversion,
        limits: MathLimits,
        addStep: (String, String?) -> Unit,
    ): SolvedValue {
        val from = DomainMathHelpers.UNITS[task.fromUnit.lowercase()]
            ?: throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unknown unit '${task.fromUnit}'.")
        val to = DomainMathHelpers.UNITS[task.toUnit.lowercase()]
            ?: throw MathSyntaxException(UnsupportedReason.UNSUPPORTED_TYPE, "Unknown unit '${task.toUnit}'.")
        if (from.dimension != to.dimension) {
            throw MathDomainException("Cannot convert ${from.canonical} to ${to.canonical}.")
        }
        val rat = if (from.dimension == UnitDimension.TEMP) {
            DomainMathHelpers.convertTemperatureRational(task.value, from.canonical, to.canonical)
        } else {
            task.value * from.toBaseFactor / to.toBaseFactor
        }
        val exactTerminating = DomainMathHelpers.hasTerminatingDecimal(rat)
        val dec = DomainMathHelpers.rationalToBigDecimal(rat)
        val stepVal = if (exactTerminating) DomainMathHelpers.formatDecimal(dec, maxOf(limits.decimalPlaces, 6)) else "≈ ${DomainMathHelpers.formatDecimal(dec, limits.decimalPlaces)}"
        addStep("Convert ${task.value} ${from.canonical} to ${to.canonical}", "$stepVal ${to.canonical}")
        return SolvedValue.UnitConversionValue(
            value = dec,
            unit = to.canonical,
            exactRational = rat,
            isApproximate = !exactTerminating,
        )
    }

    private fun gcdWithSteps(
        a: BigInteger,
        b: BigInteger,
        addStep: (String, String?) -> Unit,
        deadlineNanos: Long,
    ): BigInteger {
        var x = a.abs()
        var y = b.abs()
        while (y != BigInteger.ZERO) {
            if (System.nanoTime() > deadlineNanos) throw MathTimeoutException("GCD calculation timed out.")
            val q = x.divide(y)
            val rem = x.mod(y)
            addStep("Euclidean step", "$x = $y × $q + $rem")
            x = y
            y = rem
        }
        return x
    }

    private fun checkDigits(n: BigInteger, maxDigits: Int) {
        val absN = n.abs()
        val estDigits = (absN.bitLength() * 0.30103).toInt()
        if (estDigits > maxDigits + 1 || absN.toString().length > maxDigits) {
            throw MathLimitException("Number exceeds the $maxDigits-digit limit.")
        }
    }
}
