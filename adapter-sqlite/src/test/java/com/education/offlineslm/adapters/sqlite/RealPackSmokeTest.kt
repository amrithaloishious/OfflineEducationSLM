package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.rag.ConfidenceGate
import com.education.offlineslm.rag.ConfidenceGateConfig
import com.education.offlineslm.rag.HybridRetriever
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Smoke test against the split `math_pack.sqlite` and `tamil_pack.sqlite` packs.
 */
class RealPackSmokeTest {

    private fun resolvePacksDir(): File {
        val candidates = listOf(
            File("../pack-builder/packs"),
            File("pack-builder/packs")
        )
        return candidates.firstOrNull {
            File(it, "math_pack.sqlite").exists() && File(it, "tamil_pack.sqlite").exists()
        } ?: File("../pack-builder/packs")
    }

    @Test
    fun realSplitPacks_loadAndRetrieveMathTamilAndGlossary() = runBlocking {
        val packsDir = resolvePacksDir()
        val mathFile = File(packsDir, "math_pack.sqlite")
        val tamilFile = File(packsDir, "tamil_pack.sqlite")
        assumeTrue("Skipping: split packs not found in ${packsDir.absolutePath}", mathFile.exists() && tamilFile.exists())

        val packEmbedderId = "granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)"
        val dummyEmbedder = object : Embedder {
            override val embedderId = packEmbedderId
            override val dimensions = 384
            override suspend fun embed(texts: List<String>): List<FloatArray> =
                texts.map { FloatArray(384) }
        }

        val gate = ConfidenceGate(
            ConfidenceGateConfig(
                minVectorScoreSameLang = 0f,
                minVectorScoreCrossLang = 0f,
                minRrfScore = 0.010f
            )
        )

        SqlitePackProvider(packsDir, driver = JdbcSqliteDriver()).use { provider ->
            val retriever = HybridRetriever(
                embedder = dummyEmbedder,
                packProvider = provider,
                confidenceGate = gate
            )

            // 1. Math pack
            val mathResult = retriever.retrieve("divisibility rational number", "math_pack", limit = 4)
            assertTrue("Expected Math FTS5 hits", mathResult.chunks.isNotEmpty())
            assertEquals("en", mathResult.chunks.first().contentLanguage)
            assertNotNull(mathResult.chunks.first().keywordScore)
            println("Math top hit: ${mathResult.chunks.first().chunkId} | ${mathResult.chunks.first().headingPath}")

            // 2. Tamil pack FTS5
            val tamilResult = retriever.retrieve("தமிழ்", "tamil_pack", limit = 4)
            val tamilHit = tamilResult.chunks.firstOrNull { it.contentLanguage == "ta" && it.keywordScore != null }
            assertNotNull("Expected Tamil FTS5 hits in top 4: ${tamilResult.chunks}", tamilHit)
            println("Tamil top hit: ${tamilHit!!.chunkId} | ${tamilHit.headingPath}")

            // 3. Tamil pack Glossary (EN->TA and TA->TA)
            val kazhaniEn = retriever.retrieve("What is meant by கழனி?", "tamil_pack", limit = 4)
            assertTrue("Expected glossary hit for கழனி: ${kazhaniEn.glossary}", kazhaniEn.glossary.any { it.meaningEn.contains("Paddy field", ignoreCase = true) })
            println("Glossary EN->TA hit: ${kazhaniEn.glossary.first().term} -> ${kazhaniEn.glossary.first().meaningEn}")

            val kazhaniTa = retriever.retrieve("கழனி என்றால் என்ன?", "tamil_pack", limit = 4)
            assertTrue("Expected glossary hit for கழனி in Tamil query: ${kazhaniTa.glossary}", kazhaniTa.glossary.any { it.meaningEn.contains("Paddy field", ignoreCase = true) })
            println("Glossary TA->TA hit: ${kazhaniTa.glossary.first().term} -> ${kazhaniTa.glossary.first().meaningEn}")
        }
    }
}
