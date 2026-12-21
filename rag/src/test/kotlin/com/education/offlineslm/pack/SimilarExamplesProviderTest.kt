package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PipelineConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SimilarExamplesProviderTest {

    private val mathMeta = PackMeta(
        packId = "tn_std10_math_v3",
        displayName = "Class 10 Math",
        subject = "Math",
        language = "en",
        gradeClass = "10",
        embedderId = "granite",
        subjectKeywords = setOf("math", "hcf"),
        schemaVersion = 3,
    )

    private val mathRepo = InMemoryPackRepository(
        meta = mathMeta,
        lessons = listOf(
            LessonRecord("math_l01", "", "Real Numbers", "", "Chapter", "Chapter 1: Real Numbers", 1),
        ),
        chunks = listOf(
            PackChunk("ex1", "math_l01", "Chapter 1: Real Numbers", "1.2", "", 4, "en", "Example 1: Find HCF of 96 and 404 using prime factorisation.", ChunkType.EXAMPLE),
            PackChunk("ex2", "math_l01", "Chapter 1: Real Numbers", "1.2", "", 5, "en", "Example 2: Find LCM and HCF of 6 and 20.", ChunkType.EXAMPLE),
            PackChunk("ex3", "math_l01", "Chapter 1: Real Numbers", "1.2", "", 6, "en", "Example 3: Prove that √2 is irrational using contradiction.", ChunkType.EXAMPLE),
            PackChunk("c1", "math_l01", "Chapter 1: Real Numbers", "1.2", "", 2, "en", "Concept: Fundamental theorem of arithmetic HCF LCM.", ChunkType.CONCEPT),
        ),
    )

    @Test
    fun `returns only example chunks up to config limit with readable citations`() {
        val cfg = PipelineConfig.DEFAULT.tamilLookup.copy(maxSimilarExamples = 2)
        val provider = KeywordSimilarExamplesProvider({ mathRepo }, cfg)
        val results = provider.findSimilar("HCF prime factorisation of big numbers", limit = 5)
        assertEquals(2, results.size)
        assertTrue(results.all { it.text.contains("Class 10 Math") && it.text.contains("Example") })
        assertFalse(results.any { it.text.contains("ex1") || it.text.contains("ex2") || it.text.contains("Concept:") })
    }

    @Test
    fun `returns empty list when no math pack is installed`() {
        val provider = KeywordSimilarExamplesProvider({ null })
        assertTrue(provider.findSimilar("Find HCF of 12 and 18", limit = 3).isEmpty())
    }
}
