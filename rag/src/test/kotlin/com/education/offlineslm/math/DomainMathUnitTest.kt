package com.education.offlineslm.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.Paths

class DomainMathUnitTest {
    private val engine = MathEngine()

    private fun expectSolved(input: String): MathEngineResult.Solved {
        val res = engine.solveText(input)
        assertTrue("Expected Solved for '$input', got $res", res is MathEngineResult.Solved)
        val solved = res as MathEngineResult.Solved
        assertTrue("Verification must pass for '$input': ${solved.verification}", solved.verification.passed)
        return solved
    }

    private fun expectUnsupported(input: String, expectedReason: UnsupportedReason? = null) {
        val res = engine.solveText(input)
        assertTrue("Expected Unsupported for '$input', got $res", res is MathEngineResult.Unsupported)
        if (expectedReason != null) {
            assertEquals("Wrong reason for '$input'", expectedReason, (res as MathEngineResult.Unsupported).reason)
        }
    }

    // ---- Architectural invariant tests ----

    @Test
    fun `v3 pipeline and math production code has zero ParserCalculator or android imports`() {
        var dir = Paths.get("").toAbsolutePath()
        while (!Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.parent ?: error("Repo root not found")
        }
        val pkgDir = dir.resolve("rag/src/main/kotlin/com/education/offlineslm")
        val offenders = mutableListOf<String>()
        Files.walk(pkgDir).use { stream ->
            stream.filter { it.toString().endsWith(".kt") }.forEach { file ->
                val text = Files.readString(file)
                val codeOnly = text
                    .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
                    .replace(Regex("//.*"), "")
                if (Regex("\\bimport\\s+calc\\.ParserCalculator\\b|\\bParserCalculator\\.").containsMatchIn(codeOnly)) {
                    offenders += "ParserCalculator reference in ${file.fileName}"
                }
                if (Regex("\\bimport\\s+android\\.").containsMatchIn(codeOnly)) {
                    offenders += "Android import in ${file.fileName}"
                }
            }
        }
        assertTrue("Forbidden references found: $offenders", offenders.isEmpty())
    }

    // ---- Tier A: Number Theory (EN + TA + edge cases + limits) ----

    @Test
    fun `prime factorisation EN TA and Tamil digits`() {
        val en = expectSolved("prime factorisation of 84")
        assertFalse(en.isApproximate)
        assertEquals(mapOf(2.toBigInteger() to 2, 3.toBigInteger() to 1, 7.toBigInteger() to 1), (en.value as SolvedValue.PrimeFactorization).factors)

        val ta = expectSolved("பகாக் காரணிப்படுத்துக 84")
        assertEquals((en.value as SolvedValue.PrimeFactorization).factors, (ta.value as SolvedValue.PrimeFactorization).factors)

        val taDigits = expectSolved("பகாக் காரணிப்படுத்துக ௮௪")
        assertEquals((en.value as SolvedValue.PrimeFactorization).factors, (taDigits.value as SolvedValue.PrimeFactorization).factors)

        expectUnsupported("prime factorisation of 0")
        expectUnsupported("prime factorisation of 1")
        expectUnsupported("prime factorisation of -12")
    }

    @Test
    fun `prime check edge cases`() {
        assertFalse((expectSolved("is 0 prime").value as SolvedValue.BooleanFact).result)
        assertFalse((expectSolved("is 1 prime").value as SolvedValue.BooleanFact).result)
        assertFalse((expectSolved("is -7 prime").value as SolvedValue.BooleanFact).result)
        assertTrue((expectSolved("is 2 prime").value as SolvedValue.BooleanFact).result)
        assertTrue((expectSolved("is 97 prime").value as SolvedValue.BooleanFact).result)
        assertFalse((expectSolved("is 91 prime").value as SolvedValue.BooleanFact).result)
    }

