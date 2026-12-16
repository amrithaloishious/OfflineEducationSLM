package com.vector

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BruteforceIndexTest {

    @Test
    fun search_returnsTopKOrderedByDotProductDescending() = runBlocking {
        val index = BruteforceIndex(
            listOf(
                VectorEntry("c1", "First", floatArrayOf(1f, 0f, 0f)),
                VectorEntry("c2", "Second", floatArrayOf(0f, 1f, 0f)),
                VectorEntry("c3", "Third", floatArrayOf(0.8f, 0.6f, 0f))
            )
        )

        val results = index.search(floatArrayOf(1f, 0f, 0f), limit = 2)

        assertEquals(2, results.size)
        assertEquals("c1", results[0].chunkId)
        assertEquals(1.0f, results[0].score, 1e-6f)
        assertEquals("c3", results[1].chunkId)
        assertEquals(0.8f, results[1].score, 1e-6f)
    }

    @Test
    fun search_emptyIndexOrNonPositiveLimit_returnsEmpty() = runBlocking {
        val emptyIndex = BruteforceIndex()
        assertTrue(emptyIndex.search(floatArrayOf(1f, 0f), limit = 4).isEmpty())

        val populated = BruteforceIndex(listOf(VectorEntry("c1", "Text", floatArrayOf(1f, 0f))))
        assertTrue(populated.search(floatArrayOf(1f, 0f), limit = 0).isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun search_dimensionMismatch_throws() {
        runBlocking {
            val index = BruteforceIndex(listOf(VectorEntry("c1", "Text", floatArrayOf(1f, 0f, 0f))))
            index.search(floatArrayOf(1f, 0f), limit = 1)
        }
    }

    @Test
    fun normalizeOnInsert_computesCosineSimilarity() = runBlocking {
        val index = BruteforceIndex(
            initialEntries = listOf(
                VectorEntry("c1", "Long vector", floatArrayOf(10f, 0f)),
                VectorEntry("c2", "Orthogonal", floatArrayOf(0f, 5f))
            ),
            normalizeOnInsert = true
        )

        val query = BruteforceIndex.normalizeL2(floatArrayOf(3f, 4f))
        val results = index.search(query, limit = 2)

        assertEquals("c2", results[0].chunkId)
        assertEquals(0.8f, results[0].score, 1e-5f)
        assertEquals("c1", results[1].chunkId)
        assertEquals(0.6f, results[1].score, 1e-5f)
    }

    @Test
    fun floatArrayFromLittleEndianBytes_decodesCorrectly() {
        val expected = floatArrayOf(0.25f, -1.5f, 3.75f)
        val bytes = ByteBuffer.allocate(expected.size * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply { expected.forEach { putFloat(it) } }
            .array()

        val decoded = BruteforceIndex.floatArrayFromLittleEndianBytes(bytes)
        assertArrayEquals(expected, decoded, 1e-6f)
    }
}
