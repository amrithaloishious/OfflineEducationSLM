package com.education.offlineslm.contracts

import kotlinx.coroutines.flow.Flow

interface Retriever {
    suspend fun search(
        query: NormalizedQuery,
        packId: String,
        k: Int = 4
    ): List<ScoredChunk>
}

sealed interface AnswerEvent {
    object Retrieving : AnswerEvent
    data class Passages(val chunks: List<ScoredChunk>) : AnswerEvent
    data class Token(val text: String) : AnswerEvent
    data class CalculatorResult(val expression: String, val result: String) : AnswerEvent
    data class Done(val citations: List<String>, val fromCache: Boolean = false) : AnswerEvent
    data class Fallback(val reason: String, val passages: List<ScoredChunk>) : AnswerEvent
    data class Refused(val reason: String) : AnswerEvent
}

interface AnswerService {
    fun answer(
        question: String,
        packId: String,
        liteMode: Boolean = false
    ): Flow<AnswerEvent>
}
