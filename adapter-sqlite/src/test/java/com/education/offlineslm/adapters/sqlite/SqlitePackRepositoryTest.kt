package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.KeywordSimilarExamplesProvider
import com.education.offlineslm.pack.PackLoadStatus
import com.education.offlineslm.tamil.TamilDefinitionRoute
import com.education.offlineslm.tamil.TamilLessonFactRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SqlitePackRepositoryTest {

    private fun resolvePacksDir(): File {
        val candidates = listOf(File("../pack-builder/packs"), File("pack-builder/packs"))
        return candidates.firstOrNull { File(it, "tamil_pack_v3.sqlite").exists() }
            ?: File("../pack-builder/packs")
    }

    @Test
    fun realTamilV3Pack_validatesLoadsAndSupportsGlossaryReverseAndLessonLookup() {
        val tamilV3 = File(resolvePacksDir(), "tamil_pack_v3.sqlite")
        assumeTrue("tamil_pack_v3.sqlite not found", tamilV3.exists())

        val conn = JdbcSqliteDriver().open(tamilV3.absolutePath)
        val result = try {
            SqlitePackRepository.openAndValidate(conn, tamilV3.name)
        } finally {
            conn.close()
        }

        assertEquals("Expected VALID_V3, errors=${result.validation.errors}", PackLoadStatus.VALID_V3, result.status)
        assertTrue(result.isUsable)
        assertTrue(result.validation.isValid)
        // Missing title_en/summary_en emitted as % warning (zero fabrication).
        assertEquals(302, result.validation.totalTamilChunks)
        assertEquals(302, result.validation.missingEnrichmentCount)
        assertTrue(result.validation.warnings.any { it.contains("100.0%") })

        val repo = result.repository!!
        assertFalse(repo.isLegacyAdapted)
        assertTrue(repo.meta.subjectKeywords.contains("தமிழ்"))
        assertTrue(repo.getAllLessons().size >= 10)

        // Reverse synonym lookup: கழனி -> வயல்
        val defOut = TamilDefinitionRoute.run("‘கழனி’ பொருள் என்ன?", repo)
        assertTrue("Expected reverse or exact, got ${defOut.lookupLane}", defOut.lookupLane == "reverse" || defOut.lookupLane == "exact")
        assertTrue(defOut.answerCard.body.contains("வயல்"))
        assertTrue(defOut.answerCard.citations.isNotEmpty())
        assertTrue(defOut.answerCard.citations.first().text.contains("Class 10 Tamil"))

        // Lesson fact lookup: quoted Tamil title
        val factOut = TamilLessonFactRoute.run("‘காற்றே வா!’ கவிதையின் ஆசிரியர் யார்?", repo)
        assertFalse(factOut.fallThroughToConcept)
        assertEquals("lesson_table", factOut.lookupLane)
        assertTrue(factOut.answerCard.body.contains("பாரதியார்"))
    }

    @Test
    fun realMathV3Pack_validatesLoadsAndProvidesSimilarExamples() {
        val mathV3 = File(resolvePacksDir(), "math_pack_v3.sqlite")
        assumeTrue("math_pack_v3.sqlite not found", mathV3.exists())

        val conn = JdbcSqliteDriver().open(mathV3.absolutePath)
        val result = try {
            SqlitePackRepository.openAndValidate(conn, mathV3.name)
        } finally {
            conn.close()
        }

        assertEquals("Expected VALID_V3, errors=${result.validation.errors}", PackLoadStatus.VALID_V3, result.status)
        assertTrue(result.isUsable)
        val repo = result.repository!!
        assertTrue(repo.meta.subjectKeywords.contains("math"))

        val exampleHits = repo.searchChunks("HCF prime factorisation", setOf(ChunkType.EXAMPLE), limit = 3)
        assertTrue("Expected solved example chunks in math_pack_v3.sqlite", exampleHits.isNotEmpty())

        val provider = KeywordSimilarExamplesProvider({ repo })
        val citations = provider.findSimilar("Find HCF of 96 and 404", limit = 3)
        assertTrue(citations.isNotEmpty())
        assertTrue(citations.all { it.text.contains("Class 10 Math") })
    }

    @Test
    fun legacyV1Packs_loadSafelyThroughAdapterWithWarning() {
        val packsDir = resolvePacksDir()
        val tamilV1 = File(packsDir, "tamil_pack.sqlite")
        val mathV1 = File(packsDir, "math_pack.sqlite")
        assumeTrue("v1 packs not found", tamilV1.exists() && mathV1.exists())

        for (file in listOf(tamilV1, mathV1)) {
            val conn = JdbcSqliteDriver().open(file.absolutePath)
            val result = try {
                SqlitePackRepository.openAndValidate(conn, file.name)
            } finally {
                conn.close()
            }
            assertEquals("Expected LEGACY_V1_ADAPTED for ${file.name}", PackLoadStatus.LEGACY_V1_ADAPTED, result.status)
            assertTrue(result.isUsable)
            assertNotNull(result.repository)
            assertTrue(result.repository!!.isLegacyAdapted)
            assertTrue(result.validation.warnings.any { it.contains("LegacyPackAdapter") })
        }
    }

    @Test
    fun invalidV3Pack_isRejectedCleanlyWithoutCrashing() {
        val tmpFile = Files.createTempFile("invalid_v3_", ".sqlite").toFile()
        tmpFile.deleteOnExit()
        val driver = JdbcSqliteDriver()
        val writeConn = driver.open(tmpFile.absolutePath)
        try {
            writeConn.prepare("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)").use { it.step() }
            writeConn.prepare("INSERT INTO meta(key,value) VALUES('schema_version','3')").use { it.step() }
            writeConn.prepare("INSERT INTO meta(key,value) VALUES('pack_id','broken_v3')").use { it.step() }
            writeConn.prepare("CREATE TABLE chunks(chunk_id TEXT, text TEXT, chunk_type TEXT, title_en TEXT, summary_en TEXT, content_language TEXT, lesson_id TEXT)").use { it.step() }
            writeConn.prepare("INSERT INTO chunks VALUES('c1','','bad_type','','','ta','missing_l')").use { it.step() }
        } finally {
            writeConn.close()
        }

        val readConn = driver.open(tmpFile.absolutePath)
        val result = try {
            SqlitePackRepository.openAndValidate(readConn, tmpFile.name)
        } finally {
            readConn.close()
        }

        assertEquals(PackLoadStatus.INVALID, result.status)
        assertFalse(result.isUsable)
        val errs = result.validation.errors
        assertTrue(errs.any { it.contains("Missing required table: lessons") })
        assertTrue(errs.any { it.contains("embedder_id") })
        assertTrue(errs.any { it.contains("subject_keywords") })
        assertTrue(errs.any { it.contains("Empty chunk text") })
        assertTrue(errs.any { it.contains("Invalid chunk_type 'bad_type'") })
    }
}
