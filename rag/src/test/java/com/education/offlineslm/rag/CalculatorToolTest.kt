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
}