    @Test
    fun `gcd hcf and lcm EN TA and zero edge cases`() {
        val g = expectSolved("What is the HCF of 12 and 18?")
        assertEquals(BigInteger.valueOf(6), (g.value as SolvedValue.BigIntValue).value)

        val gTa = expectSolved("12 மற்றும் 18 இன் மீப்பெரு பொதுக் காரணி")
        assertEquals(BigInteger.valueOf(6), (gTa.value as SolvedValue.BigIntValue).value)

        val gTaDigits = expectSolved("௧௨ மற்றும் ௧௮ இன் மீ.பொ.கா")
        assertEquals(BigInteger.valueOf(6), (gTaDigits.value as SolvedValue.BigIntValue).value)

        val l = expectSolved("LCM of 12 and 18")
        assertEquals(BigInteger.valueOf(36), (l.value as SolvedValue.BigIntValue).value)

        val lTa = expectSolved("12 மற்றும் 18 இன் மீச்சிறு பொது மடங்கு")
        assertEquals(BigInteger.valueOf(36), (lTa.value as SolvedValue.BigIntValue).value)

        val both = expectSolved("Find the HCF and LCM of 12, 18 and 24")
        val bv = both.value as SolvedValue.GcdAndLcmValue
        assertEquals(BigInteger.valueOf(6), bv.gcd)
        assertEquals(BigInteger.valueOf(72), bv.lcm)

        // Zero edge cases
        assertEquals(BigInteger.valueOf(5), (expectSolved("HCF of 0 and 5").value as SolvedValue.BigIntValue).value)
        assertEquals(BigInteger.ZERO, (expectSolved("LCM of 0 and 5").value as SolvedValue.BigIntValue).value)
    }

    @Test
    fun `euclidean division and divisibility including negatives and div by zero`() {
        val d1 = expectSolved("divide -7 by 3").value as SolvedValue.DivisionResult
        assertEquals(BigInteger.valueOf(-3), d1.quotient)
        assertEquals(BigInteger.valueOf(2), d1.remainder)
        expectUnsupported("divide 10 by 0")

        assertTrue((expectSolved("is 84 divisible by 7").value as SolvedValue.BooleanFact).result)
        assertFalse((expectSolved("is 85 divisible by 7").value as SolvedValue.BooleanFact).result)
        assertTrue((expectSolved("is 0 divisible by 5").value as SolvedValue.BooleanFact).result)
        expectUnsupported("is 5 divisible by 0")
    }

    // ---- Tier A: Percentage variants ----

    @Test
    fun `percentage variants what percent and percent change`() {
        val wp = expectSolved("what percent of 80 is 20")
        assertEquals(Rational.of(25), (wp.value as SolvedValue.ExactRational).value)

        val pc = expectSolved("percent change from 50 to 60")
        assertEquals(Rational.of(20), (pc.value as SolvedValue.ExactRational).value)

        expectUnsupported("what percent of 0 is 5")
        expectUnsupported("percent change from 0 to 10")
    }

    // ---- Tier A: Polynomials & Vieta ----

    @Test
    fun `polynomial eval binary and Vieta`() {
        val ev = expectSolved("evaluate p(x) = x^2 - 3x + 2 at x = 4")
        assertEquals(Rational.of(6), (ev.value as SolvedValue.ExactRational).value)

        val sum = expectSolved("add polynomials (x^2 + 2x + 1) and (3x - 4)")
        assertEquals(listOf(Rational.ONE, Rational.of(5), Rational.of(-3)), (sum.value as SolvedValue.PolynomialValue).coeffsDesc)

        val vieta = expectSolved("If α and β are zeroes of x² - 6x + 8, find α² + β².")
        assertEquals(Rational.of(20), (vieta.value as SolvedValue.VietaRelations).sumOfSquares)

        val c = expectSolved("Find a quadratic polynomial whose zeroes are 3 and -5.")
        assertEquals(listOf(Rational.ONE, Rational.of(2), Rational.of(-15)), (c.value as SolvedValue.PolynomialValue).coeffsDesc)
    }

    // ---- Tier A: AP & Multiplication Table ----

