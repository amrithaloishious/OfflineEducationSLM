package com.offlineeducationslm

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ModelRuntimeConfigTest {

    @Test
    fun appModelsJson_matchesExpectedQwen3Q5Config() {
        val candidates = listOf(
            File("src/main/assets/models.json"),
            File("app/src/main/assets/models.json")
        )
        val modelsFile = candidates.first { it.exists() }
        val cfg = ModelRuntimeConfig.parse(modelsFile.readText())

        assertEquals("qwen3-0.6b", cfg.id)
        assertEquals("Qwen3-0.6B-Q5_K_M.gguf", cfg.file)
        assertEquals(2048, cfg.contextSize)
        assertEquals(0.7f, cfg.temperature, 1e-6f)
        assertEquals(0.8f, cfg.topP, 1e-6f)
        assertEquals(20, cfg.topK)
        assertEquals(180, cfg.maxOutputTokens)
    }

    @Test(expected = IllegalArgumentException::class)
    fun parse_rejectsUnexpectedModelFilenameInsteadOfSilentSubstitution() {
        val badJson = """
            {
              "models": [
                {
                  "id": "qwen3-0.6b",
                  "file": "qwen3-0.6b-q4.gguf"
                }
              ]
            }
        """.trimIndent()
        ModelRuntimeConfig.parse(badJson)
    }
}
