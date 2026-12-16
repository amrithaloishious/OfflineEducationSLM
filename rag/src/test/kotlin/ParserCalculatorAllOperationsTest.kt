import calc.CalcResult
import calc.ParserCalculator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Exhaustive 5-problem verification suite for every calculation offered by [ParserCalculator].
 * Each of the 29 operations is tested with 5 distinct problems and verified for exactness,
 * calculation trace presence, and consistency across equivalent formulations.
 */
class ParserCalculatorAllOperationsTest {

    private val calc = ParserCalculator()

    private fun verifyOp(operation: String, params: Map<String, String>, expected: String) {
        val r = calc.executeOperation(operation, params)
        assertIs<CalcResult.Success>(r, "Expected success for $operation($params) but got $r")
        assertTrue(r.trace != null, "Missing trace for $operation($params)")
        assertEquals(expected, r.result, "Mismatch for $operation($params)")
    }

    private fun verifyExpr(expr: String, expected: String) {
        val r = calc.evaluate(expr)
        assertIs<CalcResult.Success>(r, "Expected success for '$expr' but got $r")
        assertTrue(r.trace != null, "Missing trace for '$expr'")
        assertEquals(expected, r.result, "Mismatch for '$expr'")
    }

    @Test
    fun `01 basic_arithmetic - 5 problems`() {
        val cases = listOf(
            mapOf("expression" to "12 + 34") to "46",
            mapOf("expression" to "100 - 37") to "63",
            mapOf("a" to "15", "b" to "4", "op" to "multiply") to "60",
            mapOf("a" to "144", "b" to "12", "op" to "/") to "12",
            mapOf("expression" to "(8 + 4) * 3 - 6 / 2") to "33",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("basic_arithmetic", p, expected) }
    }

