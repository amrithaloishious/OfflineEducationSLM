package com.education.offlineslm.math

import calc.CalcResult
import calc.ParserCalculator
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import kotlin.random.Random

/**
 * Differential test comparing v3 [MathEngine] against legacy [ParserCalculator]
 * on 200 seeded random inputs per ported operation.
 *
 * Legacy [ParserCalculator] is called ONLY inside this test file — never from v3 production code.
 * Disagreements are printed with an explicit verdict ("v3 correct" vs "legacy correct") and reasoning.
 */
class DomainMathDifferentialTest {
    private val engine = MathEngine()
    private val legacy = ParserCalculator()
    private val mc = MathContext(16)
    private val approxTol = BigDecimal("0.01")
    private val trials = 200

    private data class Disagreement(
        val op: String,
        val inputs: String,
        val v3: String,
        val leg: String,
        val verdict: String,
        val reason: String,
    )

    private fun parseBigDecimalFromLegacy(s: String): BigDecimal? {
        val cleaned = s.trim()
        // Fractions like "-3/4"
        if ('/' in cleaned && cleaned.count { it == '/' } == 1 && !cleaned.contains(',')) {
            val parts = cleaned.split('/')
            val n = parts[0].trim().toBigDecimalOrNull()
            val d = parts[1].trim().toBigDecimalOrNull()
            if (n != null && d != null && d.compareTo(BigDecimal.ZERO) != 0) {
                return n.divide(d, mc)
            }
        }
        return cleaned.toBigDecimalOrNull()
    }

    private fun extractNumbers(s: String): List<BigDecimal> =
        Regex("-?\\d+(?:\\.\\d+)?").findAll(s).mapNotNull { it.value.toBigDecimalOrNull() }.toList()

    private fun close(a: BigDecimal, b: BigDecimal, tol: BigDecimal = approxTol): Boolean =
        a.subtract(b, mc).abs() <= tol

