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
}
