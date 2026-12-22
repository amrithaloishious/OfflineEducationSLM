package com.education.offlineslm.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/**
 * Verifies that an injected solver bug for every ported Tier A operation
 * is caught by the independent verifier and turned into UNSUPPORTED_MATH
 * (`UnsupportedReason.VERIFICATION_FAILED`).
 */
class DomainMathNegativeTest {

    private fun buggyEngine(mutate: (Task, SolvedValue) -> SolvedValue): MathEngine =
        MathEngine(solver = MathSolver(faultInjector = SolverFaultInjector(mutate)))

    private fun assertCaught(engine: MathEngine, task: Task) {
        val res = engine.solve(task)
        assertTrue("Expected Unsupported for ${task.taskType}, got $res", res is MathEngineResult.Unsupported)
        val u = res as MathEngineResult.Unsupported
        assertEquals("Wrong reason for ${task.taskType}", UnsupportedReason.VERIFICATION_FAILED, u.reason)
        assertFalse("Verification flag must be false for ${task.taskType}", u.verification!!.passed)
    }

    @Test
    fun `verifier catches injected bug in prime factorisation`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.PrimeFactorization) {
                v.copy(factors = mapOf(BigInteger.valueOf(2) to 1, BigInteger.valueOf(3) to 1))
            } else v
        }
        assertCaught(engine, Task.PrimeFactorize(BigInteger.valueOf(84), "84", "prime factorisation of 84"))
    }

    @Test
    fun `verifier catches injected bug in prime check`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.BooleanFact) v.copy(result = !v.result) else v
        }
        assertCaught(engine, Task.PrimeCheck(BigInteger.valueOf(29), "29", "is 29 prime"))
        assertCaught(engine, Task.PrimeCheck(BigInteger.valueOf(91), "91", "is 91 prime"))
    }

    @Test
    fun `verifier catches injected bug in gcd hcf`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.BigIntValue) SolvedValue.BigIntValue(v.value.add(BigInteger.ONE)) else v
        }
        assertCaught(engine, Task.GcdHcf(listOf(BigInteger.valueOf(12), BigInteger.valueOf(18)), "12,18", "HCF of 12 and 18"))
    }

    @Test
    fun `verifier catches injected bug in lcm`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.BigIntValue) SolvedValue.BigIntValue(v.value.add(BigInteger.ONE)) else v
        }
        assertCaught(engine, Task.Lcm(listOf(BigInteger.valueOf(12), BigInteger.valueOf(18)), "12,18", "LCM of 12 and 18"))
    }

    @Test
    fun `verifier catches injected bug in gcd and lcm`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.GcdAndLcmValue) v.copy(lcm = v.lcm.add(BigInteger.valueOf(6))) else v
        }
        assertCaught(engine, Task.GcdAndLcm(listOf(BigInteger.valueOf(12), BigInteger.valueOf(18)), "12,18", "HCF and LCM of 12 and 18"))
    }

    @Test
    fun `verifier catches injected bug in lcm from gcd`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.BigIntValue) SolvedValue.BigIntValue(v.value.add(BigInteger.ONE)) else v
        }
        assertCaught(
            engine,
            Task.LcmFromGcd(BigInteger.valueOf(96), BigInteger.valueOf(404), BigInteger.valueOf(4), "", "")
        )
    }

    @Test
    fun `verifier catches injected bug in euclidean division`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.DivisionResult) v.copy(remainder = v.remainder.add(BigInteger.ONE)) else v
        }
        assertCaught(engine, Task.EuclideanDivision(BigInteger.valueOf(17), BigInteger.valueOf(5), "17/5", "divide 17 by 5"))
    }

    @Test
    fun `verifier catches injected bug in divisibility check`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.BooleanFact) v.copy(result = !v.result) else v
        }
        assertCaught(engine, Task.DivisibilityCheck(BigInteger.valueOf(84), BigInteger.valueOf(7), "84,7", "is 84 divisible by 7"))
    }

    @Test
    fun `verifier catches injected bug in percentage variants`() {
        val engine = buggyEngine { _, v ->
            if (v is SolvedValue.ExactRational) v.copy(value = v.value + Rational.ONE) else v
        }
        assertCaught(engine, Task.Percentage(PercentageKind.WHAT_PERCENT, Rational.of(20), Rational.of(80), normalized = "", original = ""))
        assertCaught(engine, Task.Percentage(PercentageKind.PERCENT_CHANGE, Rational.of(50), Rational.of(60), normalized = "", original = ""))
    }

    @Test
    fun `verifier catches injected bug in polynomial eval binary vieta and construction`() {
        val evalBug = buggyEngine { _, v ->
            if (v is SolvedValue.ExactRational) v.copy(value = v.value + Rational.ONE) else v
        }
        assertCaught(
            evalBug,
            Task.PolynomialEval('x', listOf(Rational.ONE, Rational.of(-3), Rational.of(2)), Rational.of(4), "", "")
        )

        val polyBug = buggyEngine { _, v ->
            if (v is SolvedValue.PolynomialValue) v.copy(coeffsDesc = v.coeffsDesc.map { it + Rational.ONE }) else v
        }
        assertCaught(
            polyBug,
            Task.PolynomialBinary(
                'x',
                listOf(Rational.ONE, Rational.of(2), Rational.ONE),
                listOf(Rational.of(3), Rational.of(-4)),
                PolyBinaryOp.ADD,
                "",
                "",
            )
        )
        assertCaught(
            polyBug,
            Task.PolynomialConstructFromRoots('x', listOf(Rational.of(3), Rational.of(-5)), Rational.ONE, "", "")
        )
        assertCaught(
            polyBug,
            Task.PolynomialConstructFromSumProduct('x', Rational.of(1, 5), Rational.of(-2), Rational.ONE, "", "")
        )

        val vietaBug = buggyEngine { _, v ->
            if (v is SolvedValue.VietaRelations) v.copy(sum = v.sum + Rational.ONE) else v
        }
        assertCaught(
            vietaBug,
            Task.PolynomialVieta('x', listOf(Rational.ONE, Rational.of(-6), Rational.of(8)), true, "", "")
        )
    }

    @Test
    fun `verifier catches injected bug in AP operations`() {
        val ratBug = buggyEngine { _, v ->
            if (v is SolvedValue.ExactRational) v.copy(value = v.value + Rational.ONE) else v
        }
        val listBug = buggyEngine { _, v ->
            if (v is SolvedValue.RationalList) v.copy(values = v.values.map { it + Rational.ONE }) else v
        }
        val boolBug = buggyEngine { _, v ->
            if (v is SolvedValue.BooleanFact) v.copy(result = !v.result) else v
        }

        val bigIntBug = buggyEngine { _, v ->
            if (v is SolvedValue.BigIntValue) SolvedValue.BigIntValue(v.value.add(BigInteger.ONE)) else v
        }
        assertCaught(boolBug, Task.ArithmeticProgression(ApTaskKind.VALIDATE, sequence = listOf(Rational.of(2), Rational.of(5), Rational.of(8)), normalized = "", original = ""))
        assertCaught(ratBug, Task.ArithmeticProgression(ApTaskKind.COMMON_DIFF, sequence = listOf(Rational.of(2), Rational.of(5), Rational.of(8)), normalized = "", original = ""))
        assertCaught(ratBug, Task.ArithmeticProgression(ApTaskKind.NTH_TERM, a = Rational.of(2), d = Rational.of(3), n = 10, normalized = "", original = ""))
        assertCaught(bigIntBug, Task.ArithmeticProgression(ApTaskKind.TERM_POSITION, a = Rational.of(4), d = Rational.of(5), targetValue = Rational.of(109), normalized = "", original = ""))
        assertCaught(listBug, Task.ArithmeticProgression(ApTaskKind.MISSING_TERMS, a = Rational.of(2), last = Rational.of(26), missingCount = 3, normalized = "", original = ""))
        assertCaught(ratBug, Task.ArithmeticProgression(ApTaskKind.SUM, a = Rational.of(5), d = Rational.of(6), n = 16, normalized = "", original = ""))
        assertCaught(bigIntBug, Task.ArithmeticProgression(ApTaskKind.TERM_COUNT, a = Rational.of(12), last = Rational.of(100), d = Rational.of(4), normalized = "", original = ""))
    }

    @Test
    fun `verifier catches injected bug in multiplication table exact power root geometry and unit conversion`() {
        val tableBug = buggyEngine { _, v ->
            if (v is SolvedValue.MultiplicationTableValue) {
                v.copy(entries = v.entries.map { (k, val_) -> k to (val_ + Rational.ONE) })
            } else v
        }
        assertCaught(tableBug, Task.MultiplicationTable(Rational.of(7), 10, "", ""))

        val exactBug = buggyEngine { _, v ->
            if (v is SolvedValue.ExactRational) v.copy(value = v.value + Rational.ONE) else v
        }
        assertCaught(exactBug, Task.PowerRoot(PowerRootMode.CBRT, Rational.of(27), Rational.of(3), "", ""))
        assertCaught(
            exactBug,
            Task.Geometry(
                GeometryShape.RECTANGLE,
                GeometryMetric.AREA,
                mapOf("length" to Rational.of(6), "width" to Rational.of(4)),
                "",
                "",
            )
        )

        val unitBug = buggyEngine { _, v ->
            if (v is SolvedValue.UnitConversionValue) {
                v.copy(value = v.value.add(java.math.BigDecimal.ONE), exactRational = v.exactRational?.plus(Rational.ONE))
            } else v
        }
        assertCaught(unitBug, Task.UnitConversion(Rational.of(5), "km", "m", UnitDimension.LENGTH, "", ""))
    }
}
