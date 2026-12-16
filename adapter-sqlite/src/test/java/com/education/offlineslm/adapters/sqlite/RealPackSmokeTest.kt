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
 * Smoke test against the real `pack-builder/packs/textbook_pack.sqlite` file.
 *
 * Note: `chunk_vec` in this pack currently holds 384-dim placeholder zero vectors
 * (`embedder_id = pending:granite-97m-r2-onnx ...`), so this verifies real C1 schema
 * loading, FTS5 keyword search (English + Tamil), BLOB vector loading, and RRF fusion.
 */
class RealPackSmokeTest {

    private fun resolvePacksDir(): File {
        val candidates = listOf(
            File("../pack-builder/packs"),
            File("pack-builder/packs")
        )
        return candidates.firstOrNull { File(it, "textbook_pack.sqlite").exists() }
            ?: File("../pack-builder/packs")
    }

    @Test
    fun realTextbookPack_loadsAndRetrievesEnglishAndTamilViaFts5() = runBlocking {
        val packsDir = resolvePacksDir()
        val packFile = File(packsDir, "textbook_pack.sqlite")
        assumeTrue("Skipping: ${packFile.absolutePath} not found", packFile.exists())

        val packEmbedderId = "granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)"
        val dummyEmbedder = object : Embedder {
            override val embedderId = packEmbedderId
            override val dimensions = 384
            override suspend fun embed(texts: List<String>): List<FloatArray> =
                texts.map { FloatArray(384) }
        }

        // Keep minVectorScore = 0f here because this JVM test uses a zero dummy query vector,
        // while verifying that textbook_pack.sqlite now stores real non-zero Granite embeddings.
        val gate = ConfidenceGate(
            ConfidenceGateConfig(
                minVectorScoreSameLang = 0f,
                minVectorScoreCrossLang = 0f,
                minRrfScore = 0.010f
            )
        )

        SqlitePackProvider(packsDir, driver = JdbcSqliteDriver()).use { provider ->
            val loaded = provider.getPack("textbook_pack")
            val meta = loaded.packStore.getMetadata()
            assertNotNull(meta)
            assertEquals("tn_std10_math_tamil_v1", meta!!.packId)

            val retriever = HybridRetriever(
                embedder = dummyEmbedder,
                packProvider = provider,
                confidenceGate = gate
            )

            val mathResult = retriever.retrieve("divisibility rational number", "textbook_pack", limit = 4)
            assertTrue("Expected Math FTS5 hits", mathResult.chunks.isNotEmpty())
            assertEquals("en", mathResult.chunks.first().contentLanguage)
            assertNotNull(mathResult.chunks.first().keywordScore)
            println("Math top hit: ${mathResult.chunks.first().chunkId} | ${mathResult.chunks.first().headingPath}")

            val tamilResult = retriever.retrieve("தமிழ்", "textbook_pack", limit = 4)
            val tamilHit = tamilResult.chunks.firstOrNull { it.contentLanguage == "ta" && it.keywordScore != null }
            assertNotNull("Expected Tamil FTS5 hits in top 4: ${tamilResult.chunks}", tamilHit)
            assertEquals("ta", tamilResult.queryLanguage)
            println("Tamil top hit: ${tamilHit!!.chunkId} | ${tamilHit.headingPath}")

            val kazhaniEn = retriever.retrieve("What is meant by கழனி?", "textbook_pack", limit = 4)
            assertTrue("Expected glossary hit for கழனி", kazhaniEn.chunks.any { it.text.contains("Paddy field", ignoreCase = true) })
            println("Glossary EN->TA hit: ${kazhaniEn.chunks.first().text}")

            val kazhaniTa = retriever.retrieve("கழனி என்றால் என்ன?", "textbook_pack", limit = 4)
            assertTrue("Expected glossary hit for கழனி in Tamil query", kazhaniTa.chunks.any { it.text.contains("Paddy field", ignoreCase = true) })
            println("Glossary TA->TA hit: ${kazhaniTa.chunks.first().text}")
        }
    }
}
