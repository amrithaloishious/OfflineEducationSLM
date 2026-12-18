package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.Generator
import com.education.offlineslm.contracts.ModelInitializationException
import com.education.offlineslm.contracts.RetrievalResult
import com.education.offlineslm.contracts.Retriever
import com.education.offlineslm.contracts.ScoredChunk
import com.education.offlineslm.contracts.Token
import contracts.ChatTurn
import contracts.GenParams
import contracts.GeneratorUnavailableException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnswerServiceAdaptersTest {

    @Test
    fun contractGeneratorBridge_forwardsAllSamplingAndChatParameters() = runBlocking {
        var captured: GenerationParams? = null
        val delegate = object : Generator {
            override val maxContext: Int = 2048
            override fun countTokens(text: String): Int = text.length
            override fun generate(prompt: String, params: GenerationParams): Flow<Token> = flow {
                captured = params
                emit(Token("ok"))
            }
        }

        val bridge = ContractGeneratorBridge(delegate)
        val params = GenParams(
            maxTokens = 180,
            temperature = 0.7f,
            topP = 0.8f,
            topK = 20,
            stop = listOf("<|im_end|>"),
            messages = listOf(ChatTurn("system", "sys"), ChatTurn("user", "usr\n/no_think")),
            enableThinking = false
        )
        val tokens = bridge.generate("fallback", params).toList()

        assertEquals(listOf("ok"), tokens)
        assertNotNull(captured)
        assertEquals(180, captured!!.maxNewTokens)
        assertEquals(0.7f, captured!!.temperature, 1e-6f)
        assertEquals(0.8f, captured!!.topP, 1e-6f)
        assertEquals(20, captured!!.topK)
        assertEquals(listOf("<|im_end|>"), captured!!.stopTokens)
        assertFalse(captured!!.enableThinking)
        assertEquals(2, captured!!.chatMessages.size)
        assertEquals("system", captured!!.chatMessages[0].role)
        assertEquals("user", captured!!.chatMessages[1].role)
    }

    @Test(expected = GeneratorUnavailableException::class)
    fun contractGeneratorBridge_mapsModelInitializationExceptionToGeneratorUnavailable() = runBlocking<Unit> {
        val delegate = object : Generator {
            override val maxContext: Int = 2048
            override fun countTokens(text: String): Int = 1
            override fun generate(prompt: String, params: GenerationParams): Flow<Token> = flow {
                throw ModelInitializationException("Missing Qwen3-0.6B-Q5_K_M.gguf")
            }
        }
        ContractGeneratorBridge(delegate).generate("hi", GenParams()).toList()
    }

    @Test
    fun contractRetrieverBridge_preservesQueryLanguageAndMetadata() {
        val delegate = object : Retriever {
            override suspend fun retrieve(query: String, packId: String, limit: Int): RetrievalResult {
                return RetrievalResult(
                    chunks = listOf(
                        ScoredChunk(
                            chunkId = "ta_c01_s01",
                            text = "தமிழ்",
                            headingPath = "இயல் 1",
                            page = 1,
                            contentLanguage = "ta",
                            keywordScore = 1.5f,
                            vectorScore = 0.8f,
                            rrfScore = 0.03f
                        )
                    ),
                    passedGate = true,
                    confidenceLevel = ConfidenceLevel.HIGH,
                    queryLanguage = "ta",
                    isCrossLanguage = false
                )
            }
        }

        val meta = ContractRetrieverBridge(delegate).searchWithMeta("தமிழ்", "tamil10", 4)
        assertEquals("ta", meta.queryLanguage)
        assertEquals(1, meta.chunks.size)
        assertEquals("ta_c01_s01", meta.chunks.first().chunkId)
    }

    @Test
    fun calculatorTool_toCalculationContext_preservesAuthoritativeTrace() = runBlocking {
        val toolResult = CalculatorTool().execute("What is 15% of 240?")
        assertTrue(toolResult.success)
        val ctx = toolResult.toCalculationContext("What is 15% of 240?")
        assertNotNull(ctx)
        assertEquals("36", ctx!!.result)
        assertTrue(ctx.steps.isNotEmpty())
    }
}
