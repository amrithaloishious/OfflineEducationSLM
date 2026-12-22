package com.education.offlineslm.adapters.llm

import com.education.offlineslm.contracts.ChatMessage
import com.education.offlineslm.contracts.GenerationOutOfMemoryException
import com.education.offlineslm.contracts.GenerationParams
import com.education.offlineslm.contracts.ModelInitializationException
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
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
        var statusToReturn: Int = 0,
        val tokensToEmit: List<String> = listOf("Ohm's ", "law ", "states V = IR.")
    ) : LlamaNativeBackend {
        var unloadedHandle: Long? = null
        var cancelledHandle: Long? = null
        var lastTemp: Float? = null
        var lastTopP: Float? = null
        var lastTopK: Int? = null
        var lastMaxNewTokens: Int? = null
        var lastEnableThinking: Boolean? = null
        var lastRoles: Array<String> = emptyArray()
        var lastContents: Array<String> = emptyArray()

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
            topK: Int,
            stopTokens: Array<String>,
            messageRoles: Array<String>,
            messageContents: Array<String>,
            enableThinking: Boolean,
            grammar: String?,
            callback: TokenCallback
        ): Int {
            lastMaxNewTokens = maxNewTokens
            lastTemp = temperature
            lastTopP = topP
            lastTopK = topK
            lastRoles = messageRoles
            lastContents = messageContents
            lastEnableThinking = enableThinking

            for (tok in tokensToEmit) {
                if (!callback.onToken(tok)) break
            }
            return statusToReturn
        }
    }

    @Test
    fun generate_streamsTokensForwardsSamplingAndSupportsUnload() = runBlocking {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf").apply { writeText("stub") }
        val backend = FakeBackend()
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })

        assertFalse(generator.isLoaded)
        val params = GenerationParams(
            maxNewTokens = 180,
            temperature = 0.7f,
            topP = 0.8f,
            topK = 20,
            chatMessages = listOf(
                ChatMessage("system", "You are an offline study assistant."),
                ChatMessage("user", "What is Ohm's law?\n/no_think")
            ),
            enableThinking = false
        )
        val tokens = generator.generate("fallback", params).toList()
        assertTrue(generator.isLoaded)
        assertEquals(listOf("Ohm's ", "law ", "states V = IR."), tokens.map { it.text })
        assertEquals(180, backend.lastMaxNewTokens)
        assertEquals(0.7f, backend.lastTemp!!, 1e-6f)
        assertEquals(0.8f, backend.lastTopP!!, 1e-6f)
        assertEquals(20, backend.lastTopK)
        assertEquals(false, backend.lastEnableThinking)
        assertArrayEquals(arrayOf("system", "user"), backend.lastRoles)
        assertTrue(backend.lastContents[1].endsWith("/no_think"))
        assertEquals(3, generator.countTokens("a b c"))

        generator.unload()
        assertFalse(generator.isLoaded)
        assertEquals(101L, backend.unloadedHandle)
    }

    @Test
    fun generate_cancellingFlowTriggersNativeCancel() = runBlocking {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf").apply { writeText("stub") }
        val backend = FakeBackend(tokensToEmit = listOf("1", "2", "3", "4", "5"))
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })

        val firstTwo = generator.generate("Count", GenerationParams()).take(2).toList()
        assertEquals(listOf("1", "2"), firstTwo.map { it.text })
        assertEquals(101L, backend.cancelledHandle)
    }

    @Test(expected = IllegalStateException::class)
    fun generate_whenNativeReturnsNegativeErrorCode_throwsInsteadOfSilentSuccess() = runBlocking<Unit> {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf").apply { writeText("stub") }
        val backend = FakeBackend(statusToReturn = -3, tokensToEmit = emptyList())
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })

        generator.generate("Prompt too long", GenerationParams()).toList()
    }

    @Test(expected = ModelInitializationException::class)
    fun ensureLoaded_whenModelMissing_throwsModelInitializationException() {
        val missingFile = tempFolder.root.resolve("Qwen3-0.6B-Q5_K_M.gguf")
        val backend = FakeBackend()
        val generator = LlamaCppGenerator(missingFile, backendProvider = { backend })
        generator.ensureLoaded()
    }

    @Test(expected = GenerationOutOfMemoryException::class)
    fun ensureLoaded_whenNativeReturnsZero_throwsOom() {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf").apply { writeText("stub") }
        val backend = FakeBackend(handleToReturn = 0L)
        val generator = LlamaCppGenerator(modelFile, backendProvider = { backend })
        generator.ensureLoaded()
    }

    @Test(expected = ModelInitializationException::class)
    fun ensureLoaded_whenBackendThrowsNoClassDefFoundError_throwsModelInitializationException() {
        val modelFile = tempFolder.newFile("Qwen3-0.6B-Q5_K_M.gguf").apply { writeText("stub") }
        val generator = LlamaCppGenerator(
            modelFile,
            backendProvider = { throw NoClassDefFoundError("LlamaCppNative") }
        )
        generator.ensureLoaded()
    }

    @Test
    fun qwen3ChatTemplate_formatsNonThinkingPromptWithNoThink() {
        val prompt = Qwen3ChatTemplate.format("Answer briefly.", "What is 2+2?")
        assertTrue(prompt.contains("<|im_start|>system\nAnswer briefly.\n<|im_end|>"))
        assertTrue(prompt.contains("<|im_start|>user\nWhat is 2+2?\n/no_think\n<|im_end|>"))
        assertTrue(prompt.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
    }
}
