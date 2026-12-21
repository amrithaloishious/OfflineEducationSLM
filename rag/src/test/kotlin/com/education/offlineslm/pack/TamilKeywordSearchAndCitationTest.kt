package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PipelineConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TamilKeywordSearchAndCitationTest {

    private val config = PipelineConfig.DEFAULT.tamilLookup

    @Test
    fun `citation builder produces readable text without internal IDs`() {
        val meta = PackMeta(
            packId = "tn_std10_tamil_v3",
            displayName = "Class 10 Tamil",
            subject = "Tamil",
            language = "ta",
            gradeClass = "10",
            embedderId = "granite",
            subjectKeywords = setOf("tamil"),
            schemaVersion = 3,
        )
        val c1 = CitationBuilder.build(meta, "Lesson 1", 14)
        assertEquals("Class 10 Tamil › Lesson 1 › p.14", c1.text)

        val badLabel = CitationBuilder.build(meta, "chunk_001_ab", 5)
        assertFalse(badLabel.text.contains("chunk_001_ab"))
        assertEquals("Class 10 Tamil › p.5", badLabel.text)
    }

    @Test
    fun `tokenization normalizes NFC strips punctuation and removes stop words`() {
        val tokens = TamilKeywordSearch.tokenize("‘கழனி’, ‘பரிதி’ ஆகிய சொற்களின் பொருள் யாது?", config)
        assertTrue("கழனி" in tokens)
        assertTrue("பரிதி" in tokens)
        assertFalse("பொருள்" in tokens)
        assertFalse("யாது" in tokens)
    }

    @Test
    fun `suffix stripping matches inflected Tamil forms on both index and query`() {
        val stemPlural = TamilKeywordSearch.stemToken("கழனிகள்", config)
        val stemLocative = TamilKeywordSearch.stemToken("கழனியில்", config)
        assertEquals("கழனி", stemPlural)
        assertTrue(stemLocative.startsWith("கழனி"))

        val chunks = listOf(
            PackChunk(
                chunkId = "c1",
                text = "விவசாயிகள் கழனிகளில் நெல் பயிரிடுகின்றனர். காற்று வீசுகிறது.",
                chunkType = ChunkType.CONCEPT,
                contentLanguage = "ta",
            ),
            PackChunk(
                chunkId = "c2",
                text = "கடலில் முத்துகள் கிடைக்கின்றன.",
                chunkType = ChunkType.CONCEPT,
                contentLanguage = "ta",
            ),
        )
        val hits = TamilKeywordSearch.search("கழனி", chunks, limit = 3, config = config)
        assertTrue(hits.isNotEmpty())
        assertEquals("c1", hits.first().chunk.chunkId)
        assertTrue(hits.first().bestSentence.contains("கழனிகளில்"))
        assertFalse(hits.first().bestSentence.contains("காற்று வீசுகிறது"))
    }
}
