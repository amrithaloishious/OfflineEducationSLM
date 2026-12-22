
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

data class ChatMessage(
    val role: String,
    val content: String
)

data class GenerationParams(
    val maxNewTokens: Int = 180,
    val temperature: Float = 0.7f,
    val topP: Float = 0.8f,
    val topK: Int = 20,
    val stopTokens: List<String> = emptyList(),
    val chatMessages: List<ChatMessage> = emptyList(),
    val enableThinking: Boolean = false,
    val grammar: String? = null
)

enum class StopReason {
    EOS,
    MAX_TOKENS,
    STOP_STRING,
    GRAMMAR,
    CANCEL,
    ERROR,
}

data class Token(
    val text: String,
    val isFinal: Boolean = false,
    val stopReason: StopReason? = null,
    val generatedTokens: Int? = null,
)

class GenerationOutOfMemoryException(
    message: String = "Not enough memory to run the language model"
) : Exception(message)

class ModelInitializationException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)


