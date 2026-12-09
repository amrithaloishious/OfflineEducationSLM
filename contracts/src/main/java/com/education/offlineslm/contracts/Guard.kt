
package com.education.offlineslm.contracts

data class GuardResult(
    val allowed: Boolean,
    val reason: String? = null
)

interface Guard {

    suspend fun checkInput(
        input: String
    ): GuardResult

    suspend fun checkOutput(
        output: String
    ): GuardResult
}
