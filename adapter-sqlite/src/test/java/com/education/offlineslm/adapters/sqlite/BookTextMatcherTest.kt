package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.InMemoryPackRepository
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackMeta
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pipeline.Pipeline
import com.education.offlineslm.pipeline.PipelineConfig
import com.education.offlineslm.pipeline.Route
import com.education.offlineslm.retrieval.BookMatchType
import com.education.offlineslm.retrieval.BookTextMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class BookTextMatcherTest {

    @Test
    fun realPacks_exactAndNearMatchEnAndTa_plusTenNegativeNearMisses() {
        val repoRoot = findRepoRoot()
        val packsDir = repoRoot.resolve("pack-builder/packs")
        val tamilV3 = packsDir.resolve("tamil_pack_v3.sqlite").toFile()
        val mathV3 = packsDir.resolve("math_pack_v3.sqlite").toFile()
        assumeTrue("v3 packs not found in $packsDir", tamilV3.exists() && mathV3.exists())

        val mathRepo = openRepo(mathV3)
        val tamilRepo = openRepo(tamilV3)

        // Pick a real non-exercise sentence from math_pack_v3
        val mathChunk = mathRepo.getAllChunks().first {
            it.chunkType in setOf(ChunkType.CONCEPT, ChunkType.EXAMPLE) && it.text.length > 60
        }
        val mathSentence = mathChunk.text.split('.', '\n')
            .map { it.trim() }
            .first { it.length >= 25 && it.split(' ').size >= 5 && it.any(Char::isLetter) }

        val mathPack = mathRepo.meta.toPackInfo()
        val tamilPack = tamilRepo.meta.toPackInfo()
        val repos = mapOf(mathPack.id to mathRepo, tamilPack.id to tamilRepo)
        val pipeline = Pipeline(repositoryProvider = { repos[it.id] })

        val mathRes = pipeline.run(mathSentence, mathPack, listOf(mathPack, tamilPack))
        assertTrue(
            "Expected EXACT or NEAR bookMatch for math sentence '$mathSentence', got ${mathRes.debugTrace.bookMatch}",
            mathRes.debugTrace.bookMatch in setOf("EXACT", "NEAR"),
        )
        assertEquals(null, mathRes.debugTrace.route) // bypassed SLM & engine
        assertTrue(mathRes.answerCard.citations.isNotEmpty())

        // Pick a real non-exercise sentence from tamil_pack_v3
        val tamilChunk = tamilRepo.getAllChunks().first {
            it.chunkType in setOf(ChunkType.CONCEPT, ChunkType.EXAMPLE) && it.text.length > 60
        }
        val tamilSentence = tamilChunk.text.split('.', '\n')
            .map { it.trim() }
            .first { it.length >= 20 && it.split(' ').size >= 4 && it.any { c -> c.code in 0x0B80..0x0BFF } }

        val tamilRes = pipeline.run(tamilSentence, tamilPack, listOf(mathPack, tamilPack))
        assertTrue(
            "Expected EXACT or NEAR bookMatch for tamil sentence '$tamilSentence', got ${tamilRes.debugTrace.bookMatch}",
            tamilRes.debugTrace.bookMatch in setOf("EXACT", "NEAR"),
        )
        assertEquals(null, tamilRes.debugTrace.route)

        // 10 negative near-misses (short queries, altered numbers, unrelated sentences)
        val negatives = listOf(
            "2 + 3",
            "what is HCF",
            "what is a prime number",
            "solve 2x + 3 = 11",
            "find the area of a circle in space",
            "explain photosynthesis in green leaves",
            "Euclid division lemma applies to matrices and vectors",
            "தமிழ் இலக்கணம் ஐந்து வகைப்படும் ஆனால் இது வேறு",
            "calculate 15% of 240",
            "who won the cricket world cup in 2011",
        )
        for (neg in negatives) {
            val m = BookTextMatcher.match(neg, mathRepo, PipelineConfig.DEFAULT)
            assertEquals("Expected NONE for negative '$neg', got ${m.matchType}", BookMatchType.NONE, m.matchType)
            val t = BookTextMatcher.match(neg, tamilRepo, PipelineConfig.DEFAULT)
            assertEquals("Expected NONE for negative '$neg', got ${t.matchType}", BookMatchType.NONE, t.matchType)
        }
    }

    @Test
    fun exerciseChunkMatch_prependsBannerAndContinuesToMathEngine() {
        val meta = PackMeta(
            packId = "math_pack",
            displayName = "Class 10 Math",
            subject = "Math",
            language = "en",
            gradeClass = "10",
            embedderId = "none",
            subjectKeywords = setOf("math"),
            schemaVersion = 3,
        )
        val repo = InMemoryPackRepository(
            meta = meta,
            chunks = listOf(
                PackChunk(
                    chunkId = "ex_1",
                    chapter = "Chapter 2",
                    section = "Exercise 2.1",
                    page = 42,
                    contentLanguage = "en",
                    chunkType = ChunkType.EXERCISE,
                    text = "1. Find the HCF of 12 and 18 using Euclid's algorithm.",
                ),
            ),
        )
        val pack = meta.toPackInfo()
        val pipeline = Pipeline(repositoryProvider = { repo })
        val res = pipeline.run("Find the HCF of 12 and 18 using Euclid's algorithm", pack)
        assertEquals(BookMatchType.EXACT.name, res.debugTrace.bookMatch)
        assertEquals(Route.MATH_ENGINE, res.debugTrace.route)
        assertTrue(res.answerCard.body.startsWith("This question is in your textbook ("))
        assertTrue(res.answerCard.body.contains("6"))
    }

    private fun openRepo(file: java.io.File): PackRepository {
        val conn = JdbcSqliteDriver().open(file.absolutePath)
        val res = try {
            SqlitePackRepository.openAndValidate(conn, file.name)
        } finally {
            conn.close()
        }
        assertTrue("Expected valid pack ${file.name}", res.isUsable)
        return res.repository!!
    }

    private fun findRepoRoot(): Path {
        var dir: Path? = Paths.get("").toAbsolutePath()
        while (dir != null) {
            if (Files.exists(dir.resolve("golden_set"))) return dir
            dir = dir.parent
        }
        error("Could not locate repo root")
    }
}