    @Test
    fun `arithmetic progression edge cases including d=0 and negative terms`() {
        assertTrue((expectSolved("is 2, 5, 8, 11 an AP").value as SolvedValue.BooleanFact).result)
        assertFalse((expectSolved("is 2, 5, 9 an AP").value as SolvedValue.BooleanFact).result)

        val nth = expectSolved("Find the 10th term of the AP 2, 5, 8")
        assertEquals(Rational.of(29), (nth.value as SolvedValue.ExactRational).value)

        val d0 = expectSolved("given a = 7, d = 0, n = 100, find a_n")
        assertEquals(Rational.of(7), (d0.value as SolvedValue.ExactRational).value)

        val s = expectSolved("Find the sum: 12 + 16 + 20 + ... + 100")
        assertEquals(Rational.of(1288), (s.value as SolvedValue.ExactRational).value)

        val table = expectSolved("table of 7 up to 5").value as SolvedValue.MultiplicationTableValue
        assertEquals(listOf(7, 14, 21, 28, 35).map { Rational.of(it.toLong()) }, table.entries.map { it.second })
    }

    // ---- Tier A: Exact Powers/Roots, Geometry & Units ----

    @Test
    fun `exact power root geometry and units are not approximate`() {
        val cbrt = expectSolved("cube root of 27")
        assertFalse(cbrt.isApproximate)
        assertEquals(Rational.of(3), (cbrt.value as SolvedValue.ExactRational).value)

        val rect = expectSolved("area of rectangle length = 6 width = 4")
        assertFalse(rect.isApproximate)
        assertEquals(Rational.of(24), (rect.value as SolvedValue.ExactRational).value)

        val km = expectSolved("5 km to m")
        assertFalse(km.isApproximate)
        assertEquals(Rational.of(5000), (km.value as SolvedValue.UnitConversionValue).exactRational)
    }

    // ---- Tier B: Approximate results ----

    @Test
    fun `tier B finance pi geometry and temp conversions set isApproximate and say approximately`() {
        val si = expectSolved("simple interest on 1000 at 5% for 2 years")
        assertTrue(si.isApproximate)
        assertTrue(si.answerText.contains("approximately", ignoreCase = true))

        val ci = expectSolved("compound interest on 1000 at 10% for 2 years")
        assertTrue(ci.isApproximate)
        assertTrue(ci.answerText.contains("approximately", ignoreCase = true))

        val circle = expectSolved("area of a circle of radius 7")
        assertTrue(circle.isApproximate)
        assertTrue(circle.answerText.contains("approximately", ignoreCase = true))

        val root = expectSolved("cube root of 10")
        assertTrue(root.isApproximate)
        assertTrue(root.answerText.contains("approximately", ignoreCase = true))

        val tempApprox = expectSolved("100 F to C")
        assertTrue(tempApprox.isApproximate)
        assertTrue(tempApprox.answerText.contains("approximately", ignoreCase = true))

        val tempExact = expectSolved("100 C to F")
        assertFalse(tempExact.isApproximate)
        assertEquals(Rational.of(212), (tempExact.value as SolvedValue.UnitConversionValue).exactRational)
    }

    // ---- Limits ----

    @Test
    fun `huge inputs respect MathLimits`() {
        val tightEngine = MathEngine(
            limits = MathLimits(
                maxDigits = 6,
                maxExponent = 5,
                maxTableRows = 10,
                maxPrimeFactorTrial = 100,
                timeoutMs = 200L,
            )
        )
        assertTrue(tightEngine.solveText("prime factorisation of 10000000") is MathEngineResult.Unsupported)
        assertTrue(tightEngine.solveText("table of 3 up to 20") is MathEngineResult.Unsupported)
        assertTrue(tightEngine.solveText("2^10") is MathEngineResult.Unsupported)
        assertTrue(tightEngine.solveText("HCF of 1234567 and 7654321") is MathEngineResult.Unsupported)
    }
}
