package com.education.offlineslm.contracts

import kotlinx.coroutines.flow.Flow

// Main Answer Service Contract
interface AnswerService {

    fun answer(
        question: String,
        packId: String
    ): Flow<AnswerEvent>
}

// Events communicated from the processing pipeline to the UI
sealed interface AnswerEvent {

    // Retrieval has started
    data object Retrieving : AnswerEvent

    // Retrieved textbook passages
    data class Passages(
        val passages: List<AnswerPassage>
    ) : AnswerEvent

    // Generated answer token
    data class Token(
        val text: String
    ) : AnswerEvent

    // Calculator output
    data class CalculatorResult(
        val expression: String,
        val result: String,
        val working: List<String> = emptyList()
    ) : AnswerEvent

    // Successful completion
    data class Done(
        val citations: List<AnswerCitation>
    ) : AnswerEvent

    // Retrieval or generation fallback
    data class Fallback(
        val reason: String,
        val passages: List<AnswerPassage>
    ) : AnswerEvent

    // Refused question
    data class Refused(
        val reason: String
    ) : AnswerEvent
}

// Retrieved textbook passage
data class AnswerPassage(
    val chunkId: String,
    val text: String,
    val source: String,
    val page: Int,
    val score: Float
)

// Citation metadata
data class AnswerCitation(
    val chunkId: String,
    val source: String,
    val page: Int
)

