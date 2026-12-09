
package com.education.offlineslm.contracts

import kotlinx.coroutines.flow.Flow

interface Generator {

    val maxContext: Int

    fun countTokens(text: String): Int

    fun generate(
        prompt: String,
        params: GenerationParams
    ): Flow<Token>
}

data class GenerationParams(
    val maxNewTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val stopTokens: List<String> = emptyList()
)

data class Token(
    val text: String
)

class GenerationOutOfMemoryException(
    message: String = "Not enough memory to run the language model"
) : Exception(message)


