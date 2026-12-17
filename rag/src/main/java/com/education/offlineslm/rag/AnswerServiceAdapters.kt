package com.education.offlineslm.rag

import answer.CalculationContext
import com.education.offlineslm.contracts.ChatMessage
import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator as ContractGenerator
import com.education.offlineslm.contracts.ModelInitializationException
import com.education.offlineslm.contracts.Retriever as ContractRetriever
import com.education.offlineslm.contracts.ToolResult
import contracts.GenParams
import contracts.Generator
import contracts.GeneratorOutOfMemoryException
import contracts.GeneratorUnavailableException
import contracts.RetrievalMetaResult
import contracts.Retriever
import contracts.ScoredChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/**
 * Converts a `:contracts` [ToolResult] from [CalculatorTool] into a [CalculationContext]
 * consumed by `AnswerServiceV2` and `PromptBuilder`.
 */
fun ToolResult.toCalculationContext(expression: String = ""): CalculationContext? {
    if (!success) return null
    val trace = trace
    return CalculationContext(
        expression = expression.ifBlank { trace?.inputs?.get("expression") ?: output },
        result = trace?.finalAnswer ?: output,
        formula = trace?.formula.orEmpty(),
        steps = trace?.steps.orEmpty(),
        intermediateResults = trace?.intermediateResults.orEmpty()
    )
}

/**
 * Bridges `:contracts` [ContractRetriever] (used by [HybridRetriever]) to RAG B's
 * synchronous `contracts.Retriever` expected by `AnswerServiceV2`.
 */
class ContractRetrieverBridge(
    private val delegate: ContractRetriever
) : Retriever {

    override fun search(question: String, packId: String, k: Int): List<ScoredChunk> =
        searchWithMeta(question, packId, k).chunks

    override fun searchWithMeta(question: String, packId: String, k: Int): RetrievalMetaResult =
        runBlocking {
            val result = delegate.retrieve(query = question, packId = packId, limit = k)
            if (!result.passedGate) {
                return@runBlocking RetrievalMetaResult(
                    chunks = emptyList(),
                    glossary = result.glossary,
                    queryLanguage = result.queryLanguage,
                    isCrossLanguage = result.isCrossLanguage,
                    needsUserFeedback = result.needsUserFeedback,
                    failureReason = result.failureReason,
                    debugTrace = result.debugTrace
                )
            }
            val mapped = result.chunks.map { chunk ->
                ScoredChunk(
                    chunkId = chunk.chunkId,
                    text = chunk.text,
                    headingPath = chunk.headingPath,
                    page = chunk.page.takeIf { it > 0 },
                    keywordScore = (chunk.keywordScore ?: 0f).toDouble(),
                    vectorScore = (chunk.vectorScore ?: 0f).toDouble()
                )
            }
            RetrievalMetaResult(
                chunks = mapped,
                glossary = result.glossary,
                queryLanguage = result.queryLanguage,
                isCrossLanguage = result.isCrossLanguage,
                needsUserFeedback = result.needsUserFeedback,
                failureReason = result.failureReason,
                debugTrace = result.debugTrace
            )
        }
}

/**
 * Bridges `:contracts` [ContractGenerator] (implemented by `LlamaCppGenerator`)
 * to RAG B's `contracts.Generator` expected by `AnswerServiceV2`.
 */
class ContractGeneratorBridge(
    private val delegate: ContractGenerator
) : Generator {

    override fun generate(prompt: String, params: GenParams): Flow<String> {
        val mappedParams = GenerationParams(
            maxNewTokens = params.maxTokens,
            temperature = params.temperature,
            topP = params.topP,
            topK = params.topK,
            stopTokens = params.stop,
            chatMessages = params.messages.map { ChatMessage(role = it.role, content = it.content) },
            enableThinking = params.enableThinking
        )
        return delegate.generate(prompt, mappedParams)
            .map { it.text }
            .catch { err ->
                when (err) {
                    is GenerationOutOfMemoryException ->
                        throw GeneratorOutOfMemoryException(err.message ?: "Out of memory", err)
                    is ModelInitializationException ->
                        throw GeneratorUnavailableException(err.message ?: "Model unavailable", err)
                    else -> throw err
                }
            }
    }

    override fun countTokens(text: String): Int = delegate.countTokens(text)
}
