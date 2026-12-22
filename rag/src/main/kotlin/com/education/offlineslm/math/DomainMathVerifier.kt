package com.education.offlineslm.math

import java.math.BigDecimal
import java.math.BigInteger

/**
 * Independent verifiers for all Phase 2b Tier A (exact) and Tier B (approximate) tasks.
 * Every verification failure MUST return passed = false -> UNSUPPORTED_MATH.
 */
object DomainMathVerifier {
    fun verify(task: Task, value: SolvedValue, limits: MathLimits): VerificationResult = when (task) {
        is Task.PowerRoot -> verifyPowerRoot(task, value, limits)
        is Task.PrimeFactorize -> verifyPrimeFactorize(task, value)
        is Task.PrimeCheck -> verifyPrimeCheck(task, value)
        is Task.GcdHcf -> verifyGcdHcf(task, value, limits)
        is Task.Lcm -> verifyLcm(task, value, limits)
        is Task.GcdAndLcm -> verifyGcdAndLcm(task, value, limits)
        is Task.LcmFromGcd -> verifyLcmFromGcd(task, value)
        is Task.EuclideanDivision -> verifyEuclideanDivision(task, value)
        is Task.DivisibilityCheck -> verifyDivisibilityCheck(task, value)
        is Task.PolynomialEval -> verifyPolynomialEval(task, value, limits)
        is Task.PolynomialBinary -> verifyPolynomialBinary(task, value, limits)
        is Task.PolynomialSimplify -> verifyPolynomialSimplify(task, value, limits)
        is Task.PolynomialVieta -> verifyPolynomialVieta(task, value)
        is Task.PolynomialConstructFromRoots -> verifyPolynomialFromRoots(task, value, limits)
        is Task.PolynomialConstructFromSumProduct -> verifyPolynomialFromSumProduct(task, value)
        is Task.ArithmeticProgression -> verifyAp(task, value)
        is Task.MultiplicationTable -> verifyMultiplicationTable(task, value)
        is Task.SimpleInterest -> verifySimpleInterest(task, value, limits)
        is Task.CompoundGrowth -> verifyCompoundGrowth(task, value, limits)
        is Task.Geometry -> verifyGeometry(task, value, limits)
        is Task.UnitConversion -> verifyUnitConversion(task, value, limits)
        else -> VerificationResult("unsupported_verifier", false, "No verifier for ${task.taskType}")
    }

    private fun verifyPowerRoot(task: Task.PowerRoot, value: SolvedValue, limits: MathLimits): VerificationResult {
        val tol = BigDecimal.valueOf(limits.approxTolerance)
        val mc = DomainMathHelpers.MC_HIGH
        return when (task.mode) {
            PowerRootMode.POWER -> {
                if (task.param.isInteger && value is SolvedValue.ExactRational) {
                    val e = task.param.num.intValueExact()
                    val expected = binaryPow(task.value, e)
                    val ok = expected == value.value
                    VerificationResult("binary_pow_recompute", ok, if (ok) "Exact match: $expected" else "Mismatch: solver=${value.value}, check=$expected")
                } else if (value is SolvedValue.ApproxDecimal) {
                    val b = DomainMathHelpers.rationalToBigDecimal(task.value).toDouble()
                    val e = DomainMathHelpers.rationalToBigDecimal(task.param).toDouble()
                    val check = BigDecimal.valueOf(Math.pow(b, e))
                    val ok = closeRelativeOrAbs(value.value, check, tol)
                    VerificationResult("approx_power_recompute", ok, if (ok) "Within tolerance" else "Mismatch: ${value.value} vs $check")
                } else {
                    VerificationResult("power_type_check", false, "Unexpected value type for POWER")
                }
            }
            PowerRootMode.SQRT, PowerRootMode.CBRT, PowerRootMode.NTH_ROOT -> {
                val n = when (task.mode) {
                    PowerRootMode.SQRT -> 2
                    PowerRootMode.CBRT -> 3
                    else -> task.param.num.intValueExact()
                }
                when (value) {
                    is SolvedValue.ExactRational -> {
                        val raised = binaryPow(value.value, n)
                        val signOk = (n % 2 == 1) || value.value.signum >= 0
                        val ok = signOk && raised == task.value
                        VerificationResult("exact_root_power_back", ok, if (ok) "($value)^$n == ${task.value}" else "Power-back mismatch: $raised != ${task.value}")
                    }
                    is SolvedValue.ApproxDecimal -> {
                        val target = DomainMathHelpers.rationalToBigDecimal(task.value)
                        val raised = value.value.pow(n, mc)
                        val approxOk = closeRelativeOrAbs(raised, target, tol)
                        val surdOk = value.exactSurd?.let { s ->
                            n == 2 && s.rational.isZero &&
                                s.sqrtCoeff * s.sqrtCoeff * Rational.of(s.radicand) == task.value
                        } ?: true
                        val ok = approxOk && surdOk
                        VerificationResult("approx_root_power_back", ok, if (ok) "r^$n ≈ ${task.value} within tolerance" else "Mismatch: $raised vs $target")
                    }
                    else -> VerificationResult("root_type_check", false, "Unexpected value type for root")
                }
            }
        }
    }

