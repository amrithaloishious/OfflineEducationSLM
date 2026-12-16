import calc.CalcErrorKind
import calc.CalcResult
import calc.ParserCalculator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CalculatorTest {
    private val calc = ParserCalculator()

    private fun ok(expr: String): String {
        val r = calc.evaluate(expr)
        assertIs<CalcResult.Success>(r, "expected success for '$expr' but got $r")
        return r.result
    }

    private fun fails(expr: String, kind: CalcErrorKind) {
        val r = calc.evaluate(expr)
        assertIs<CalcResult.Failure>(r, "expected failure for '$expr' but got $r")
        assertEquals(kind, r.kind, "wrong failure kind for '$expr': ${r.message}")
    }

    @Test fun `basic arithmetic and precedence`() {
        assertEquals("14", ok("2 + 3 * 4"))
        assertEquals("20", ok("(2+3)*4"))
        assertEquals("3", ok("10 - 4 - 3"))
        assertEquals("10", ok("100 / 5 / 2"))
        assertEquals("144", ok("12 * (7 + 5)"))
        assertEquals("2", ok("0.5 * 4"))
        assertEquals("-0.5", ok("7 - 7.5"))
    }

    @Test fun `decimals are exact`() {
        assertEquals("0.3", ok("0.1 + 0.2"))
        assertEquals("2.5", ok("10/4"))
        assertEquals("0.3333333333", ok("1/3"))
    }

    @Test fun `powers`() {
        assertEquals("1024", ok("2^10"))
        assertEquals("8", ok("2**3"))
        assertEquals("512", ok("2^3^2"))
        assertEquals("-4", ok("-2^2"))
        assertEquals("0.5", ok("2^-1"))
        assertEquals("1.4142135624", ok("2^0.5"))
        assertEquals("9", ok("3²"))
    }

    @Test fun `percentages`() {
        assertEquals("36", ok("15% of 240"))
        assertEquals("36", ok("15 % of 240"))
        assertEquals("0.5", ok("50%"))
        assertEquals("20", ok("200 * 10%"))
    }

    @Test fun `roots`() {
        assertEquals("12", ok("sqrt(144)"))
        assertEquals("12", ok("sqrt 144"))
        assertEquals("12", ok("√144"))
        assertEquals("1.4142135624", ok("sqrt(2)"))
        assertEquals("3", ok("cbrt(27)"))
        assertEquals("-2", ok("cbrt(-8)"))
        assertEquals("0.1", ok("sqrt(0.01)"))
    }

    @Test fun `symbols and number formats`() {
        assertEquals("12", ok("3 × 4"))
        assertEquals("4", ok("8 ÷ 2"))
        assertEquals("12", ok("3 x 4"))
        assertEquals("100001", ok("1,00,000 + 1"))
        assertEquals("1001", ok("1,000 + 1"))
        assertEquals("14", ok("2(3+4)"))
        assertEquals("6", ok("2sqrt(9)"))
        assertEquals("15", ok("௧௨ + ௩")) // Tamil digits 12 + 3
    }

    @Test fun `math errors carry a message`() {
        fails("1/0", CalcErrorKind.MATH)
        fails("sqrt(-4)", CalcErrorKind.MATH)
        fails("0^-1", CalcErrorKind.MATH)
        fails("2^2000", CalcErrorKind.MATH)
        fails("99999^999", CalcErrorKind.MATH)
        fails("(-8)^0.5", CalcErrorKind.MATH)
        assertTrue((calc.evaluate("5/0") as CalcResult.Failure).message.contains("zero", ignoreCase = true))
    }

    @Test fun `syntax errors`() {
        fails("", CalcErrorKind.SYNTAX)
        fails("(1+2", CalcErrorKind.SYNTAX)
        fails("1+2)", CalcErrorKind.SYNTAX)
        fails("2 +", CalcErrorKind.SYNTAX)
        fails("abc", CalcErrorKind.SYNTAX)
        fails("2 3", CalcErrorKind.SYNTAX)
        fails("1..2 + 3", CalcErrorKind.SYNTAX)
        fails("of 5", CalcErrorKind.SYNTAX)
        fails("5 of 3", CalcErrorKind.SYNTAX)
        fails("1 + ".repeat(100) + "1", CalcErrorKind.SYNTAX) // longer than 200 chars
    }

    @Test fun `code is never evaluated`() {
        fails("System.exit(0)", CalcErrorKind.SYNTAX)
        fails("Runtime.getRuntime()", CalcErrorKind.SYNTAX)
        fails("1; drop table chunks", CalcErrorKind.SYNTAX)
    }

    @Test fun `simple unit conversions`() {
        assertEquals("5000 m", ok("5 km to m"))
        assertEquals("2.5 m", ok("250 cm in m"))
        assertEquals("2500 g", ok("2.5 kg to g"))
        assertEquals("0.5 l", ok("500 ml to l"))
        assertEquals("180 min", ok("3 hours to minutes"))
        assertEquals("120 s", ok("2 min to s"))
        assertEquals("212 °F", ok("100°C to °F"))
        assertEquals("0 °C", ok("32 fahrenheit to celsius"))
        assertEquals("273.15 K", ok("0 c to k"))
        fails("5 km to kg", CalcErrorKind.MATH)
    }

    @Test fun `day 4 and day 10 thirty-case calculator acceptance suite`() {
        val cases = listOf(
            "2 + 3" to "5",
            "100 - 37" to "63",
            "12 * 15" to "180",
            "144 / 12" to "12",
            "(8 + 4) * 3" to "36",
            "2 + 3 * 4 - 5" to "9",
            "10 - -5" to "15",
            "0.25 + 0.75" to "1",
            "10 / 4" to "2.5",
            "2^8" to "256",
            "3^4" to "81",
            "2^3^2" to "512",
            "sqrt(81)" to "9",
            "sqrt(225)" to "15",
            "cbrt(64)" to "4",
            "cbrt(-27)" to "-3",
            "20% of 150" to "30",
            "12.5% of 80" to "10",
            "500 * 10%" to "50",
            "2(3 + 4)" to "14",
            "3 × 7 + 1" to "22",
            "48 ÷ 6" to "8",
            "1,000 + 250" to "1250",
            "5² + 12²" to "169",
            "5 km to m" to "5000 m",
            "150 cm to m" to "1.5 m",
            "3 kg to g" to "3000 g",
            "1.5 l to ml" to "1500 ml",
            "2 hours to minutes" to "120 min",
            "100 c to f" to "212 °F",
        )
        assertEquals(30, cases.size)
        for ((expr, expected) in cases) {
            assertEquals(expected, ok(expr), "Failed on case: $expr")
        }
    }

    private fun opOk(operation: String, params: Map<String, String>): CalcResult.Success {
        val r = calc.executeOperation(operation, params)
        assertIs<CalcResult.Success>(r, "expected success for '$operation' with $params but got $r")
        assertTrue(r.trace != null, "expected calculation trace for '$operation'")
        return r
    }

    private fun opFails(operation: String, params: Map<String, String>, kind: CalcErrorKind) {
        val r = calc.executeOperation(operation, params)
        assertIs<CalcResult.Failure>(r, "expected failure for '$operation' with $params but got $r")
        assertEquals(kind, r.kind)
    }

    @Test fun `phase 1 exact rational fractions powers and percentages`() {
        assertEquals("2/3", ok("fraction(1/3 + 1/3)"))
        assertEquals("5/6", opOk("fraction_calculator", mapOf("expression" to "1/2 + 1/3")).result)
        assertEquals("3/10", opOk("fraction_calculator", mapOf("a" to "3/4", "b" to "2/5", "op" to "*")).result)
        assertEquals("2", opOk("power_root_calculator", mapOf("mode" to "nth_root", "value" to "16", "n" to "4")).result)
        assertEquals("25%", opOk("percentage_calculator", mapOf("mode" to "what_percent", "part" to "50", "whole" to "200")).result)
        assertEquals("20%", opOk("percentage_calculator", mapOf("mode" to "percent_change", "old" to "100", "new" to "120")).result)
    }

    @Test fun `phase 2 number theory engine`() {
        assertEquals("2^3 * 3^2 * 5", opOk("prime_factorizer", mapOf("n" to "360")).result)
        assertEquals("true", opOk("prime_checker", mapOf("n" to "97")).result)
        assertEquals("false", opOk("prime_checker", mapOf("n" to "91")).result)
        assertEquals("6", opOk("gcd_hcf_calculator", mapOf("numbers" to "48, 18, 30")).result)
        assertEquals("36", opOk("lcm_calculator", mapOf("numbers" to "12, 18")).result)
        assertEquals("q = 5, r = 2", opOk("euclidean_division", mapOf("a" to "17", "b" to "3")).result)
        assertEquals("true", opOk("divisibility_checker", mapOf("a" to "144", "b" to "12")).result)
        assertEquals("false", opOk("divisibility_checker", mapOf("a" to "145", "b" to "12")).result)
        opFails("prime_factorizer", mapOf("n" to "1"), CalcErrorKind.MATH)
    }

    @Test fun `phase 3 algebra and polynomial engine`() {
        assertEquals("x = 2", opOk("linear_equation_solver", mapOf("a" to "2", "b" to "3", "c" to "7")).result)
        assertEquals("x1 = 3, x2 = 2", opOk("quadratic_equation_solver", mapOf("a" to "1", "b" to "-5", "c" to "6")).result)
        assertEquals("x = 2", opOk("quadratic_equation_solver", mapOf("a" to "1", "b" to "-4", "c" to "4")).result)
        assertEquals("x1 = 0 + 1i, x2 = 0 - 1i", opOk("quadratic_equation_solver", mapOf("a" to "1", "b" to "0", "c" to "1")).result)

        assertEquals("6", opOk("polynomial_evaluator", mapOf("coefficients" to "1, -2, 3", "x" to "3")).result)
        assertEquals("(x - 2)(x - 3)", opOk("polynomial_factorizer", mapOf("coefficients" to "1, -5, 6")).result)
        assertEquals("2, 3", opOk("polynomial_roots", mapOf("coefficients" to "1, -5, 6")).result)
        assertEquals("x^2 - 5x + 6", opOk("polynomial_constructor", mapOf("roots" to "2, 3")).result)
        assertEquals("sum = 5, product = 6", opOk("polynomial_coefficient_relations", mapOf("coefficients" to "1, -5, 6")).result)

        assertEquals("x^2 - 1", opOk("polynomial_operations", mapOf("p" to "1, 0, -1", "q" to "1, -1", "op" to "*").let {
            mapOf("p" to "1, 1", "q" to "1, -1", "op" to "*")
        }).result)
        assertEquals("x - 3", opOk("polynomial_operations", mapOf("p" to "1, -5, 6", "q" to "1, -2", "op" to "divide")).result)
    }

    @Test fun `phase 4 arithmetic progression engine`() {
        assertEquals("true", opOk("ap_validator", mapOf("sequence" to "2, 5, 8, 11")).result)
        assertEquals("false", opOk("ap_validator", mapOf("sequence" to "2, 4, 8")).result)
        assertEquals("3", opOk("ap_common_difference", mapOf("a" to "2", "an" to "14", "n" to "5")).result)
        assertEquals("29", opOk("ap_nth_term", mapOf("a" to "2", "d" to "3", "n" to "10")).result)
        assertEquals("10", opOk("ap_term_position", mapOf("a" to "2", "d" to "3", "value" to "29")).result)
        assertEquals("5, 8, 11", opOk("ap_missing_terms", mapOf("start" to "2", "end" to "14", "count" to "3")).result)
        assertEquals("155", opOk("ap_sum", mapOf("a" to "2", "d" to "3", "n" to "10")).result)
        assertEquals("10", opOk("ap_term_count", mapOf("a" to "2", "l" to "29", "d" to "3")).result)
        opFails("ap_nth_term", mapOf("a" to "2", "d" to "3", "n" to "0"), CalcErrorKind.MATH)
    }

    @Test fun `phase 5 finance geometry and unit converter`() {
        assertEquals("SI = 150, Amount = 1150", opOk("simple_interest", mapOf("principal" to "1000", "rate" to "5", "time" to "3")).result)
        assertEquals("Amount = 1102.5, CI = 102.5", opOk("compound_growth", mapOf("principal" to "1000", "rate" to "5", "time" to "2")).result)
        assertEquals("24", opOk("geometry_calculator", mapOf("shape" to "rectangle", "metric" to "area", "length" to "6", "width" to "4")).result)
        assertEquals("12", opOk("geometry_calculator", mapOf("shape" to "triangle", "metric" to "perimeter", "a" to "3", "b" to "4", "c" to "5")).result)
        assertEquals("54", opOk("geometry_calculator", mapOf("shape" to "cube", "metric" to "surface_area", "side" to "3")).result)
        assertEquals("5000 m", opOk("unit_converter", mapOf("value" to "5", "from" to "km", "to" to "m")).result)
    }

    @Test fun `domain module dispatch and edge cases`() {
        assertEquals("6", opOk("number_theory", mapOf("operation" to "gcd_hcf_calculator", "a" to "48", "b" to "18")).result)
        assertEquals("120", opOk("percentage_calculator", mapOf("mode" to "increase_by", "value" to "100", "percent" to "20")).result)
        assertEquals("80", opOk("percentage_calculator", mapOf("mode" to "decrease_by", "value" to "100", "percent" to "20")).result)
        val cubicVieta = opOk("polynomial_engine", mapOf("operation" to "polynomial_coefficient_relations", "coefficients" to "1, -6, 11, -6"))
        assertEquals("sum = 6, product = 6", cubicVieta.result)
        assertEquals("11", cubicVieta.trace!!.intermediateResults["pairwise_product_sum"])
    }
}
