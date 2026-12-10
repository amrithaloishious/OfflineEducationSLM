package com.education.offlineslm.contracts

data class ToolOutput(
    val expression: String,
    val result: String
)

interface Tool {
    fun canHandle(query: String): Boolean
    fun execute(query: String): ToolOutput?
}
