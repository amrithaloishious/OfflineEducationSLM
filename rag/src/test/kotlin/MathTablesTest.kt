import calc.CalcResult
import calc.MathTables
import calc.ParserCalculator
import java.math.BigDecimal
import java.math.BigInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MathTablesTest {

    private val calc = ParserCalculator()

    @Test
    fun `multiplesTable generates exact integer and decimal multiples`() {
        val t7 = MathTables.multiplesTable(BigDecimal(7), upto = 5)
        assertEquals(listOf("Expression", "Multiple"), t7.headers)
        assertEquals(5, t7.rows.size)
        assertEquals(listOf("7 × 1", "7"), t7.rows[0])
        assertEquals(listOf("7 × 5", "35"), t7.rows[4])

        val tDec = MathTables.multiplesTable(BigDecimal("2.5"), upto = 4)
        assertEquals(listOf("2.5 × 4", "10"), tDec.rows[3])
        assertTrue(tDec.toMarkdown().contains("| 2.5 × 4 | 10 |"))
    }

    @Test
    fun `commonMultiplesTable compares multiples of multiple numbers`() {
        val table = MathTables.commonMultiplesTable(
            listOf(BigInteger.valueOf(4), BigInteger.valueOf(6)),
            rowsCount = 5
        )
        assertEquals(listOf("k", "Multiples of 4", "Multiples of 6"), table.headers)
        assertEquals(listOf("3", "12", "18"), table.rows[2])
    }

    @Test
    fun `apTable and primeFactorLadder and interestScheduleTable work deterministically`() {
        val ap = MathTables.apTable(BigDecimal(2), BigDecimal(3), terms = 4)
        assertEquals(listOf("4", "11", "26"), ap.rows[3]) // a_4=11, S_4=2+5+8+11=26

        val ladder = MathTables.primeFactorLadder(BigInteger.valueOf(60))
        assertEquals(listOf("60", "2", "30"), ladder.rows[0])
        assertEquals(listOf("5", "5", "1"), ladder.rows.last())

        val ci = MathTables.interestScheduleTable(
            principal = BigDecimal(1000),
            ratePercent = BigDecimal(10),
            years = 2,
            compound = true
        )
        assertEquals(listOf("1", "100", "1100"), ci.rows[0])
        assertEquals(listOf("2", "110", "1210"), ci.rows[1])
    }

    @Test
    fun `forOperation and ParserCalculator multiplication_table work end-to-end`() {
        val table = MathTables.forOperation("lcm_calculator", mapOf("numbers" to "12, 18"))
        assertNotNull(table)
        assertEquals(listOf("3", "36", "54"), table.rows[2])

        val res = calc.executeOperation("multiplication_table", mapOf("n" to "6", "upto" to "5"))
        assertIs<CalcResult.Success>(res)
        assertEquals("6, 12, 18, 24, 30", res.result)
        assertEquals(5, res.trace!!.steps.size)
    }
}
