package com.education.offlineslm.rag

import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator as ContractGenerator
import com.education.offlineslm.contracts.Retriever as ContractRetriever
import contracts.GenParams
import contracts.Generator
import contracts.GeneratorOutOfMemoryException
import contracts.Retriever
import contracts.ScoredChunk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/**
 * Bridges `:contracts` [ContractRetriever] (used by [HybridRetriever]) to RAG B's
 * synchronous `contracts.Retriever` expected by `AnswerServiceV2`.
 */
class ContractRetrieverBridge(
    private val delegate: ContractRetriever
) : Retriever {

    override fun search(question: String, packId: String, k: Int): List<ScoredChunk> = runBlocking {
        val result = delegate.retrieve(query = question, packId = packId, limit = k)
        if (!result.passedGate) {
            return@runBlocking emptyList()
        }
        result.chunks.map { chunk ->
            ScoredChunk(
                chunkId = chunk.chunkId,
                text = chunk.text,
                headingPath = chunk.headingPath,
                page = chunk.page.takeIf { it > 0 },
                keywordScore = (chunk.keywordScore ?: 0f).toDouble(),
                vectorScore = (chunk.vectorScore ?: 0f).toDouble()
            )
        }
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
            stopTokens = params.stop
        )
        return delegate.generate(prompt, mappedParams)
            .map { it.text }
            .catch { err ->
                if (err is GenerationOutOfMemoryException) {
                    throw GeneratorOutOfMemoryException(err.message ?: "Out of memory", err)
                }
                throw err
            }
    }

    override fun countTokens(text: String): Int = delegate.countTokens(text)
}
