package com.education.offlineslm.adapters.embedder

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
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
}