    @Test
    fun `02 fraction_calculator - 5 problems`() {
        val cases = listOf(
            mapOf("expression" to "1/3 + 1/3") to "2/3",
            mapOf("expression" to "1/2 + 1/3") to "5/6",
            mapOf("a" to "5/6", "b" to "1/3", "op" to "-") to "1/2",
            mapOf("a" to "3/4", "b" to "2/5", "op" to "multiply") to "3/10",
            mapOf("expression" to "(1/2 + 1/4) / (3/8)") to "2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("fraction_calculator", p, expected) }
        // Equivalent expression form via evaluate("fraction(...)")
        verifyExpr("fraction(1/3 + 1/3)", "2/3")
    }

    @Test
    fun `03 power_root_calculator - 5 problems`() {
        val cases = listOf(
            mapOf("mode" to "power", "base" to "2", "exponent" to "10") to "1024",
            mapOf("mode" to "power", "base" to "5", "exponent" to "-2") to "0.04",
            mapOf("mode" to "sqrt", "value" to "144") to "12",
            mapOf("mode" to "cbrt", "value" to "-27") to "-3",
            mapOf("mode" to "nth_root", "value" to "32", "n" to "5") to "2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("power_root_calculator", p, expected) }
    }

    @Test
    fun `04 percentage_calculator - 5 problems`() {
        val cases = listOf(
            mapOf("mode" to "percent_of", "percent" to "15", "value" to "240") to "36",
            mapOf("mode" to "what_percent", "part" to "45", "whole" to "180") to "25%",
            mapOf("mode" to "percent_change", "old" to "80", "new" to "100") to "25%",
            mapOf("mode" to "increase_by", "value" to "200", "percent" to "15") to "230",
            mapOf("mode" to "decrease_by", "value" to "200", "percent" to "10") to "180",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("percentage_calculator", p, expected) }
    }

    @Test
    fun `05 prime_factorizer - 5 problems`() {
        val cases = listOf(
            mapOf("n" to "12") to "2^2 * 3",
            mapOf("n" to "360") to "2^3 * 3^2 * 5",
            mapOf("n" to "97") to "97",
            mapOf("n" to "1024") to "2^10",
            mapOf("n" to "2310") to "2 * 3 * 5 * 7 * 11",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("prime_factorizer", p, expected) }
    }

    @Test
    fun `06 prime_checker - 5 problems`() {
        val cases = listOf(
            mapOf("n" to "1") to "false",
            mapOf("n" to "2") to "true",
            mapOf("n" to "91") to "false",
            mapOf("n" to "97") to "true",
            mapOf("n" to "997") to "true",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("prime_checker", p, expected) }
    }

    @Test
    fun `07 gcd_hcf_calculator - 5 problems`() {
        val cases = listOf(
            mapOf("numbers" to "48, 18") to "6",
            mapOf("a" to "48", "b" to "18") to "6",
            mapOf("numbers" to "100, 75, 50") to "25",
            mapOf("numbers" to "17, 31") to "1",
            mapOf("numbers" to "0, 15") to "15",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("gcd_hcf_calculator", p, expected) }
    }

    @Test
    fun `08 lcm_calculator - 5 problems`() {
        val cases = listOf(
            mapOf("numbers" to "12, 18") to "36",
            mapOf("a" to "12", "b" to "18") to "36",
            mapOf("numbers" to "4, 6, 8") to "24",
            mapOf("numbers" to "7, 13") to "91",
            mapOf("numbers" to "15, 25, 30") to "150",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("lcm_calculator", p, expected) }
    }

    @Test
    fun `09 euclidean_division - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "17", "b" to "3") to "q = 5, r = 2",
            mapOf("a" to "100", "b" to "10") to "q = 10, r = 0",
            mapOf("a" to "5", "b" to "12") to "q = 0, r = 5",
            mapOf("a" to "-17", "b" to "5") to "q = -4, r = 3",
            mapOf("a" to "123", "b" to "11") to "q = 11, r = 2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("euclidean_division", p, expected) }
    }

    @Test
    fun `10 divisibility_checker - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "144", "b" to "12") to "true",
            mapOf("a" to "145", "b" to "12") to "false",
            mapOf("a" to "0", "b" to "7") to "true",
            mapOf("a" to "-36", "b" to "9") to "true",
            mapOf("a" to "1001", "b" to "11") to "true",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("divisibility_checker", p, expected) }
    }

    @Test
    fun `11 linear_equation_solver - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "2", "b" to "3", "c" to "7") to "x = 2",
            mapOf("a" to "5", "b" to "-15", "c" to "0") to "x = 3",
            mapOf("a" to "3", "b" to "1", "c" to "2") to "x = 1/3",
            mapOf("a" to "-4", "b" to "8", "c" to "0") to "x = 2",
            mapOf("a" to "1/2", "b" to "3/4", "c" to "5/4") to "x = 1",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("linear_equation_solver", p, expected) }
    }

    @Test
    fun `12 quadratic_equation_solver - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "1", "b" to "-5", "c" to "6") to "x1 = 3, x2 = 2",
            mapOf("a" to "1", "b" to "-4", "c" to "4") to "x = 2",
            mapOf("a" to "2", "b" to "-5", "c" to "2") to "x1 = 2, x2 = 1/2",
            mapOf("a" to "1", "b" to "0", "c" to "-9") to "x1 = 3, x2 = -3",
            mapOf("a" to "1", "b" to "0", "c" to "1") to "x1 = 0 + 1i, x2 = 0 - 1i",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("quadratic_equation_solver", p, expected) }
    }

    @Test
    fun `13 polynomial_evaluator - 5 problems`() {
        val cases = listOf(
            mapOf("coefficients" to "1, -2, 3", "x" to "3") to "6",
            mapOf("coefficients" to "2, 0, -4, 1", "x" to "2") to "9",
            mapOf("coefficients" to "1, -5, 6", "x" to "2") to "0",
            mapOf("coefficients" to "3, 2, 1", "x" to "0") to "1",
            mapOf("coefficients" to "1, 0, 0", "x" to "1/2") to "1/4",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("polynomial_evaluator", p, expected) }
    }

    @Test
    fun `14 polynomial_factorizer - 5 problems`() {
        val cases = listOf(
            mapOf("coefficients" to "1, -5, 6") to "(x - 2)(x - 3)",
            mapOf("coefficients" to "1, 0, -9") to "(x - 3)(x + 3)",
            mapOf("coefficients" to "1, -6, 11, -6") to "(x - 1)(x - 2)(x - 3)",
            mapOf("coefficients" to "1, -1, 0") to "x(x - 1)",
            mapOf("coefficients" to "2, -5, 2") to "2(x - 1/2)(x - 2)",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("polynomial_factorizer", p, expected) }
    }

    @Test
    fun `15 polynomial_operations - 5 problems`() {
        val cases = listOf(
            mapOf("p" to "1, 2, 3", "q" to "2, -1, 4", "op" to "add") to "3x^2 + x + 7",
            mapOf("p" to "3, 2, 1", "q" to "1, 2, 3", "op" to "subtract") to "2x^2 - 2",
            mapOf("p" to "1, 1", "q" to "1, -1", "op" to "multiply") to "x^2 - 1",
            mapOf("p" to "1, -5, 6", "q" to "1, -2", "op" to "divide") to "x - 3",
            mapOf("p" to "1, 0, 1", "q" to "1, -1", "op" to "divide") to "Q = x + 1, R = 2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("polynomial_operations", p, expected) }
    }

    @Test
    fun `16 polynomial_roots - 5 problems`() {
        val cases = listOf(
            mapOf("coefficients" to "1, -5, 6") to "2, 3",
            mapOf("coefficients" to "1, -6, 11, -6") to "1, 2, 3",
            mapOf("coefficients" to "1, 0, -4") to "2, -2",
            mapOf("coefficients" to "1, -2, 0") to "0, 2",
            mapOf("coefficients" to "2, -5, 2") to "1/2, 2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("polynomial_roots", p, expected) }
    }

    @Test
    fun `17 polynomial_coefficient_relations - 5 problems`() {
        val cases = listOf(
            mapOf("coefficients" to "1, -5, 6") to "sum = 5, product = 6",
            mapOf("coefficients" to "2, -5, 2") to "sum = 5/2, product = 1",
            mapOf("coefficients" to "1, -6, 11, -6") to "sum = 6, product = 6",
            mapOf("coefficients" to "1, 0, -9") to "sum = 0, product = -9",
            mapOf("coefficients" to "3, 6, -9") to "sum = -2, product = -3",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("polynomial_coefficient_relations", p, expected) }
    }

    @Test
    fun `18 polynomial_constructor - 5 problems`() {
        val cases = listOf(
            mapOf("roots" to "2, 3") to "x^2 - 5x + 6",
            mapOf("roots" to "1, 2, 3") to "x^3 - 6x^2 + 11x - 6",
            mapOf("roots" to "-3, 3") to "x^2 - 9",
            mapOf("roots" to "0, 2") to "x^2 - 2x",
            mapOf("roots" to "1/2, 2", "a" to "2") to "2x^2 - 5x + 2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("polynomial_constructor", p, expected) }
    }

    @Test
    fun `19 ap_validator - 5 problems`() {
        val cases = listOf(
            mapOf("sequence" to "2, 5, 8, 11") to "true",
            mapOf("sequence" to "10, 7, 4, 1") to "true",
            mapOf("sequence" to "5, 5, 5, 5") to "true",
            mapOf("sequence" to "1/2, 1, 3/2, 2") to "true",
            mapOf("sequence" to "2, 4, 8, 16") to "false",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_validator", p, expected) }
    }

    @Test
    fun `20 ap_common_difference - 5 problems`() {
        val cases = listOf(
            mapOf("sequence" to "3, 7, 11, 15") to "4",
            mapOf("sequence" to "20, 15, 10") to "-5",
            mapOf("a" to "2", "an" to "14", "n" to "5") to "3",
            mapOf("a" to "1", "an" to "3", "n" to "7") to "1/3",
            mapOf("sequence" to "1/4, 3/4, 5/4") to "1/2",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_common_difference", p, expected) }
    }

    @Test
    fun `21 ap_nth_term - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "2", "d" to "3", "n" to "10") to "29",
            mapOf("a" to "10", "d" to "-2", "n" to "5") to "2",
            mapOf("a" to "5", "d" to "0", "n" to "100") to "5",
            mapOf("a" to "1/2", "d" to "1/2", "n" to "4") to "2",
            mapOf("a" to "-7", "d" to "4", "n" to "6") to "13",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_nth_term", p, expected) }
    }

    @Test
    fun `22 ap_term_position - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "2", "d" to "3", "value" to "29") to "10",
            mapOf("a" to "10", "d" to "-2", "value" to "2") to "5",
            mapOf("a" to "-7", "d" to "4", "value" to "13") to "6",
            mapOf("a" to "1/2", "d" to "1/2", "value" to "2") to "4",
            mapOf("a" to "100", "d" to "-5", "value" to "55") to "10",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_term_position", p, expected) }
    }

    @Test
    fun `23 ap_missing_terms - 5 problems`() {
        val cases = listOf(
            mapOf("start" to "2", "end" to "14", "count" to "3") to "5, 8, 11",
            mapOf("start" to "10", "end" to "2", "count" to "3") to "8, 6, 4",
            mapOf("start" to "1", "end" to "2", "count" to "2") to "4/3, 5/3",
            mapOf("start" to "-4", "end" to "8", "count" to "2") to "0, 4",
            mapOf("start" to "5", "end" to "25", "count" to "1") to "15",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_missing_terms", p, expected) }
    }

    @Test
    fun `24 ap_sum - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "2", "d" to "3", "n" to "10") to "155",
            mapOf("a" to "2", "l" to "29", "n" to "10") to "155", // consistency check with (a, d, n)
            mapOf("a" to "1", "d" to "1", "n" to "100") to "5050",
            mapOf("a" to "10", "d" to "-2", "n" to "5") to "30",
            mapOf("a" to "1/2", "d" to "1/2", "n" to "4") to "5",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_sum", p, expected) }
    }

    @Test
    fun `25 ap_term_count - 5 problems`() {
        val cases = listOf(
            mapOf("a" to "2", "l" to "29", "d" to "3") to "10",
            mapOf("a" to "10", "l" to "2", "d" to "-2") to "5",
            mapOf("a" to "1", "l" to "100", "d" to "1") to "100",
            mapOf("a" to "1/2", "l" to "2", "d" to "1/2") to "4",
            mapOf("a" to "-7", "l" to "13", "d" to "4") to "6",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("ap_term_count", p, expected) }
    }

    @Test
    fun `26 simple_interest - 5 problems`() {
        val cases = listOf(
            mapOf("principal" to "1000", "rate" to "5", "time" to "3") to "SI = 150, Amount = 1150",
            mapOf("principal" to "5000", "rate" to "8", "time" to "2") to "SI = 800, Amount = 5800",
            mapOf("principal" to "2500", "rate" to "4", "time" to "0.5") to "SI = 50, Amount = 2550",
            mapOf("principal" to "1200", "rate" to "10", "time" to "1") to "SI = 120, Amount = 1320",
            mapOf("principal" to "1000", "rate" to "0", "time" to "5") to "SI = 0, Amount = 1000",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("simple_interest", p, expected) }
    }

    @Test
    fun `27 compound_growth - 5 problems`() {
        val cases = listOf(
            mapOf("principal" to "1000", "rate" to "5", "time" to "2") to "Amount = 1102.5, CI = 102.5",
            mapOf("principal" to "1000", "rate" to "10", "time" to "3") to "Amount = 1331, CI = 331",
            mapOf("principal" to "1000", "rate" to "10", "time" to "1", "n" to "2") to "Amount = 1102.5, CI = 102.5",
            mapOf("principal" to "2000", "rate" to "0", "time" to "5") to "Amount = 2000, CI = 0",
            mapOf("principal" to "4000", "rate" to "5", "time" to "1") to "Amount = 4200, CI = 200",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("compound_growth", p, expected) }
    }

    @Test
    fun `28 geometry_calculator - 5 problems`() {
        val cases = listOf(
            mapOf("shape" to "rectangle", "metric" to "area", "length" to "6", "width" to "4") to "24",
            mapOf("shape" to "square", "metric" to "perimeter", "side" to "5") to "20",
            mapOf("shape" to "triangle", "metric" to "area", "base" to "10", "height" to "6") to "30",
            mapOf("shape" to "cube", "metric" to "volume", "side" to "4") to "64",
            mapOf("shape" to "cuboid", "metric" to "surface_area", "length" to "2", "width" to "3", "height" to "4") to "52",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("geometry_calculator", p, expected) }
    }

    @Test
    fun `29 unit_converter - 5 problems`() {
        val cases = listOf(
            mapOf("value" to "5", "from" to "km", "to" to "m") to "5000 m",
            mapOf("value" to "250", "from" to "cm", "to" to "m") to "2.5 m",
            mapOf("value" to "2.5", "from" to "kg", "to" to "g") to "2500 g",
            mapOf("value" to "100", "from" to "c", "to" to "f") to "212 °F",
            mapOf("expression" to "2 hours to minutes") to "120 min",
        )
        assertEquals(5, cases.size)
        cases.forEach { (p, expected) -> verifyOp("unit_converter", p, expected) }
    }
}
