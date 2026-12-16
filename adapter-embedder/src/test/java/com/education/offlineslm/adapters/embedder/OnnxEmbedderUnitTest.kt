package com.education.offlineslm.adapters.embedder

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

class OnnxEmbedderUnitTest {

    @Test
    fun l2Normalize_producesUnitLengthVector() {
        val raw = FloatArray(OnnxEmbedder.DEFAULT_DIMENSIONS) { i -> (i + 1).toFloat() }
        val normalized = OnnxEmbedder.l2Normalize(raw)

        assertEquals(384, normalized.size)
        val norm = sqrt(normalized.sumOf { it.toDouble() * it.toDouble() })
        assertEquals(1.0, norm, 1e-5)
    }

    @Test
    fun l2Normalize_zeroVector_returnsZeroWithoutNaN() {
        val zero = FloatArray(384)
        val normalized = OnnxEmbedder.l2Normalize(zero)
        assertArrayEquals(zero, normalized, 0f)
    }

    @Test
    fun bundledTokenizerAsset_existsWithExpectedGraniteSpecialTokenIds() {
        val candidates = listOf(
            File("src/main/assets/tokenizer.json"),
            File("adapter-embedder/src/main/assets/tokenizer.json")
        )
        val tokenizerFile = candidates.first { it.exists() }
        assertTrue(tokenizerFile.length() > 1_000_000L)
        assertEquals("granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)", OnnxEmbedder.DEFAULT_EMBEDDER_ID)
        assertEquals(384, OnnxEmbedder.DEFAULT_DIMENSIONS)

        val text = tokenizerFile.readText()
        assertTrue(text.contains("\"id\": 179934") && text.contains("<|startoftext|>"))
        assertTrue(text.contains("\"id\": 179935") && text.contains("<|endoftext|>"))
        assertTrue(text.contains("\"id\": 179938") && text.contains("<|return|>"))
        assertTrue(text.contains("\"id\": 179955") && text.contains("[MASK]"))
    }
}

