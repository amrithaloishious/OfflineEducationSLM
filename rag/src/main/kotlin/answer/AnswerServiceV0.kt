package answer

import contracts.*
import contracts.AnswerEvent.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Day 1 version: no guards, router or calculator yet. Order: Retrieving, Passages, Tokens, Done. */
class AnswerServiceV0(
    private val retriever: Retriever,
    private val generator: Generator,
    private val k: Int = 4,
    private val contextTokenBudget: Int = 600, // tune after Inference's prompt-speed number
) : AnswerService {

    override fun answer(question: String, packId: String): Flow<AnswerEvent> = flow {
        emit(Retrieving)
        val chunks = retriever.search(question, packId, k)
        if (chunks.isEmpty()) {
            emit(Fallback("no_confident_match", emptyList()))
            return@flow
        }
        emit(Passages(chunks))

        val used = ContextBuilder.fit(chunks, contextTokenBudget, generator::countTokens)
        val prompt = PromptBuilder.build(question, used)
        val params = GenParams(maxTokens = 200, stop = listOf("<|im_end|>"))

        generator.generate(prompt, params).collect { emit(Token(it)) }

        // Citations come from the chunks YOU supplied, never from model text.
        emit(Done(used.map { it.chunkId }))
    }
}
