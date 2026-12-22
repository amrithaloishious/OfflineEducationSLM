package com.education.offlineslm.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MathEngineNegativeTest {
    private val engine = MathEngine()

    private fun expectUnsupported(input: String, expectedReason: UnsupportedReason? = null) {
        val res = engine.solveText(input)
        assertTrue("Expected Unsupported for '$input', got $res", res is MathEngineResult.Unsupported)
        if (expectedReason != null) {
            assertEquals("Wrong reason for '$input'", expectedReason, (res as MathEngineResult.Unsupported).reason)
        }
    }

    @Test
    fun `unparsable and empty inputs are rejected`() {
        expectUnsupported("", UnsupportedReason.EMPTY)
        expectUnsupported("   ", UnsupportedReason.EMPTY)
        expectUnsupported("3 + * 4")
        expectUnsupported("(2 + 3")
        expectUnsupported("2 + 3)")
        expectUnsupported("2 3")
        expectUnsupported("x^2 +")
    }

    @Test
    fun `ambiguous inputs are rejected`() {
        expectUnsupported("x = y = 1", UnsupportedReason.AMBIGUOUS)
        expectUnsupported("x + y = 5, x + y = 5", UnsupportedReason.NO_UNIQUE_SOLUTION)
        expectUnsupported("x + y = 5, 2x + 2y = 12", UnsupportedReason.NO_UNIQUE_SOLUTION)
    }

    @Test
    fun `out of scope math types are rejected without guessing`() {
        expectUnsupported("sin(30)")
        expectUnsupported("cos(60)")
        expectUnsupported("log(100)")
        expectUnsupported("5!")
        expectUnsupported("x + y = 5")
        expectUnsupported("sqrt(2) + 1")
        expectUnsupported("roots of x^4 - 1")
        expectUnsupported("find the derivative of x^2")
    }

    @Test
    fun `injected solver bug in arithmetic is caught by verifier`() {
        val buggy = MathEngine(
            solver = MathSolver(
                faultInjector = SolverFaultInjector { _, v ->
                    if (v is SolvedValue.ExactRational) SolvedValue.ExactRational(v.value + Rational.ONE) else v
                }
            )
        )
        val res = buggy.solveText("12 * 13 + 7")
        assertTrue(res is MathEngineResult.Unsupported)
        val u = res as MathEngineResult.Unsupported
        assertEquals(UnsupportedReason.VERIFICATION_FAILED, u.reason)
        assertFalse(u.verification!!.passed)
    }

    @Test
    fun `injected solver bug in linear equation is caught by verifier`() {
        val buggy = MathEngine(
            solver = MathSolver(
                faultInjector = SolverFaultInjector { _, v ->
                    if (v is SolvedValue.LinearSolution) v.copy(value = v.value + Rational.ONE) else v
                }
            )
        )
        val res = buggy.solveText("3x + 8 = 23")
        assertTrue(res is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.VERIFICATION_FAILED, (res as MathEngineResult.Unsupported).reason)
    }

    @Test
    fun `injected solver bug in linear system is caught by verifier`() {
        val buggy = MathEngine(
            solver = MathSolver(
                faultInjector = SolverFaultInjector { _, v ->
                    if (v is SolvedValue.SystemSolution) v.copy(val1 = v.val1 + Rational.ONE) else v
                }
            )
        )
        val res = buggy.solveText("x + 2y = 12, 4x + 3y = 8")
        assertTrue(res is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.VERIFICATION_FAILED, (res as MathEngineResult.Unsupported).reason)
    }

    @Test
    fun `injected solver bug in quadratic surd roots is caught by vieta verifier`() {
        val buggy = MathEngine(
            solver = MathSolver(
                faultInjector = SolverFaultInjector { _, v ->
                    if (v is SolvedValue.QuadraticRoots) {
                        v.copy(root1 = v.root1.copy(rational = v.root1.rational + Rational.ONE))
                    } else v
                }
            )
        )
        val res = buggy.solveText("roots of x^2 - 2x - 1")
        assertTrue(res is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.VERIFICATION_FAILED, (res as MathEngineResult.Unsupported).reason)
    }

    @Test
    fun `injected solver bug in factorisation is caught by expand and compare verifier`() {
        val buggy = MathEngine(
            solver = MathSolver(
                faultInjector = SolverFaultInjector { _, v ->
                    if (v is SolvedValue.FactoredPolynomial) {
                        v.copy(leadingScale = v.leadingScale + Rational.ONE)
                    } else v
                }
            )
        )
        val res = buggy.solveText("factorise x^2 - 5x + 6")
        assertTrue(res is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.VERIFICATION_FAILED, (res as MathEngineResult.Unsupported).reason)
    }
}
