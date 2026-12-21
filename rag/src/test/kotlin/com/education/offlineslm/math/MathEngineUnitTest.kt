package com.education.offlineslm.math

import com.education.offlineslm.pipeline.Citation
import com.education.offlineslm.pipeline.DeterministicMathEngineStage
import com.education.offlineslm.pipeline.FallbackReason
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.PipelineOutcome
import com.education.offlineslm.pipeline.Route
import com.education.offlineslm.pipeline.SimilarExamplesProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MathEngineUnitTest {
    private val engine = MathEngine()

    private fun expectSolved(input: String, setupLine: String? = null): MathEngineResult.Solved {
        val result = engine.solveText(input, setupLine)
        assertTrue("Expected Solved for '$input', got $result", result is MathEngineResult.Solved)
        val solved = result as MathEngineResult.Solved
        assertTrue("Verification should pass for '$input': ${solved.verification}", solved.verification.passed)
        assertTrue("Steps should not be empty for '$input'", solved.steps.isNotEmpty())
        return solved
    }

    @Test
    fun `arithmetic operators precedence and parentheses`() {
        assertEquals(Rational.of(14), (expectSolved("2 + 3 * 4").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(20), (expectSolved("(2 + 3) * 4").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(16), (expectSolved("2^3 * 2").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(512), (expectSolved("2^3^2").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(7, 2), (expectSolved("2 1/2 + 1").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(14), (expectSolved("sqrt(196)").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(10), (expectSolved("√100").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(3, 4), (expectSolved("1/2 + 1/4").value as SolvedValue.ExactRational).value)
    }

    @Test
    fun `unicode symbols and tamil digits normalize cleanly`() {
        assertEquals(Rational.of(12), (expectSolved("3 × 4").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(5), (expectSolved("20 ÷ 4").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(6), (expectSolved("10 − 4").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(15), (expectSolved("௧௨ + ௩").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(9), (expectSolved("3²").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(8), (expectSolved("2³").value as SolvedValue.ExactRational).value)
    }

    @Test
    fun `percentage tasks`() {
        assertEquals(Rational.of(36), (expectSolved("15% of 240").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(36), (expectSolved("What is 15% of 240?").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(220), (expectSolved("200 + 10%").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(400), (expectSolved("500 - 20%").value as SolvedValue.ExactRational).value)
        assertEquals(Rational.of(1, 4), (expectSolved("25%").value as SolvedValue.ExactRational).value)
    }

    @Test
    fun `linear equations with implicit multiplication fractions and parens`() {
        val s1 = expectSolved("3x + 8 = 22").value as SolvedValue.LinearSolution
        assertEquals('x', s1.variable)
        assertEquals(Rational.of(14, 3), s1.value)

        val s2 = expectSolved("solve for x: 2(x + 1) = 10").value as SolvedValue.LinearSolution
        assertEquals(Rational.of(4), s2.value)

        val s3 = expectSolved("x/2 + 1/3 = 5/6").value as SolvedValue.LinearSolution
        assertEquals(Rational.of(1), s3.value)

        val s4 = expectSolved("5y - 3 = 2y + 9").value as SolvedValue.LinearSolution
        assertEquals('y', s4.variable)
        assertEquals(Rational.of(4), s4.value)
    }

    @Test
    fun `two variable linear systems with comma semicolon and newline`() {
        val cases = listOf(
            "x + 2y = 12, 4x + 3y = 8",
            "x + 2y = 12; 4x + 3y = 8",
            "x + 2y = 12\n4x + 3y = 8",
        )
        for (input in cases) {
            val s = expectSolved(input).value as SolvedValue.SystemSolution
            assertEquals('x', s.var1)
            assertEquals('y', s.var2)
            assertEquals(Rational.of(-4), s.val1)
            assertEquals(Rational.of(8), s.val2)
        }
    }

    @Test
    fun `polynomial quadratics rational surds no real roots and factorise`() {
        val qRat = expectSolved("roots of x^2 - 5x + 6").value as SolvedValue.QuadraticRoots
        assertEquals(Rational.of(1), qRat.discriminant)
        assertEquals(setOf("2", "3"), setOf(qRat.root1.formatExact(), qRat.root2.formatExact()))

        val qSurd = expectSolved("roots of x^2 - 2x - 1")
        assertTrue(qSurd.value is SolvedValue.QuadraticRoots)
        val surdVal = qSurd.value as SolvedValue.QuadraticRoots
        assertEquals(Rational.of(8), surdVal.discriminant)
        assertEquals("vieta_sum_product", qSurd.verification.method)
        assertTrue(qSurd.answerText.contains("√2"))
        assertTrue(qSurd.answerText.contains("≈"))

        val qNoReal = expectSolved("roots of x^2 + 2x + 5")
        assertTrue(qNoReal.value is SolvedValue.NoRealRoots)
        assertEquals(Rational.of(-16), (qNoReal.value as SolvedValue.NoRealRoots).discriminant)
        assertTrue(qNoReal.verbalizedBody.contains("No real roots"))

        val qFac = expectSolved("factorise x^2 - 5x + 6")
        assertTrue(qFac.value is SolvedValue.FactoredPolynomial)
        assertEquals("expand_and_compare", qFac.verification.method)
        assertTrue(qFac.answerText.contains("(x - 2)") && qFac.answerText.contains("(x - 3)"))

        val qDiffSq = expectSolved("factorise (x+1)(x-1)")
        assertTrue(qDiffSq.value is SolvedValue.FactoredPolynomial)
        assertEquals("expand_and_compare", qDiffSq.verification.method)
    }

    @Test
    fun `cubic with rational roots solves and verifies`() {
        val c = expectSolved("roots of x^3 - 6x^2 + 11x - 6")
        assertTrue(c.value is SolvedValue.CubicRoots)
        val roots = (c.value as SolvedValue.CubicRoots).roots.map { it.formatExact() }.toSet()
        assertEquals(setOf("1", "2", "3"), roots)
    }

    @Test
    fun `setupLine is prefixed for word problem reuse`() {
        val solved = expectSolved("3x + 5 = 20", setupLine = "Let x be the cost of one pen")
        assertTrue(solved.verbalizedBody.startsWith("My setup: Let x be the cost of one pen"))
        assertEquals("My setup: Let x be the cost of one pen", solved.verbalizedSteps.first())
    }

    @Test
    fun `fractional answer shows exact reduced fraction and decimal approx`() {
        val solved = expectSolved("1/3")
        assertEquals("Answer: 1/3 (≈ 0.3333)", solved.verbalizedBody)
    }

    @Test
    fun `division by zero and configured limits fail gracefully without crashing`() {
        val divZero = engine.solveText("10 / (5 - 5)")
        assertTrue(divZero is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.DIVISION_BY_ZERO, (divZero as MathEngineResult.Unsupported).reason)

        val tightEngine = MathEngine(
            MathLimits(maxExpressionLength = 10, maxExponent = 5, maxDigits = 8, maxSteps = 2)
        )
        val tooLong = tightEngine.solveText("1 + 2 + 3 + 4 + 5")
        assertTrue(tooLong is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.TOO_LONG, (tooLong as MathEngineResult.Unsupported).reason)

        val bigExp = tightEngine.solveText("2^10")
        assertTrue(bigExp is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.LIMIT_EXCEEDED, (bigExp as MathEngineResult.Unsupported).reason)

        val cappedSteps = tightEngine.solveText("1+1+1+1+1")
        assertTrue(cappedSteps is MathEngineResult.Solved)
        assertTrue((cappedSteps as MathEngineResult.Solved).steps.size <= 2)
    }

    @Test
    fun `timeout limit returns TIMEOUT cleanly`() {
        val zeroTimeout = MathEngine(MathLimits(timeoutMs = 0L))
        val res = zeroTimeout.solveText("2 + 3")
        assertTrue(res is MathEngineResult.Unsupported)
        assertEquals(UnsupportedReason.TIMEOUT, (res as MathEngineResult.Unsupported).reason)
    }

    @Test
    fun `pipeline populates math debug trace and supports similar examples provider on fallback`() {
        val simCitation = Citation.format("Class 10 Math", "Trigonometry", 120)
        val provider = object : SimilarExamplesProvider {
            override fun findSimilar(question: String, limit: Int): List<Citation> = listOf(simCitation)
        }
        val pipeline = Pipeline(
            config = PipelineConfig.DEFAULT,
            similarExamplesProvider = provider,
        )
        val mathPack = PipelineConfig.DEFAULT_MATH_PACK
        val solved = pipeline.run("2x + 4 = 10", mathPack, listOf(mathPack))
        assertEquals(PipelineOutcome.ROUTED, solved.outcome)
        assertEquals(Route.MATH_ENGINE, solved.debugTrace.route)
        assertNull(solved.answerCard.fallbackReason)
        assertEquals("LINEAR_EQUATION", solved.debugTrace.mathTaskType)
        assertEquals("exact_substitution", solved.debugTrace.mathVerificationMethod)
        assertEquals(true, solved.debugTrace.mathVerificationPassed)
        assertNotNull(solved.debugTrace.mathStepCount)
        assertNotNull(solved.debugTrace.mathEngineMs)
        assertTrue(solved.debugTrace.toJson().contains("\"mathVerificationPassed\": true"))

        val unsupportedStage = DeterministicMathEngineStage(engine, provider)
        val stageOut = unsupportedStage.solveWithTrace(
            com.education.offlineslm.pipeline.RouteRequest(
                question = "sin(30)",
                activePack = mathPack,
                installedPacks = listOf(mathPack),
                analysis = com.education.offlineslm.pipeline.QueryAnalysis(
                    scriptSpans = emptyList(),
                    intent = com.education.offlineslm.pipeline.Intent.CALCULATION,
                    intentReason = "test",
                    subjectHints = setOf("math"),
                    hasTamil = false,
                    hasEnglish = true,
                    hasDigits = true,
                    hasMathSymbols = false,
                ),
            )
        )
        assertEquals(FallbackReason.UNSUPPORTED_MATH, stageOut.answerCard.fallbackReason)
        assertEquals(listOf(simCitation), stageOut.answerCard.citations)
    }
}
