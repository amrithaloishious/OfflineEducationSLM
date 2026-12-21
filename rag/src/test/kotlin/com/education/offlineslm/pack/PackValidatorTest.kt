package com.education.offlineslm.pack

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackValidatorTest {

    private fun validSnapshot(
        chunks: List<RawPackSnapshot.RawChunkRow> = listOf(
            RawPackSnapshot.RawChunkRow(
                chunkId = "c1",
                lessonId = "l1",
                chunkType = "concept",
                contentLanguage = "ta",
                text = "தமிழ் செம்மொழி.",
                titleEn = "Classical Tamil",
                summaryEn = "Tamil is a classical language.",
            ),
        ),
        presentTables: Set<String> = PackValidator.REQUIRED_TABLES,
        tableColumns: Map<String, Set<String>> = PackValidator.REQUIRED_COLUMNS,
        metaValues: Map<String, String> = mapOf(
            "pack_id" to "tamil_v3",
            "embedder_id" to "granite-97m-r2",
            "subject_keywords" to "tamil,தமிழ்,poem",
        ),
        lessons: List<LessonRecord> = listOf(
            LessonRecord(lessonId = "l1", titleTa = "அன்னை மொழியே", titleEn = "Annai Mozhiye", author = "பெருஞ்சித்திரனார்", genre = "கவிதைப்பேழை", chapter = "இயல் 1", firstPage = 2),
        ),
        glossary: List<GlossaryEntry> = listOf(
            GlossaryEntry(entryId = "g1", term = "கழனி", meaningTa = "வயல்", meaningEn = "Paddy field", lessonId = "l1", page = 3),
        ),
        synonyms: List<Pair<String, String>> = listOf("வயல்" to "g1"),
    ) = RawPackSnapshot(presentTables, tableColumns, metaValues, chunks, lessons, glossary, synonyms)

    @Test
    fun `valid v3 pack passes with zero errors and zero warnings`() {
        val report = PackValidator.validate(validSnapshot())
        assertTrue(report.isValid, "Expected valid, got: ${report.errors}")
        assertTrue(report.warnings.isEmpty())
    }

    @Test
    fun `missing required table is reported as error`() {
        val report = PackValidator.validate(validSnapshot(presentTables = PackValidator.REQUIRED_TABLES - "lessons"))
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("Missing required table: lessons") })
    }

    @Test
    fun `missing required column is reported as error`() {
        val cols = PackValidator.REQUIRED_COLUMNS.toMutableMap()
        cols["chunks"] = cols["chunks"]!! - "chunk_type"
        val report = PackValidator.validate(validSnapshot(tableColumns = cols))
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("chunks.chunk_type") })
    }

    @Test
    fun `invalid chunk_type is reported as error`() {
        val report = PackValidator.validate(
            validSnapshot(
                chunks = listOf(
                    RawPackSnapshot.RawChunkRow("c1", "l1", "poem_bogus", "ta", "text", "t", "s"),
                ),
            ),
        )
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("Invalid chunk_type 'poem_bogus'") })
    }

    @Test
    fun `dangling lesson_id is reported as error`() {
        val report = PackValidator.validate(
            validSnapshot(
                chunks = listOf(
                    RawPackSnapshot.RawChunkRow("c1", "missing_lesson", "concept", "ta", "text", "t", "s"),
                ),
            ),
        )
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("missing lesson_id: missing_lesson") })
    }

    @Test
    fun `duplicate chunk lesson and glossary IDs are reported as errors`() {
        val report = PackValidator.validate(
            validSnapshot(
                chunks = listOf(
                    RawPackSnapshot.RawChunkRow("dup", "l1", "concept", "ta", "a", "t", "s"),
                    RawPackSnapshot.RawChunkRow("dup", "l1", "concept", "ta", "b", "t", "s"),
                ),
                lessons = listOf(
                    LessonRecord("l1", "A"),
                    LessonRecord("l1", "B"),
                ),
                glossary = listOf(
                    GlossaryEntry("g1", "t1"),
                    GlossaryEntry("g1", "t2"),
                ),
            ),
        )
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("Duplicate chunk_id: dup") })
        assertTrue(report.errors.any { it.contains("Duplicate lesson_id: l1") })
        assertTrue(report.errors.any { it.contains("Duplicate glossary entry_id: g1") })
    }

    @Test
    fun `empty chunk text is reported as error`() {
        val report = PackValidator.validate(
            validSnapshot(
                chunks = listOf(
                    RawPackSnapshot.RawChunkRow("c1", "l1", "concept", "ta", "   ", "t", "s"),
                ),
            ),
        )
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("Empty chunk text") })
    }

    @Test
    fun `missing embedder_id and subject_keywords are reported as errors`() {
        val report = PackValidator.validate(validSnapshot(metaValues = mapOf("pack_id" to "x")))
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.contains("embedder_id") })
        assertTrue(report.errors.any { it.contains("subject_keywords") })
    }

    @Test
    fun `tamil chunks lacking title_en or summary_en emit percentage warning`() {
        val report = PackValidator.validate(
            validSnapshot(
                chunks = listOf(
                    RawPackSnapshot.RawChunkRow("c1", "l1", "concept", "ta", "ஒன்று", "", ""),
                    RawPackSnapshot.RawChunkRow("c2", "l1", "concept", "ta", "இரண்டு", "Two", "Summary"),
                ),
            ),
        )
        assertTrue(report.isValid)
        assertEquals(1, report.missingEnrichmentCount)
        assertEquals(2, report.totalTamilChunks)
        assertEquals(50.0, report.missingEnrichmentPct)
        assertTrue(report.warnings.any { it.contains("50.0%") })
    }
}