    private fun verifyPrimeFactorize(task: Task.PrimeFactorize, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.PrimeFactorization) {
            return VerificationResult("factor_multiply_and_prime", false, "Expected PrimeFactorization")
        }
        if (value.factors.isEmpty()) {
            return VerificationResult("factor_multiply_and_prime", false, "Empty factor map")
        }
        var product = BigInteger.ONE
        for ((p, e) in value.factors) {
            if (e <= 0 || !DomainMathHelpers.isPrimeIndependent(p)) {
                return VerificationResult("factor_multiply_and_prime", false, "Invalid or composite factor $p^$e")
            }
            product = product.multiply(p.pow(e))
        }
        val ok = product == task.n
        return VerificationResult(
            "factor_multiply_and_prime",
            ok,
            if (ok) "All factors prime and product == ${task.n}" else "Product mismatch: $product != ${task.n}",
        )
    }

    private fun verifyPrimeCheck(task: Task.PrimeCheck, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.BooleanFact) {
            return VerificationResult("independent_primality", false, "Expected BooleanFact")
        }
        val n = task.n
        if (n < BigInteger.valueOf(2)) {
            val ok = !value.result
            return VerificationResult("independent_primality", ok, if (ok) "$n < 2 is not prime" else "Wrongly claimed $n is prime")
        }
        val millerRabin = DomainMathHelpers.isPrimeIndependent(n)
        if (value.result) {
            return VerificationResult("independent_primality", millerRabin, if (millerRabin) "Miller-Rabin agrees prime" else "Miller-Rabin disagrees: composite")
        } else {
            val w = value.witness
            val witnessOk = w != null && w > BigInteger.ONE && w < n && n.mod(w) == BigInteger.ZERO
            val ok = !millerRabin && witnessOk
            return VerificationResult("independent_primality", ok, if (ok) "Composite witness $w verified" else "Composite check failed")
        }
    }

    private fun verifyGcdHcf(task: Task.GcdHcf, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.BigIntValue) {
            return VerificationResult("gcd_divisibility_and_factors", false, "Expected BigIntValue")
        }
        val g = value.value
        if (g.signum() < 0) return VerificationResult("gcd_divisibility_and_factors", false, "Negative GCD")
        if (task.numbers.all { it == BigInteger.ZERO }) {
            return VerificationResult("gcd_divisibility_and_factors", g == BigInteger.ZERO, "All-zero GCD")
        }
        if (g == BigInteger.ZERO) return VerificationResult("gcd_divisibility_and_factors", false, "Zero GCD for non-zero inputs")
        val dividesAll = task.numbers.all { it.abs().mod(g) == BigInteger.ZERO }
        if (!dividesAll) return VerificationResult("gcd_divisibility_and_factors", false, "$g does not divide all inputs")
        // Verify co-primality of quotients OR match prime-factorisation GCD.
        val byFactors = DomainMathHelpers.gcdByFactors(task.numbers, limits.maxPrimeFactorTrial)
        val ok = if (byFactors != null) {
            g == byFactors
        } else {
            val quotients = task.numbers.map { it.abs().divide(g) }
            quotients.reduce { a, b -> a.gcd(b) } == BigInteger.ONE
        }
        return VerificationResult(
            if (byFactors != null) "gcd_by_prime_factors" else "gcd_quotient_coprime",
            ok,
            if (ok) "Verified GCD = $g" else "GCD mismatch (expected ${byFactors ?: "coprime quotients"}, got $g)",
        )
    }

    private fun verifyLcm(task: Task.Lcm, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.BigIntValue) {
            return VerificationResult("lcm_divisibility_and_factors", false, "Expected BigIntValue")
        }
        val l = value.value
        if (task.numbers.any { it == BigInteger.ZERO }) {
            val ok = l == BigInteger.ZERO
            return VerificationResult("lcm_zero_rule", ok, "LCM with zero must be 0")
        }
        if (l <= BigInteger.ZERO) return VerificationResult("lcm_divisibility_and_factors", false, "LCM must be positive")
        if (!task.numbers.all { l.mod(it.abs()) == BigInteger.ZERO }) {
            return VerificationResult("lcm_divisibility_and_factors", false, "$l not divisible by all inputs")
        }
        if (task.numbers.size == 2) {
            val a = task.numbers[0].abs()
            val b = task.numbers[1].abs()
            val g = a.gcd(b)
            if (g.multiply(l) != a.multiply(b)) {
                return VerificationResult("lcm_gcd_product_check", false, "HCF*LCM != |a*b|")
            }
        }
        val byFactors = DomainMathHelpers.lcmByFactors(task.numbers, limits.maxPrimeFactorTrial)
        val ok = if (byFactors != null) l == byFactors else {
            val expected = task.numbers.map { it.abs() }.reduce { acc, v -> acc.divide(acc.gcd(v)).multiply(v) }
            l == expected
        }
        return VerificationResult(
            if (byFactors != null) "lcm_by_prime_factors" else "lcm_euclid_recompute",
            ok,
            if (ok) "Verified LCM = $l" else "LCM mismatch (got $l)",
        )
    }

    private fun verifyGcdAndLcm(task: Task.GcdAndLcm, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.GcdAndLcmValue) {
            return VerificationResult("gcd_lcm_dual_check", false, "Expected GcdAndLcmValue")
        }
        val gRes = verifyGcdHcf(Task.GcdHcf(task.numbers, task.normalized, task.original), SolvedValue.BigIntValue(value.gcd), limits)
        val lRes = verifyLcm(Task.Lcm(task.numbers, task.normalized, task.original), SolvedValue.BigIntValue(value.lcm), limits)
        val ok = gRes.passed && lRes.passed
        return VerificationResult("gcd_lcm_dual_check", ok, "${gRes.detail}; ${lRes.detail}")
    }

    private fun verifyLcmFromGcd(task: Task.LcmFromGcd, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.BigIntValue) return VerificationResult("lcm_gcd_identity", false, "Expected BigIntValue")
        val a = task.a.abs()
        val b = task.b.abs()
        val l = value.value
        val ok = l.signum() >= 0 && l.multiply(task.givenGcd.abs()) == a.multiply(b)
        return VerificationResult("lcm_gcd_identity", ok, if (ok) "HCF * LCM == |a * b|" else "Product identity failed")
    }

    private fun verifyEuclideanDivision(task: Task.EuclideanDivision, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.DivisionResult) return VerificationResult("euclid_identity", false, "Expected DivisionResult")
        val ok = value.remainder.signum() >= 0 &&
            value.remainder < task.b.abs() &&
            task.b.multiply(value.quotient).add(value.remainder) == task.a
        return VerificationResult("euclid_identity", ok, if (ok) "a == b*q + r, 0 <= r < |b|" else "Division identity failed")
    }

    private fun verifyDivisibilityCheck(task: Task.DivisibilityCheck, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.BooleanFact) return VerificationResult("divisibility_recompute", false, "Expected BooleanFact")
        val actual = task.a.mod(task.b.abs()) == BigInteger.ZERO
        val ok = value.result == actual
        return VerificationResult("divisibility_recompute", ok, if (ok) "Modulo agrees: $actual" else "Mismatch: solver=${value.result}, mod=$actual")
    }

    private fun verifyPolynomialEval(task: Task.PolynomialEval, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.ExactRational) return VerificationResult("direct_power_eval", false, "Expected ExactRational")
        val direct = DomainMathHelpers.evalPolyDirect(task.coeffsDesc, task.x, limits)
        val ok = direct == value.value
        return VerificationResult("direct_power_eval", ok, if (ok) "Direct power eval agrees: $direct" else "Mismatch: horner=${value.value}, direct=$direct")
    }

    private fun verifyPolynomialBinary(task: Task.PolynomialBinary, value: SolvedValue, limits: MathLimits): VerificationResult {
        val samplePoints = listOf(Rational.ZERO, Rational.ONE, Rational.MINUS_ONE, Rational.of(2), Rational.of(3))
        return when (task.op) {
            PolyBinaryOp.ADD, PolyBinaryOp.SUB, PolyBinaryOp.MUL -> {
                if (value !is SolvedValue.PolynomialValue) return VerificationResult("poly_point_check", false, "Expected PolynomialValue")
                val ok = samplePoints.all { pt ->
                    val pv = DomainMathHelpers.evalPolyDirect(task.pCoeffsDesc, pt, limits)
                    val qv = DomainMathHelpers.evalPolyDirect(task.qCoeffsDesc, pt, limits)
                    val rv = DomainMathHelpers.evalPolyDirect(value.coeffsDesc, pt, limits)
                    when (task.op) {
                        PolyBinaryOp.ADD -> pv + qv == rv
                        PolyBinaryOp.SUB -> pv - qv == rv
                        PolyBinaryOp.MUL -> pv * qv == rv
                        else -> false
                    }
                }
                VerificationResult("poly_point_check", ok, if (ok) "All sample points match" else "Sample point mismatch")
            }
            PolyBinaryOp.DIV -> {
                if (value !is SolvedValue.PolynomialDivision) return VerificationResult("poly_div_identity", false, "Expected PolynomialDivision")
                val reconstructed = DomainMathHelpers.addPolyDesc(
                    DomainMathHelpers.mulPolyDesc(task.qCoeffsDesc, value.quotientDesc),
                    value.remainderDesc,
                )
                val remIsZero = value.remainderDesc.size == 1 && value.remainderDesc[0].isZero
                val degOk = remIsZero || value.remainderDesc.size < DomainMathHelpers.trimPolyDesc(task.qCoeffsDesc).size
                val ok = degOk && reconstructed == DomainMathHelpers.trimPolyDesc(task.pCoeffsDesc)
                VerificationResult("poly_div_identity", ok, if (ok) "P == Q*quot + rem and deg(rem) < deg(Q)" else "Division identity failed")
            }
        }
    }

    private fun verifyPolynomialSimplify(task: Task.PolynomialSimplify, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.PolynomialValue) return VerificationResult("poly_simplify_points", false, "Expected PolynomialValue")
        val samplePoints = listOf(Rational.ZERO, Rational.ONE, Rational.MINUS_ONE, Rational.of(2))
        val ok = samplePoints.all { pt ->
            val env = mapOf(task.variable to pt)
            val origVal = evalAst(task.expr, env, limits)
            val simpVal = DomainMathHelpers.evalPolyDirect(value.coeffsDesc, pt, limits)
            origVal == simpVal
        }
        return VerificationResult("poly_simplify_points", ok, if (ok) "Original and simplified match at 4 points" else "Mismatch at sample point")
    }

    private fun verifyPolynomialVieta(task: Task.PolynomialVieta, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.VietaRelations) return VerificationResult("vieta_formula_check", false, "Expected VietaRelations")
        val c = DomainMathHelpers.trimPolyDesc(task.coeffsDesc)
        val deg = c.size - 1
        val a = c[0]
        val expectedSum = -(c[1] / a)
        val expectedProd = (if (deg % 2 == 0) c.last() else -c.last()) / a
        val sumSqOk = if (value.sumOfSquares != null) {
            value.sumOfSquares == expectedSum * expectedSum - Rational.of(2) * expectedProd
        } else true
        val ok = value.sum == expectedSum && value.product == expectedProd && sumSqOk
        return VerificationResult("vieta_formula_check", ok, if (ok) "Vieta relations match coefficients" else "Vieta mismatch")
    }

    private fun verifyPolynomialFromRoots(task: Task.PolynomialConstructFromRoots, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.PolynomialValue) return VerificationResult("expand_and_sub_roots", false, "Expected PolynomialValue")
        val c = DomainMathHelpers.trimPolyDesc(value.coeffsDesc)
        val degOk = c.size - 1 == task.roots.size
        val leadOk = c[0] == task.leadingScale
        val rootsOk = task.roots.all { r -> DomainMathHelpers.evalPolyDirect(c, r, limits).isZero }
        val ok = degOk && leadOk && rootsOk
        return VerificationResult("expand_and_sub_roots", ok, if (ok) "All roots satisfy P(r) == 0" else "Root substitution failed")
    }

    private fun verifyPolynomialFromSumProduct(task: Task.PolynomialConstructFromSumProduct, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.PolynomialValue) return VerificationResult("vieta_construct_check", false, "Expected PolynomialValue")
        val c = DomainMathHelpers.trimPolyDesc(value.coeffsDesc)
        if (c.size != 3 || c[0].isZero) return VerificationResult("vieta_construct_check", false, "Expected quadratic polynomial")
        val sum = -c[1] / c[0]
        val prod = c[2] / c[0]
        val ok = sum == task.sum && prod == task.product
        return VerificationResult("vieta_construct_check", ok, if (ok) "Constructed quadratic matches sum & product" else "Mismatch: sum=$sum, prod=$prod")
    }

    private fun verifyAp(task: Task.ArithmeticProgression, value: SolvedValue): VerificationResult {
        return when (task.kind) {
            ApTaskKind.VALIDATE -> {
                if (value !is SolvedValue.BooleanFact) return VerificationResult("ap_diff_recheck", false, "Expected BooleanFact")
                val seq = task.sequence
                val d0 = seq[1] - seq[0]
                val expected = (1 until seq.size).all { seq[it] - seq[it - 1] == d0 }
                VerificationResult("ap_diff_recheck", value.result == expected, "AP validation agrees: $expected")
            }
            ApTaskKind.COMMON_DIFF -> {
                if (value !is SolvedValue.ExactRational) return VerificationResult("ap_d_recheck", false, "Expected ExactRational")
                val d = value.value
                val ok = if (task.sequence.size >= 2) {
                    (1 until task.sequence.size).all { task.sequence[it] == task.sequence[0] + Rational.of(it.toLong()) * d }
                } else {
                    task.a!! + Rational.of((task.n!! - 1).toLong()) * d == task.last!!
                }
                VerificationResult("ap_d_recheck", ok, if (ok) "Common difference verified" else "Common difference mismatch")
            }
            ApTaskKind.NTH_TERM -> {
                if (value !is SolvedValue.ExactRational) return VerificationResult("ap_nth_iterative", false, "Expected ExactRational")
                val a = task.a ?: task.sequence[0]
                val d = task.d ?: (task.sequence[1] - task.sequence[0])
                val n = task.n!!
                val ok = if (n <= 500) {
                    var term = a
                    repeat(n - 1) { term += d }
                    term == value.value
                } else {
                    if (d.isZero) value.value == a else (value.value - a) / d + Rational.ONE == Rational.of(n.toLong())
                }
                VerificationResult(if (n <= 500) "ap_nth_iterative" else "ap_nth_inverse", ok, if (ok) "a_$n verified" else "a_$n mismatch")
            }
            ApTaskKind.FIRST_N_TERMS -> {
                if (value !is SolvedValue.RationalList) return VerificationResult("ap_terms_check", false, "Expected RationalList")
                val a = task.a ?: task.sequence[0]
                val d = task.d ?: (task.sequence[1] - task.sequence[0])
                val ok = value.values.size == (task.n ?: 4) &&
                    value.values.firstOrNull() == a &&
                    (1 until value.values.size).all { value.values[it] - value.values[it - 1] == d }
                VerificationResult("ap_terms_check", ok, if (ok) "All terms match AP" else "Terms mismatch")
            }
            ApTaskKind.TERM_POSITION -> {
                val a = task.a ?: task.sequence[0]
                val d = task.d ?: (task.sequence[1] - task.sequence[0])
                val target = task.targetValue!!
                when (value) {
                    is SolvedValue.BigIntValue -> {
                        val n = value.value
                        val ok = n.signum() > 0 && a + Rational.of(n.subtract(BigInteger.ONE)) * d == target
                        VerificationResult("ap_pos_substitute", ok, if (ok) "a_$n == $target" else "Position substitution failed")
                    }
                    is SolvedValue.ApTermNotFound -> {
                        val ok = if (d.isZero) a != target else {
                            val nRat = (target - a) / d + Rational.ONE
                            !nRat.isInteger || nRat.signum <= 0
                        }
                        VerificationResult("ap_not_in_seq_check", ok, "Confirmed target is not in AP")
                    }
                    else -> VerificationResult("ap_pos_substitute", false, "Unexpected result type")
                }
            }
            ApTaskKind.MISSING_TERMS -> {
                if (value !is SolvedValue.RationalList) return VerificationResult("ap_missing_check", false, "Expected RationalList")
                val full = listOf(task.a!!) + value.values + listOf(task.last!!)
                val d = full[1] - full[0]
                val ok = value.values.size == task.missingCount && (1 until full.size).all { full[it] - full[it - 1] == d }
                VerificationResult("ap_missing_check", ok, if (ok) "Full interpolated sequence has constant d = $d" else "Differences not constant")
            }
            ApTaskKind.SUM -> {
                if (value !is SolvedValue.ExactRational) return VerificationResult("ap_sum_cross_check", false, "Expected ExactRational")
                val ok = if (task.a != null && task.last != null && task.n != null && task.d == null) {
                    val alt = (task.a + task.last) * Rational.of(task.n.toLong()) / Rational.of(2)
                    alt == value.value
                } else {
                    val a = task.a ?: task.sequence[0]
                    val d = task.d ?: (task.sequence[1] - task.sequence[0])
                    val n = task.n ?: ((task.last!! - a) / d + Rational.ONE).num.intValueExact()
                    if (n <= 500) {
                        var term = a
                        var sum = Rational.ZERO
                        repeat(n) {
                            sum += term
                            term += d
                        }
                        sum == value.value
                    } else {
                        val last = a + Rational.of((n - 1).toLong()) * d
                        (Rational.of(n.toLong()) * (a + last)) / Rational.of(2) == value.value
                    }
                }
                VerificationResult("ap_sum_cross_check", ok, if (ok) "AP sum verified" else "AP sum mismatch")
            }
            ApTaskKind.TERM_COUNT -> {
                if (value !is SolvedValue.BigIntValue) return VerificationResult("ap_term_count_sub", false, "Expected BigIntValue")
                val n = value.value
                val ok = n.signum() > 0 && task.a!! + Rational.of(n.subtract(BigInteger.ONE)) * task.d!! == task.last!!
                VerificationResult("ap_term_count_sub", ok, if (ok) "a + (n-1)d == l" else "Term count mismatch")
            }
        }
    }

    private fun verifyMultiplicationTable(task: Task.MultiplicationTable, value: SolvedValue): VerificationResult {
        if (value !is SolvedValue.MultiplicationTableValue) return VerificationResult("table_product_check", false, "Expected MultiplicationTableValue")
        val ok = value.entries.size == task.upto &&
            value.entries.all { (k, prod) -> prod == task.base * Rational.of(k.toLong()) }
        return VerificationResult("table_product_check", ok, if (ok) "All ${task.upto} rows verified" else "Row product mismatch")
    }

    private fun verifySimpleInterest(task: Task.SimpleInterest, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.FinanceValue) return VerificationResult("si_yearly_accum", false, "Expected FinanceValue")
        val tol = BigDecimal.valueOf(limits.approxTolerance)
        val mc = DomainMathHelpers.MC_HIGH
        val p = DomainMathHelpers.rationalToBigDecimal(task.principal)
        val r = DomainMathHelpers.rationalToBigDecimal(task.rate)
        val t = DomainMathHelpers.rationalToBigDecimal(task.time)
        val expectedSi = if (task.time.isInteger && task.time.num <= BigInteger.valueOf(200)) {
            val annual = p.multiply(r, mc).divide(BigDecimal(100), mc)
            var acc = BigDecimal.ZERO
            repeat(task.time.num.toInt()) { acc = acc.add(annual, mc) }
            acc
        } else {
            p.multiply(t, mc).multiply(r, mc).divide(BigDecimal(100), mc)
        }
        val expectedAmt = p.add(expectedSi, mc)
        val ok = closeRelativeOrAbs(value.interest, expectedSi, tol) && closeRelativeOrAbs(value.amount, expectedAmt, tol)
        return VerificationResult("si_yearly_accum", ok, if (ok) "SI and Amount match within tolerance" else "SI mismatch")
    }

    private fun verifyCompoundGrowth(task: Task.CompoundGrowth, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.FinanceValue) return VerificationResult("ci_iterative_periods", false, "Expected FinanceValue")
        val tol = BigDecimal.valueOf(limits.approxTolerance)
        val mc = DomainMathHelpers.MC_HIGH
        val p = DomainMathHelpers.rationalToBigDecimal(task.principal)
        val totalPeriods = task.time * Rational.of(task.compoundingPerYear.toLong())
        val expectedAmt = if (totalPeriods.isInteger && totalPeriods.num <= BigInteger.valueOf(limits.maxExponent.toLong())) {
            val factor = BigDecimal.ONE.add(
                DomainMathHelpers.rationalToBigDecimal(task.rate / Rational.of(100L * task.compoundingPerYear)),
                mc,
            )
            var cur = p
            repeat(totalPeriods.num.toInt()) { cur = cur.multiply(factor, mc) }
            cur
        } else {
            val f = 1.0 + DomainMathHelpers.rationalToBigDecimal(task.rate).toDouble() / (100.0 * task.compoundingPerYear)
            val e = DomainMathHelpers.rationalToBigDecimal(totalPeriods).toDouble()
            p.multiply(BigDecimal.valueOf(Math.pow(f, e)), mc)
        }
        val expectedCi = expectedAmt.subtract(p, mc)
        val ok = closeRelativeOrAbs(value.amount, expectedAmt, tol) && closeRelativeOrAbs(value.interest, expectedCi, tol)
        return VerificationResult("ci_iterative_periods", ok, if (ok) "CI and Amount match within tolerance" else "CI mismatch")
    }

    private fun verifyGeometry(task: Task.Geometry, value: SolvedValue, limits: MathLimits): VerificationResult {
        val tol = BigDecimal.valueOf(limits.approxTolerance)
        val pi = Math.PI
        fun d(key: String): Double = DomainMathHelpers.rationalToBigDecimal(task.dims[key]!!).toDouble()
        fun r(key: String): Rational = task.dims[key]!!
        return when (value) {
            is SolvedValue.ExactRational -> {
                val expected = when (task.shape to task.metric) {
                    GeometryShape.RECTANGLE to GeometryMetric.AREA -> r("width") * r("length")
                    GeometryShape.RECTANGLE to GeometryMetric.PERIMETER -> r("length") + r("length") + r("width") + r("width")
                    GeometryShape.SQUARE to GeometryMetric.AREA -> r("side") * r("side")
                    GeometryShape.SQUARE to GeometryMetric.PERIMETER -> r("side") + r("side") + r("side") + r("side")
                    GeometryShape.TRIANGLE to GeometryMetric.AREA -> (r("height") * r("base")) / Rational.of(2)
                    GeometryShape.TRIANGLE to GeometryMetric.PERIMETER -> r("c") + r("b") + r("a")
                    GeometryShape.CUBE to GeometryMetric.SURFACE_AREA -> r("side") * r("side") * Rational.of(6)
                    GeometryShape.CUBE to GeometryMetric.VOLUME -> r("side").pow(3)
                    GeometryShape.CUBOID to GeometryMetric.SURFACE_AREA -> (r("length") * r("width") + r("width") * r("height") + r("height") * r("length")) * Rational.of(2)
                    GeometryShape.CUBOID to GeometryMetric.VOLUME -> r("height") * r("width") * r("length")
                    else -> return VerificationResult("geometry_exact_check", false, "Unexpected exact geometry")
                }
                val ok = value.value == expected
                VerificationResult("geometry_exact_check", ok, if (ok) "Exact match: $expected" else "Mismatch: ${value.value} vs $expected")
            }
            is SolvedValue.ApproxDecimal -> {
                val expected = when (task.shape to task.metric) {
                    GeometryShape.CIRCLE to GeometryMetric.AREA -> pi * d("radius") * d("radius")
                    GeometryShape.CIRCLE to GeometryMetric.CIRCUMFERENCE, GeometryShape.CIRCLE to GeometryMetric.PERIMETER -> 2.0 * pi * d("radius")
                    GeometryShape.CYLINDER to GeometryMetric.SURFACE_AREA -> 2.0 * pi * d("radius") * d("radius") + 2.0 * pi * d("radius") * d("height")
                    GeometryShape.CYLINDER to GeometryMetric.VOLUME -> pi * d("radius") * d("radius") * d("height")
                    GeometryShape.CONE to GeometryMetric.VOLUME -> (pi * d("radius") * d("radius") * d("height")) / 3.0
                    GeometryShape.SPHERE to GeometryMetric.SURFACE_AREA -> 4.0 * pi * d("radius") * d("radius")
                    GeometryShape.SPHERE to GeometryMetric.VOLUME -> (4.0 / 3.0) * pi * d("radius") * d("radius") * d("radius")
                    else -> return VerificationResult("geometry_pi_cross_check", false, "Unexpected approx geometry")
                }
                val ok = closeRelativeOrAbs(value.value, BigDecimal.valueOf(expected), tol)
                VerificationResult("geometry_pi_cross_check", ok, if (ok) "Machin π vs IEEE Math.PI agree within tolerance" else "Mismatch: ${value.value} vs $expected")
            }
            else -> VerificationResult("geometry_type_check", false, "Unexpected geometry result")
        }
    }

    private fun verifyUnitConversion(task: Task.UnitConversion, value: SolvedValue, limits: MathLimits): VerificationResult {
        if (value !is SolvedValue.UnitConversionValue) return VerificationResult("unit_roundtrip", false, "Expected UnitConversionValue")
        val from = DomainMathHelpers.UNITS[task.fromUnit.lowercase()]!!
        val to = DomainMathHelpers.UNITS[task.toUnit.lowercase()]!!
        val backRat = if (from.dimension == UnitDimension.TEMP) {
            DomainMathHelpers.convertTemperatureRational(value.exactRational ?: return VerificationResult("unit_roundtrip", false, "Missing rational"), to.canonical, from.canonical)
        } else {
            (value.exactRational ?: return VerificationResult("unit_roundtrip", false, "Missing rational")) * to.toBaseFactor / from.toBaseFactor
        }
        val ok = backRat == task.value
        val tol = BigDecimal.valueOf(limits.approxTolerance)
        val decOk = closeRelativeOrAbs(
            value.value,
            DomainMathHelpers.rationalToBigDecimal(value.exactRational),
            tol,
        )
        return VerificationResult("unit_roundtrip", ok && decOk, if (ok && decOk) "Round-trip ${from.canonical}→${to.canonical}→${from.canonical} exact" else "Round-trip mismatch")
    }

    private fun binaryPow(base: Rational, exp: Int): Rational {
        if (exp == 0) return Rational.ONE
        if (exp < 0) return Rational.ONE / binaryPow(base, -exp)
        var res = Rational.ONE
        var b = base
        var e = exp
        while (e > 0) {
            if ((e and 1) == 1) res *= b
            e = e shr 1
            if (e > 0) b *= b
        }
        return res
    }

    private fun evalAst(expr: Expr, env: Map<Char, Rational>, limits: MathLimits): Rational = when (expr) {
        is Expr.Num -> expr.value
        is Expr.Var -> env[expr.name] ?: throw MathDomainException("Unbound var ${expr.name}")
        is Expr.UnaryMinus -> -evalAst(expr.operand, env, limits)
        is Expr.Add -> evalAst(expr.left, env, limits) + evalAst(expr.right, env, limits)
        is Expr.Sub -> evalAst(expr.left, env, limits) - evalAst(expr.right, env, limits)
        is Expr.Mul -> evalAst(expr.left, env, limits) * evalAst(expr.right, env, limits)
        is Expr.Div -> evalAst(expr.left, env, limits) / evalAst(expr.right, env, limits)
        is Expr.Pow -> {
            val e = evalAst(expr.exponent, env, limits)
            evalAst(expr.base, env, limits).pow(e.num.intValueExact(), limits.maxExponent, limits.maxDigits)
        }
        is Expr.Sqrt -> throw MathDomainException("Unexpected sqrt in polynomial simplify verification")
    }

    private fun closeRelativeOrAbs(actual: BigDecimal, expected: BigDecimal, tol: BigDecimal): Boolean {
        val diff = actual.subtract(expected).abs()
        if (diff <= tol) return true
        val scale = expected.abs().max(BigDecimal.ONE)
        return diff <= tol.multiply(scale)
    }
}
