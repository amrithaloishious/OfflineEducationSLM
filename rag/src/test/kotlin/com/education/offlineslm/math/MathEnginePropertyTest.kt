package com.education.offlineslm.math

import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.MathContext
import java.util.Random

/**
 * Property-based arithmetic check comparing exact [Rational] evaluation from [MathEngine]
 * against an independent high-precision [BigDecimal] reference generator/evaluator.
 */
class MathEnginePropertyTest {
    private val engine = MathEngine()
    private val mc = MathContext(34)
    private val tolerance = BigDecimal("1e-20")

    private data class Generated(val expr: String, val expected: BigDecimal)

    @Test
    fun `random arithmetic expressions match independent BigDecimal evaluator`() {
        val rng = Random(20261221L)
        var verified = 0
        var attempts = 0

        while (verified < 200 && attempts < 1000) {
            attempts++
            val g = genExpr(rng, depth = 0) ?: continue
            val res = engine.solveText(g.expr)
            assertTrue("Expected Solved for '${g.expr}', got $res", res is MathEngineResult.Solved)
            val solved = res as MathEngineResult.Solved
            assertTrue("Verification failed for '${g.expr}'", solved.verification.passed)
            val r = (solved.value as SolvedValue.ExactRational).value
            val actual = BigDecimal(r.num).divide(BigDecimal(r.den), mc)
            val diff = actual.subtract(g.expected, mc).abs()
            assertTrue(
                "Mismatch for '${g.expr}': engine=$r ($actual), expected=${g.expected}, diff=$diff",
                diff <= tolerance,
            )
            verified++
        }
        assertTrue("Expected at least 200 verified random expressions, got $verified", verified == 200)
    }

    private fun genExpr(rng: Random, depth: Int): Generated? {
        if (depth >= 3 || (depth > 0 && rng.nextInt(10) < 4)) {
            return if (rng.nextBoolean()) {
                val n = rng.nextInt(41) - 20
                val expr = if (n < 0) "($n)" else "$n"
                Generated(expr, BigDecimal(n))
            } else {
                val whole = rng.nextInt(20)
                val frac = rng.nextInt(9) + 1
                val s = "$whole.$frac"
                Generated(s, BigDecimal(s))
            }
        }
        val left = genExpr(rng, depth + 1) ?: return null
        val right = genExpr(rng, depth + 1) ?: return null
        val op = rng.nextInt(4)
        return when (op) {
            0 -> Generated("(${left.expr} + ${right.expr})", left.expected.add(right.expected, mc))
            1 -> Generated("(${left.expr} - ${right.expr})", left.expected.subtract(right.expected, mc))
            2 -> Generated("(${left.expr} * ${right.expr})", left.expected.multiply(right.expected, mc))
            else -> {
                if (right.expected.abs() < BigDecimal("1e-6")) return null
                Generated("(${left.expr} / ${right.expr})", left.expected.divide(right.expected, mc))
            }
        }
    }
}
