package com.education.offlineslm.rag

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorToolTest {

    private val tool = CalculatorTool()

    @Test
    fun execute_arithmeticAndPercentage_returnsSuccess() = runBlocking {
        val res = tool.execute("What is 15% of 240?")
        assertTrue(res.success)
        assertTrue(res.output.endsWith("= 36"))
    }

    @Test
    fun execute_unitConversion_returnsSuccess() = runBlocking {
        val res = tool.execute("convert 5 km to m")
        assertTrue(res.success)
        assertTrue(res.output.contains("5000"))
    }

    @Test
    fun execute_conceptQuestion_returnsFalse() = runBlocking {
        val res = tool.execute("What is a square root?")
        assertFalse(res.success)
        assertEquals("Not a calculable expression", res.output)
    }

    @Test
    fun execute_divideByZero_returnsFailure() = runBlocking {
        val res = tool.execute("10 / 0")
        assertFalse(res.success)
        assertTrue(res.output.isNotBlank())
    }

    @Test
    fun execute_structuredDomainOperations_returnsTrace() = runBlocking {
        val nt = tool.execute("number_theory", mapOf("operation" to "gcd_hcf_calculator", "numbers" to "48, 18"))
        assertTrue(nt.success)
        assertTrue(nt.output.endsWith("= 6"))
        assertTrue(nt.trace != null && nt.trace!!.steps.isNotEmpty())

        val poly = tool.execute("polynomial_engine", mapOf("operation" to "quadratic_equation_solver", "a" to "1", "b" to "-5", "c" to "6"))
        assertTrue(poly.success)
        assertTrue(poly.output.contains("x1 = 3, x2 = 2"))

        val seq = tool.execute("sequence_engine", mapOf("operation" to "ap_sum", "a" to "2", "d" to "3", "n" to "10"))
        assertTrue(seq.success)
        assertTrue(seq.output.endsWith("= 155"))
    }
}
