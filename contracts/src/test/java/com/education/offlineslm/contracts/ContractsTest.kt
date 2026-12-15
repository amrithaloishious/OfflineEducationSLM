package com.education.offlineslm.contracts

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ContractsTest {

    @Test
    fun embedQuery_delegatesToBatchEmbed() = runBlocking {
        val fakeEmbedder = object : Embedder {
            override val embedderId: String = "granite-97m-r2-int8-cls-384"
            override val dimensions: Int = 384

            override suspend fun embed(texts: List<String>): List<FloatArray> {
                return texts.map { FloatArray(dimensions) { 0.5f } }
            }
        }

        val vector = fakeEmbedder.embedQuery("What is Ohm's law?")
        assertEquals(384, vector.size)
        assertArrayEquals(FloatArray(384) { 0.5f }, vector, 1e-6f)
    }

    @Test
    fun textbookChunk_preservesDefaults() {
        val chunk = TextbookChunk(
            chunkId = "math10_c01_s01",
            chapter = "Chapter 1",
            text = "Euclid's division lemma"
        )

        assertEquals("", chunk.section)
        assertEquals("", chunk.headingPath)
        assertEquals(0, chunk.page)
        assertEquals("en", chunk.contentLanguage)
    }

    @Test
    fun retrievalResult_defaults() {
        val result = RetrievalResult(
            chunks = emptyList(),
            passedGate = false,
            failureReason = "Low confidence"
        )

        assertFalse(result.passedGate)
        assertEquals("en", result.queryLanguage)
        assertFalse(result.isCrossLanguage)
        assertEquals("Low confidence", result.failureReason)

        val chunk = ScoredChunk(chunkId = "c1", text = "sample")
        assertNull(chunk.keywordScore)
        assertNull(chunk.vectorScore)
        assertEquals(0f, chunk.rrfScore, 1e-6f)
    }
}
