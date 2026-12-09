
package com.education.offlineslm.contracts

data class ToolResult(
    val success: Boolean,
    val output: String
)

interface Tool {

    val name: String

    suspend fun execute(
        input: String
    ): ToolResult
}
