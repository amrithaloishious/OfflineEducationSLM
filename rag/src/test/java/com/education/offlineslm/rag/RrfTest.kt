package com.education.offlineslm.rag

import com.education.offlineslm.contracts.KeywordSearchResult
import com.education.offlineslm.contracts.VectorSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RrfTest {

    @Test
    fun fuse_boostsChunkAppearingInBothLists() {
        val keyword = listOf(
            KeywordSearchResult("c1", "Chunk 1", 10.0f),
            KeywordSearchResult("c2", "Chunk 2", 8.0f)
        )
        val vector = listOf(
            VectorSearchResult("c3", "Chunk 3", 0.90f),
            VectorSearchResult("c2", "Chunk 2", 0.85f)
        )

        val fused = RRF.fuse(keyword, vector, k = 60, limit = 3)

        assertEquals(3, fused.size)
        // c2 appears at rank 2 in both lists: 1/62 + 1/62 > 1/61
        assertEquals("c2", fused[0].chunkId)
        assertEquals(8.0f, fused[0].keywordScore!!, 1e-6f)
        assertEquals(0.85f, fused[0].vectorScore!!, 1e-6f)
        assertEquals(2f / 62f, fused[0].rrfScore, 1e-6f)

        // c3 (rank 1 in vector) beats c1 (rank 1 in keyword) on tie-break by vectorScore
        assertEquals("c3", fused[1].chunkId)
        assertNull(fused[1].keywordScore)
        assertEquals("c1", fused[2].chunkId)
        assertNull(fused[2].vectorScore)
    }

    @Test
    fun fuse_respectsLimitAndDeduplicatesWithinSingleList() {
        val keyword = listOf(
            KeywordSearchResult("c1", "First", 5.0f),
            KeywordSearchResult("c1", "Duplicate", 1.0f),
            KeywordSearchResult("c2", "Second", 4.0f)
        )

        val fused = RRF.fuse(keyword, emptyList(), k = 60, limit = 1)
        assertEquals(1, fused.size)
        assertEquals("c1", fused[0].chunkId)
        assertEquals(1f / 61f, fused[0].rrfScore, 1e-6f)

        assertTrue(RRF.fuse(keyword, emptyList(), limit = 0).isEmpty())
    }
}
