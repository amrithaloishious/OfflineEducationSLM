package contracts

import com.education.offlineslm.contracts.GlossaryEntry
import com.education.offlineslm.contracts.RetrievalDebugTrace
import kotlinx.coroutines.flow.Flow

// C1/C2 side: what retrieval hands you (agree exact fields with RAG A today)
data class ScoredChunk(
    val chunkId: String,
    val text: String,
    val headingPath: String,
    val page: Int?,
    val keywordScore: Double,
    val vectorScore: Double,
)

data class ChatTurn(
    val role: String,
    val content: String,
)

// C3: Generator (Inference produces, you consume)
data class GenParams(
    val maxTokens: Int = 180,
    val temperature: Float = 0.7f,
    val topP: Float = 0.8f,
    val topK: Int = 20,
    val stop: List<String> = emptyList(),
    val messages: List<ChatTurn> = emptyList(),
    val enableThinking: Boolean = false,
)

/** Typed out-of-memory error surfaced by Inference's Generator when model memory is exhausted. */
open class GeneratorOutOfMemoryException(
    message: String = "Model ran out of memory",
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/** Typed error surfaced when the SLM model file is missing or fails to initialize. */
open class GeneratorUnavailableException(
    message: String = "Language model is unavailable",
    cause: Throwable? = null,
) : RuntimeException(message, cause)

interface Generator {
    fun generate(prompt: String, params: GenParams): Flow<String> // streams tokens; cancelling the collector cancels it
    fun countTokens(text: String): Int
}

data class RetrievalMetaResult(
    val chunks: List<ScoredChunk>,
    val glossary: List<GlossaryEntry> = emptyList(),
    val queryLanguage: String? = null,
    val isCrossLanguage: Boolean = false,
    val needsUserFeedback: Boolean = false,
    val failureReason: String? = null,
    val debugTrace: RetrievalDebugTrace? = null,
)

// RAG A produces, you consume. An empty list means "nothing matched well enough".
interface Retriever {
    fun search(question: String, packId: String, k: Int): List<ScoredChunk>

    fun searchWithMeta(question: String, packId: String, k: Int): RetrievalMetaResult =
        RetrievalMetaResult(chunks = search(question, packId, k))
}

// C4: Answer service (YOU produce, App consumes)
sealed interface AnswerEvent {
    object Retrieving : AnswerEvent
    data class Passages(val chunks: List<ScoredChunk>) : AnswerEvent
    data class Token(val text: String) : AnswerEvent
    data class CalculatorResult(
        val expression: String,
        val result: String,
        val working: List<String> = emptyList(),
    ) : AnswerEvent
    data class Done(val citations: List<String>) : AnswerEvent
    data class Fallback(val reason: String, val passages: List<ScoredChunk>) : AnswerEvent
    data class Refused(val reason: String) : AnswerEvent
}

interface AnswerService {
    fun answer(question: String, packId: String): Flow<AnswerEvent>

    fun continueAnswer(
        previousQuestion: String,
        partialAnswer: String,
        passages: List<ScoredChunk>,
        packId: String,
    ): Flow<AnswerEvent> = answer(previousQuestion, packId)
}
