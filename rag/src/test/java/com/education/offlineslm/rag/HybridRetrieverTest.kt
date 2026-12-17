package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.contracts.GlossaryEntry
import com.education.offlineslm.contracts.KeywordIndex
import com.education.offlineslm.contracts.LoadedPack
import com.education.offlineslm.contracts.PackMetadata
import com.education.offlineslm.contracts.PackProvider
import com.education.offlineslm.contracts.PackStore
import com.education.offlineslm.contracts.RankedHit
import com.education.offlineslm.contracts.TextbookChunk
import com.education.offlineslm.contracts.VectorIndex
import com.education.offlineslm.contracts.VectorSearchResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridRetrieverTest {

    private val fakeEmbedder = object : Embedder {
        override val embedderId = "granite-97m-r2-int8-cls-384"
        override val dimensions = 3
        override suspend fun embed(texts: List<String>) = texts.map { floatArrayOf(1f, 0f, 0f) }
    }

    private fun makePack(
        packId: String,
        embedderId: String = "granite-97m-r2-int8-cls-384",
        chunks: List<TextbookChunk>,
        keywordHits: List<RankedHit>,
        vectorHits: List<VectorSearchResult>
    ): LoadedPack {
        val chunkMap = chunks.associateBy { it.chunkId }
        return LoadedPack(
            packId = packId,
            packStore = object : PackStore {
                override suspend fun getMetadata() = PackMetadata(packId, "1.0", embedderId)
                override suspend fun getChunk(chunkId: String) = chunkMap[chunkId]
                override suspend fun getChunks(chunkIds: List<String>) = chunkIds.mapNotNull { chunkMap[it] }
            },
            keywordIndex = object : KeywordIndex {
                override suspend fun search(query: String, limit: Int) = keywordHits.take(limit)
            },
            vectorIndex = object : VectorIndex {
                override suspend fun search(embedding: FloatArray, limit: Int) = vectorHits.take(limit)
            }
        )
    }

    @Test
    fun retrieve_fusesEnrichesAndPassesGate() = runBlocking {
        val pack = makePack(
            packId = "math10",
            chunks = listOf(
                TextbookChunk(
                    chunkId = "math10_c01_s01",
                    chapter = "Real Numbers",
                    text = "Euclid's division lemma states...",
                    headingPath = "Chapter 1 > Euclid's Lemma",
                    page = 3,
                    contentLanguage = "en"
                )
            ),
            keywordHits = listOf(RankedHit("math10_c01_s01", 9.2f)),
            vectorHits = listOf(VectorSearchResult("math10_c01_s01", "", 0.82f))
        )

        val retriever = HybridRetriever(
            embedder = fakeEmbedder,
            packProvider = object : PackProvider {
                override suspend fun getPack(packId: String) = pack
            }
        )

        val result = retriever.retrieve("What is Euclid's lemma?", "math10", limit = 4)

        assertTrue(result.passedGate)
        assertEquals(ConfidenceLevel.HIGH, result.confidenceLevel)
        assertFalse(result.needsUserFeedback)
        assertFalse(result.isCrossLanguage)
        assertEquals("en", result.queryLanguage)
        assertEquals(1, result.chunks.size)
        assertEquals("Chapter 1 > Euclid's Lemma", result.chunks[0].headingPath)
        assertEquals(3, result.chunks[0].page)
    }

    @Test
    fun retrieve_moderateConfidence_setsUncertainAndNeedsFeedback() = runBlocking {
        val pack = makePack(
            packId = "math10",
            chunks = listOf(
                TextbookChunk("math10_c02_s01", "Polynomials", "Degree of a polynomial...", contentLanguage = "en")
            ),
            keywordHits = emptyList(),
            vectorHits = listOf(VectorSearchResult("math10_c02_s01", "", 0.45f))
        )

        val retriever = HybridRetriever(
            embedder = fakeEmbedder,
            packProvider = object : PackProvider {
                override suspend fun getPack(packId: String) = pack
            }
        )

        val result = retriever.retrieve("Explain polynomials", "math10", limit = 4)

        assertTrue(result.passedGate)
        assertEquals(ConfidenceLevel.UNCERTAIN, result.confidenceLevel)
        assertTrue(result.needsUserFeedback)
    }

    @Test
    fun retrieve_detectsCrossLanguageAndLowConfidenceFallback() = runBlocking {
        val pack = makePack(
            packId = "tamil10",
            chunks = listOf(
                TextbookChunk("ta_c01_s01", "இயல் 1", "தமிழ் உரை", contentLanguage = "ta")
            ),
            keywordHits = emptyList(),
            vectorHits = listOf(VectorSearchResult("ta_c01_s01", "தமிழ் உரை", 0.20f))
        )

        val retriever = HybridRetriever(
            embedder = fakeEmbedder,
            packProvider = object : PackProvider {
                override suspend fun getPack(packId: String) = pack
            }
        )

        val result = retriever.retrieve("What is Tamil grammar?", "tamil10", limit = 4)

        assertTrue(result.isCrossLanguage)
        assertFalse(result.passedGate)
    }

    @Test
    fun retrieve_glossaryMatch_worksForAnyLanguage() = runBlocking {
        val frenchPack = LoadedPack(
            packId = "french10",
            packStore = object : PackStore {
                override suspend fun getMetadata() = PackMetadata("french10", "1.0", fakeEmbedder.embedderId)
                override suspend fun getChunk(chunkId: String) = null
                override suspend fun getChunks(chunkIds: List<String>) = emptyList<TextbookChunk>()
                override suspend fun searchGlossary(query: String, limit: Int): List<GlossaryEntry> {
                    return if (query.contains("bonjour", ignoreCase = true)) {
                        listOf(GlossaryEntry("bonjour", "fr", "Hello / Good day", "fr_c01_s01"))
                    } else {
                        emptyList()
                    }
                }
            },
            keywordIndex = object : KeywordIndex {
                override suspend fun search(query: String, limit: Int) = emptyList<RankedHit>()
            },
            vectorIndex = object : VectorIndex {
                override suspend fun search(embedding: FloatArray, limit: Int) = emptyList<VectorSearchResult>()
            }
        )

        val retriever = HybridRetriever(
            embedder = fakeEmbedder,
            packProvider = object : PackProvider {
                override suspend fun getPack(packId: String) = frenchPack
            }
        )

        val result = retriever.retrieve("What does bonjour mean?", "french10", limit = 4)
        assertTrue(result.passedGate)
        assertTrue(result.chunks.isEmpty())
        assertEquals(1, result.glossary.size)
        assertEquals("bonjour", result.glossary.first().term)
        assertEquals("Hello / Good day", result.glossary.first().meaningEn)
        assertFalse(result.debugTrace!!.gateDecision!!.passed)
    }

    @Test
    fun retrieve_nonDefinitionQuery_skipsGlossaryAndGatesOnChunksOnly() = runBlocking {
        var glossaryCalled = false
        val pack = LoadedPack(
            packId = "math10",
            packStore = object : PackStore {
                override suspend fun getMetadata() = PackMetadata("math10", "1.0", fakeEmbedder.embedderId)
                override suspend fun getChunk(chunkId: String) = null
                override suspend fun getChunks(chunkIds: List<String>) =
                    (1..4).map { i -> TextbookChunk("c_$i", "Ch 1", "Chunk $i", contentLanguage = "en") }
                override suspend fun searchGlossary(query: String, limit: Int): List<GlossaryEntry> {
                    glossaryCalled = true
                    return listOf(GlossaryEntry("prime", "en", "Prime number"))
                }
            },
            keywordIndex = object : KeywordIndex {
                override suspend fun search(query: String, limit: Int) =
                    (1..4).map { i -> RankedHit("c_$i", 5f - i) }
            },
            vectorIndex = object : VectorIndex {
                override suspend fun search(embedding: FloatArray, limit: Int) =
                    (1..4).map { i -> VectorSearchResult("c_$i", "Chunk $i", 0.7f - i * 0.05f) }
            }
        )

        val retriever = HybridRetriever(
            embedder = fakeEmbedder,
            packProvider = object : PackProvider {
                override suspend fun getPack(packId: String) = pack
            }
        )

        val result = retriever.retrieve("Find the HCF of 12 and 18", "math10", limit = 4)
        assertFalse(glossaryCalled)
        assertTrue(result.glossary.isEmpty())
        assertEquals(4, result.chunks.size)
    }

    @Test(expected = IllegalStateException::class)
    fun retrieve_embedderMismatch_throws() {
        runBlocking {
            val pack = makePack(
                packId = "old_pack",
                embedderId = "some-other-embedder",
                chunks = emptyList(),
                keywordHits = emptyList(),
                vectorHits = emptyList()
            )
            val retriever = HybridRetriever(
                embedder = fakeEmbedder,
                packProvider = object : PackProvider {
                    override suspend fun getPack(packId: String) = pack
                }
            )
            retriever.retrieve("Hello", "old_pack")
        }
    }

    @Test
    fun retrieve_populatesDebugTraceWithTop5PerLaneGateAndTimings() = runBlocking {
        val pack = LoadedPack(
            packId = "math10",
            packStore = object : PackStore {
                override suspend fun getMetadata() = PackMetadata("math10", "1.0", fakeEmbedder.embedderId)
                override suspend fun getChunk(chunkId: String) = null
                override suspend fun getChunks(chunkIds: List<String>) = listOf(
                    TextbookChunk("kw_1", "Ch 1", "HCF by Euclid's algorithm", contentLanguage = "en")
                )
                override suspend fun searchGlossary(query: String, limit: Int): List<GlossaryEntry> =
                    (1..6).map { i ->
                        GlossaryEntry("term_$i", "en", "meaning_$i", "gl_$i")
                    }.take(limit)
            },
            keywordIndex = object : KeywordIndex {
                override suspend fun search(query: String, limit: Int) =
                    (1..6).map { i -> RankedHit("kw_$i", 10f - i) }
            },
            vectorIndex = object : VectorIndex {
                override suspend fun search(embedding: FloatArray, limit: Int) =
                    (1..6).map { i -> VectorSearchResult("vec_$i", "text_$i", 0.9f - i * 0.05f) }
            }
        )

        val retriever = HybridRetriever(
            embedder = fakeEmbedder,
            packProvider = object : PackProvider {
                override suspend fun getPack(packId: String) = pack
            }
        )

        val result = retriever.retrieve("What is HCF?", "math10", limit = 4)
        val trace = result.debugTrace
        assertTrue(trace != null)
        assertEquals("math10", trace!!.packId)
        assertEquals("en", trace.detectedLanguage)
        assertEquals(5, trace.keywordTop5.size)
        assertEquals("kw_1", trace.keywordTop5[0].chunkId)
        assertEquals(9f, trace.keywordTop5[0].score)
        assertEquals("math10", trace.keywordTop5[0].packId)
        assertEquals(5, trace.vectorTop5.size)
        assertEquals("vec_1", trace.vectorTop5[0].chunkId)
        assertEquals("math10", trace.vectorTop5[0].packId)
        assertEquals(5, trace.glossaryTop5.size)
        assertEquals("term_1", trace.glossaryTop5[0].term)
        assertEquals("math10", trace.glossaryTop5[0].packId)
        assertTrue(trace.gateDecision != null)
        assertTrue(trace.timingsMs.totalMs >= 0L)
    }
}
