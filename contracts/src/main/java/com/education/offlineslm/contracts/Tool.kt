
package com.education.offlineslm.contracts

data class CalculationTrace(
    val formula: String,
    val inputs: Map<String, String>,
    val steps: List<String>,
    val intermediateResults: Map<String, String> = emptyMap(),
    val finalAnswer: String
)

data class ToolResult(
    val success: Boolean,
    val output: String,
    val trace: CalculationTrace? = null
)

interface Tool {

    val name: String

    suspend fun execute(
        input: String
    ): ToolResult

    suspend fun execute(
        operation: String,
        parameters: Map<String, String>
    ): ToolResult = execute(operation)
}
