package com.education.offlineslm.adapters.llm

import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LlamaCppGeneratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeBackend(
        var handleToReturn: Long = 101L,
        val tokensToEmit: List<String> = listOf("Ohm's ", "law ", "states V = IR.")
    ) : LlamaNativeBackend {
        var unloadedHandle: Long? = null
        var cancelledHandle: Long? = null

        override fun loadModel(modelPath: String, contextSize: Int, threads: Int) = handleToReturn
        override fun unloadModel(handle: Long) { unloadedHandle = handle }
        override fun countTokens(handle: Long, text: String) = text.split(" ").size
        override fun cancel(handle: Long) { cancelledHandle = handle }

        override fun generate(
            handle: Long,
            prompt: String,
            maxNewTokens: Int,
            temperature: Float,
            topP: Float,
            stopTokens: Array<String>,
            callback: TokenCallback
        ): Int {
            for (tok in tokensToEmit) {
                if (!callback.onToken(tok)) break
            }
            return 0
        }
    }

    @Test
    fun generate_streamsTokensAndSupportsUnload() = runBlocking {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf")
        val backend = FakeBackend()
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })

        assertFalse(generator.isLoaded)
        val tokens = generator.generate("What is Ohm's law?", GenerationParams()).toList()
        assertTrue(generator.isLoaded)
        assertEquals(listOf("Ohm's ", "law ", "states V = IR."), tokens.map { it.text })
        assertEquals(3, generator.countTokens("a b c"))

        generator.unload()
        assertFalse(generator.isLoaded)
        assertEquals(101L, backend.unloadedHandle)
    }

    @Test
    fun generate_cancellingFlowTriggersNativeCancel() = runBlocking {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf")
        val backend = FakeBackend(tokensToEmit = listOf("1", "2", "3", "4", "5"))
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })

        val firstTwo = generator.generate("Count", GenerationParams()).take(2).toList()
        assertEquals(listOf("1", "2"), firstTwo.map { it.text })
        assertEquals(101L, backend.cancelledHandle)
    }

    @Test(expected = GenerationOutOfMemoryException::class)
    fun ensureLoaded_whenNativeReturnsZero_throwsOom() {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf")
        val backend = FakeBackend(handleToReturn = 0L)
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })
        generator.ensureLoaded()
    }

    @Test
    fun qwen3ChatTemplate_formatsNonThinkingPrompt() {
        val prompt = Qwen3ChatTemplate.format("Answer briefly.", "What is 2+2?")
        assertTrue(prompt.contains("<|im_start|>system\nAnswer briefly.\n<|im_end|>"))
        assertTrue(prompt.contains("<|im_start|>user\nWhat is 2+2?\n<|im_end|>"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
    }
}