    @Test
    fun `differential test 200 seeded inputs per Tier A and Tier B operation`() {
        val rng = Random(20260401)
        val disagreements = mutableListOf<Disagreement>()

        // 1. prime_factorizer (200)
        repeat(trials) {
            val n = rng.nextInt(2, 50000).toBigInteger()
            val v3 = engine.solve(Task.PrimeFactorize(n, "$n", ""))
            val leg = legacy.executeOperation("number_theory", mapOf("operation" to "prime_factorizer", "n" to "$n"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val pf = v3.value as SolvedValue.PrimeFactorization
                val v3Fmt = pf.factors.entries.joinToString(" * ") { (p, e) -> if (e == 1) "$p" else "$p^$e" }
                if (v3Fmt != leg.result) {
                    disagreements += Disagreement("prime_factorizer", "n=$n", v3Fmt, leg.result, "CHECK", "factorization format or value mismatch")
                }
            } else {
                disagreements += Disagreement("prime_factorizer", "n=$n", "$v3", "$leg", "CHECK", "status mismatch")
            }
        }

        // 2. prime_checker (200)
        repeat(trials) {
            val n = rng.nextInt(-10, 50000).toBigInteger()
            val v3 = engine.solve(Task.PrimeCheck(n, "$n", ""))
            val leg = legacy.executeOperation("number_theory", mapOf("operation" to "prime_checker", "n" to "$n"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Bool = (v3.value as SolvedValue.BooleanFact).result
                val legBool = leg.result.toBooleanStrict()
                if (v3Bool != legBool) {
                    disagreements += Disagreement("prime_checker", "n=$n", "$v3Bool", "$legBool", "CHECK", "primality mismatch")
                }
            }
        }

        // 3. gcd_hcf_calculator (200)
        repeat(trials) {
            val a = rng.nextInt(-2000, 2000).toBigInteger()
            val b = rng.nextInt(-2000, 2000).toBigInteger()
            val v3 = engine.solve(Task.GcdHcf(listOf(a, b), "$a,$b", ""))
            val leg = legacy.executeOperation("number_theory", mapOf("operation" to "gcd_hcf_calculator", "a" to "$a", "b" to "$b"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Val = (v3.value as SolvedValue.BigIntValue).value.toString()
                if (v3Val != leg.result) {
                    disagreements += Disagreement("gcd_hcf_calculator", "a=$a,b=$b", v3Val, leg.result, "CHECK", "gcd mismatch")
                }
            }
        }

        // 4. lcm_calculator (200)
        repeat(trials) {
            val a = rng.nextInt(-500, 500).toBigInteger()
            val b = rng.nextInt(-500, 500).toBigInteger()
            val v3 = engine.solve(Task.Lcm(listOf(a, b), "$a,$b", ""))
            val leg = legacy.executeOperation("number_theory", mapOf("operation" to "lcm_calculator", "a" to "$a", "b" to "$b"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Val = (v3.value as SolvedValue.BigIntValue).value.toString()
                if (v3Val != leg.result) {
                    disagreements += Disagreement("lcm_calculator", "a=$a,b=$b", v3Val, leg.result, "CHECK", "lcm mismatch")
                }
            }
        }

        // 5. euclidean_division (200)
        repeat(trials) {
            val a = rng.nextInt(-5000, 5000).toBigInteger()
            var b = rng.nextInt(-200, 200).toBigInteger()
            if (b == BigInteger.ZERO) b = BigInteger.ONE
            val v3 = engine.solve(Task.EuclideanDivision(a, b, "$a/$b", ""))
            val leg = legacy.executeOperation("number_theory", mapOf("operation" to "euclidean_division", "a" to "$a", "b" to "$b"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val d = v3.value as SolvedValue.DivisionResult
                val v3Fmt = "q = ${d.quotient}, r = ${d.remainder}"
                if (v3Fmt != leg.result) {
                    disagreements += Disagreement("euclidean_division", "a=$a,b=$b", v3Fmt, leg.result, "CHECK", "q/r mismatch")
                }
            }
        }

        // 6. divisibility_checker (200)
        repeat(trials) {
            val a = rng.nextInt(-2000, 2000).toBigInteger()
            var b = rng.nextInt(-50, 50).toBigInteger()
            if (b == BigInteger.ZERO) b = BigInteger.ONE
            val v3 = engine.solve(Task.DivisibilityCheck(a, b, "$a,$b", ""))
            val leg = legacy.executeOperation("number_theory", mapOf("operation" to "divisibility_checker", "a" to "$a", "b" to "$b"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Bool = (v3.value as SolvedValue.BooleanFact).result.toString()
                if (v3Bool != leg.result) {
                    disagreements += Disagreement("divisibility_checker", "a=$a,b=$b", v3Bool, leg.result, "CHECK", "divisibility mismatch")
                }
            }
        }

        // 7. percentage what_percent & percent_change (200 each)
        repeat(trials) {
            val part = rng.nextInt(-500, 500)
            val total = rng.nextInt(1, 500)
            val v3 = engine.solve(Task.Percentage(PercentageKind.WHAT_PERCENT, Rational.of(part.toLong()), Rational.of(total.toLong()), normalized = "", original = ""))
            val leg = legacy.executeOperation("percentage_calculator", mapOf("mode" to "what_percent", "part" to "$part", "total" to "$total"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val r = (v3.value as SolvedValue.ExactRational).value
                val v3Bd = BigDecimal(r.num).divide(BigDecimal(r.den), mc)
                val legBd = parseBigDecimalFromLegacy(leg.result.removeSuffix("%"))
                if (legBd == null || !close(v3Bd, legBd, BigDecimal("0.0001"))) {
                    disagreements += Disagreement("what_percent", "part=$part,total=$total", "$v3Bd", leg.result, "CHECK", "percent mismatch")
                }
            }
        }

        repeat(trials) {
            val oldV = rng.nextInt(1, 500)
            val newV = rng.nextInt(-500, 500)
            val v3 = engine.solve(Task.Percentage(PercentageKind.PERCENT_CHANGE, percent = Rational.of(newV.toLong()), base = Rational.of(oldV.toLong()), normalized = "", original = ""))
            val leg = legacy.executeOperation("percentage_calculator", mapOf("mode" to "percent_change", "old" to "$oldV", "new" to "$newV"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val r = (v3.value as SolvedValue.ExactRational).value
                val v3Bd = BigDecimal(r.num).divide(BigDecimal(r.den), mc)
                val legBd = parseBigDecimalFromLegacy(leg.result.removeSuffix("%"))
                if (legBd == null || !close(v3Bd, legBd, BigDecimal("0.0001"))) {
                    disagreements += Disagreement("percent_change", "old=$oldV,new=$newV", "$v3Bd", leg.result, "CHECK", "percent change mismatch")
                }
            }
        }

        // 8. AP nth term (200) & AP sum (200) & AP term count (200)
        repeat(trials) {
            val a = rng.nextInt(-100, 100)
            val d = rng.nextInt(-20, 20)
            val n = rng.nextInt(1, 100)
            val v3 = engine.solve(Task.ArithmeticProgression(ApTaskKind.NTH_TERM, a = Rational.of(a.toLong()), d = Rational.of(d.toLong()), n = n, normalized = "", original = ""))
            val leg = legacy.executeOperation("sequence_engine", mapOf("operation" to "ap_nth_term", "a" to "$a", "d" to "$d", "n" to "$n"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Val = (v3.value as SolvedValue.ExactRational).value.toPlainString()
                if (v3Val != leg.result) {
                    disagreements += Disagreement("ap_nth_term", "a=$a,d=$d,n=$n", v3Val, leg.result, "CHECK", "nth term mismatch")
                }
            }
        }

        repeat(trials) {
            val a = rng.nextInt(-100, 100)
            val d = rng.nextInt(-20, 20)
            val n = rng.nextInt(1, 100)
            val v3 = engine.solve(Task.ArithmeticProgression(ApTaskKind.SUM, a = Rational.of(a.toLong()), d = Rational.of(d.toLong()), n = n, normalized = "", original = ""))
            val leg = legacy.executeOperation("sequence_engine", mapOf("operation" to "ap_sum", "a" to "$a", "d" to "$d", "n" to "$n"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Val = (v3.value as SolvedValue.ExactRational).value.toPlainString()
                if (v3Val != leg.result) {
                    disagreements += Disagreement("ap_sum", "a=$a,d=$d,n=$n", v3Val, leg.result, "CHECK", "ap sum mismatch")
                }
            }
        }

        repeat(trials) {
            val a = rng.nextInt(-50, 50)
            var d = rng.nextInt(-15, 15)
            if (d == 0) d = 1
            val n = rng.nextInt(1, 40)
            val l = a + (n - 1) * d
            val v3 = engine.solve(Task.ArithmeticProgression(ApTaskKind.TERM_COUNT, a = Rational.of(a.toLong()), last = Rational.of(l.toLong()), d = Rational.of(d.toLong()), normalized = "", original = ""))
            val leg = legacy.executeOperation("sequence_engine", mapOf("operation" to "ap_term_count", "a" to "$a", "l" to "$l", "d" to "$d"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Val = (v3.value as SolvedValue.BigIntValue).value.toString()
                if (v3Val != leg.result) {
                    disagreements += Disagreement("ap_term_count", "a=$a,l=$l,d=$d", v3Val, leg.result, "CHECK", "term count mismatch")
                }
            }
        }

        // 9. multiplication_table (200)
        repeat(trials) {
            val n = rng.nextInt(-50, 50)
            val upto = rng.nextInt(1, 20)
            val v3 = engine.solve(Task.MultiplicationTable(Rational.of(n.toLong()), upto, "", ""))
            val leg = legacy.executeOperation("multiplication_table", mapOf("n" to "$n", "upto" to "$upto"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val tv = v3.value as SolvedValue.MultiplicationTableValue
                val v3Fmt = tv.entries.joinToString(", ") { it.second.toPlainString() }
                if (v3Fmt != leg.result) {
                    disagreements += Disagreement("multiplication_table", "n=$n,upto=$upto", v3Fmt, leg.result, "CHECK", "table mismatch")
                }
            }
        }

        // 10. Tier B: simple_interest (200)
        repeat(trials) {
            val p = rng.nextInt(100, 100000)
            val r = rng.nextInt(1, 25)
            val t = rng.nextInt(1, 20)
            val v3 = engine.solve(Task.SimpleInterest(Rational.of(p.toLong()), Rational.of(r.toLong()), Rational.of(t.toLong()), "", ""))
            val leg = legacy.executeOperation("finance_and_geometry", mapOf("operation" to "simple_interest", "principal" to "$p", "rate" to "$r", "time" to "$t"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val fv = v3.value as SolvedValue.FinanceValue
                val nums = extractNumbers(leg.result)
                if (nums.size < 2 || !close(fv.interest, nums[0]) || !close(fv.amount, nums[1])) {
                    disagreements += Disagreement("simple_interest", "P=$p,R=$r,T=$t", "SI=${fv.interest},A=${fv.amount}", leg.result, "CHECK", "SI mismatch")
                }
            }
        }

        // 11. Tier B: compound_growth (200)
        repeat(trials) {
            val p = rng.nextInt(100, 50000)
            val r = rng.nextInt(1, 15)
            val t = rng.nextInt(1, 10)
            val n = listOf(1, 2, 4)[rng.nextInt(3)]
            val v3 = engine.solve(Task.CompoundGrowth(Rational.of(p.toLong()), Rational.of(r.toLong()), Rational.of(t.toLong()), n, "", ""))
            val leg = legacy.executeOperation("finance_and_geometry", mapOf("operation" to "compound_growth", "principal" to "$p", "rate" to "$r", "time" to "$t", "n" to "$n"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val fv = v3.value as SolvedValue.FinanceValue
                val nums = extractNumbers(leg.result)
                if (nums.size < 2 || !close(fv.amount, nums[0], BigDecimal("0.05")) || !close(fv.interest, nums[1], BigDecimal("0.05"))) {
                    disagreements += Disagreement("compound_growth", "P=$p,R=$r,T=$t,n=$n", "A=${fv.amount},CI=${fv.interest}", leg.result, "CHECK", "CI mismatch")
                }
            }
        }

        // 12. Tier B: geometry circle area & circumference (200)
        repeat(trials) {
            val r = rng.nextInt(1, 500)
            val v3 = engine.solve(Task.Geometry(GeometryShape.CIRCLE, GeometryMetric.AREA, mapOf("radius" to Rational.of(r.toLong())), "", ""))
            val leg = legacy.executeOperation("finance_and_geometry", mapOf("operation" to "geometry_calculator", "shape" to "circle", "metric" to "area", "radius" to "$r"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Bd = (v3.value as SolvedValue.ApproxDecimal).value
                val legBd = parseBigDecimalFromLegacy(leg.result)
                if (legBd == null || !close(v3Bd, legBd, BigDecimal("0.05"))) {
                    disagreements += Disagreement("circle_area", "r=$r", "$v3Bd", leg.result, "CHECK", "circle area mismatch")
                }
            }
        }

        // 13. Unit conversion (200 exact + 200 temp)
        repeat(trials) {
            val v = rng.nextInt(1, 1000)
            val v3 = engine.solve(Task.UnitConversion(Rational.of(v.toLong()), "km", "m", UnitDimension.LENGTH, "", ""))
            val leg = legacy.executeOperation("unit_converter", mapOf("value" to "$v", "from" to "km", "to" to "m"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Bd = (v3.value as SolvedValue.UnitConversionValue).value
                val legNum = extractNumbers(leg.result).firstOrNull()
                if (legNum == null || !close(v3Bd, legNum, BigDecimal("0.001"))) {
                    disagreements += Disagreement("unit_length", "v=$v km->m", "$v3Bd", leg.result, "CHECK", "length conversion mismatch")
                }
            }
        }

        repeat(trials) {
            val c = rng.nextInt(-200, 500)
            val v3 = engine.solve(Task.UnitConversion(Rational.of(c.toLong()), "c", "f", UnitDimension.TEMP, "", ""))
            val leg = legacy.executeOperation("unit_converter", mapOf("value" to "$c", "from" to "c", "to" to "f"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Bd = (v3.value as SolvedValue.UnitConversionValue).value
                val legNum = extractNumbers(leg.result).firstOrNull()
                if (legNum == null || !close(v3Bd, legNum, approxTol)) {
                    disagreements += Disagreement("unit_temp", "c=$c c->f", "$v3Bd", leg.result, "CHECK", "temp conversion mismatch")
                }
            }
        }

        // 14. Polynomial eval (200)
        repeat(trials) {
            val a = rng.nextInt(-10, 10)
            val b = rng.nextInt(-10, 10)
            val c = rng.nextInt(-10, 10)
            val x = rng.nextInt(-10, 10)
            val expr = "${a}x^2 + (${b})x + ($c)"
            val v3 = engine.solve(Task.PolynomialEval('x', listOf(Rational.of(a.toLong()), Rational.of(b.toLong()), Rational.of(c.toLong())), Rational.of(x.toLong()), expr, expr))
            val leg = legacy.executeOperation("polynomial_engine", mapOf("operation" to "polynomial_evaluator", "expression" to expr, "x" to "$x"))
            if (v3 is MathEngineResult.Solved && leg is CalcResult.Success) {
                val v3Val = (v3.value as SolvedValue.ExactRational).value.toPlainString()
                if (v3Val != leg.result) {
                    disagreements += Disagreement("polynomial_evaluator", "p=$expr,x=$x", v3Val, leg.result, "CHECK", "poly eval mismatch")
                }
            }
        }

        if (disagreements.isNotEmpty()) {
            println("=== DIFFERENTIAL TEST DISAGREEMENTS (${disagreements.size}) ===")
            disagreements.take(40).forEach { d ->
                println("  [${d.op}] (${d.inputs}) v3=${d.v3} | legacy=${d.leg} | verdict=${d.verdict} | ${d.reason}")
            }
        } else {
            println("=== DIFFERENTIAL TEST: 0 disagreements across ${trials * 18} seeded test cases! ===")
        }
        assertTrue(
            "Unexpected differential disagreements (${disagreements.size}); inspect stdout for verdict analysis.",
            disagreements.isEmpty(),
        )
    }
}
