package com.education.offlineslm.adapters.sqlite

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.rag.HybridRetriever
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SqlitePackIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testEmbedderId = "granite-97m-r2-int8-cls-384"

    private fun toLittleEndianBytes(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vector) buffer.putFloat(v)
        return buffer.array()
    }

    private fun createTestPack(
        packId: String,
        rows: List<TestChunkRow>
    ): File {
        val dbFile = File(tempFolder.root, "$packId.sqlite")
        val driver = JdbcSqliteDriver()
        driver.open(dbFile.absolutePath).use { conn ->
            conn.prepare(
                """
                CREATE TABLE chunks(
                    chunk_id TEXT PRIMARY KEY,
                    chapter TEXT,
                    section TEXT,
                    heading_path TEXT,
                    page INTEGER,
                    content_language TEXT,
                    text TEXT
                )
                """.trimIndent()
            ).use { it.step() }

            conn.prepare(
                """
                CREATE VIRTUAL TABLE chunks_fts USING fts5(
                    text,
                    heading_path,
                    content='chunks',
                    content_rowid='rowid'
                )
                """.trimIndent()
            ).use { it.step() }

            conn.prepare(
                "CREATE TABLE chunk_vec(chunk_id TEXT PRIMARY KEY, embedding BLOB)"
            ).use { it.step() }

            conn.prepare(
                "CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)"
            ).use { it.step() }

            val metaEntries = mapOf(
                "pack_id" to packId,
                "version" to "1.0",
                "embedder_id" to testEmbedderId,
                "chunking_version" to "1",
                "schema_version" to "1"
            )
            for ((k, v) in metaEntries) {
                conn.prepare("INSERT INTO meta(key, value) VALUES (?, ?)").use { stmt ->
                    stmt.bindText(1, k)
                    stmt.bindText(2, v)
                    stmt.step()
                }
            }

            for (row in rows) {
                conn.prepare(
                    """
                    INSERT INTO chunks(chunk_id, chapter, section, heading_path, page, content_language, text)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent()
                ).use { stmt ->
                    stmt.bindText(1, row.chunkId)
                    stmt.bindText(2, row.chapter)
                    stmt.bindText(3, row.section)
                    stmt.bindText(4, row.headingPath)
                    stmt.bindInt(5, row.page)
                    stmt.bindText(6, row.language)
                    stmt.bindText(7, row.text)
                    stmt.step()
                }

                conn.prepare(
                    "INSERT INTO chunk_vec(chunk_id, embedding) VALUES (?, ?)"
                ).use { stmt ->
                    stmt.bindText(1, row.chunkId)
                    stmt.bindBlob(2, toLittleEndianBytes(row.embedding))
                    stmt.step()
                }
            }

            conn.prepare(
                "INSERT INTO chunks_fts(rowid, text, heading_path) SELECT rowid, text, heading_path FROM chunks"
            ).use { it.step() }
        }
        return dbFile
    }

    private data class TestChunkRow(
        val chunkId: String,
        val chapter: String,
        val section: String,
        val headingPath: String,
        val page: Int,
        val language: String,
        val text: String,
        val embedding: FloatArray
    )

    @Test
    fun sanitizer_handlesPunctuationSafely() {
        val expr = FtsQuerySanitizer.toMatchExpression("What is Ohm's law? (V=IR)")
        assertTrue(expr.contains("\"What\""))
        assertTrue(expr.contains("\"Ohm's\""))
        assertTrue(expr.contains("\"law\""))
        assertTrue(expr.contains(" OR "))
    }

    @Test
    fun sqlitePackProvider_and_hybridRetriever_workEndToEndWithFts5AndVectors() = runBlocking {
        createTestPack(
            packId = "math10",
            rows = listOf(
                TestChunkRow(
                    chunkId = "math10_c01_s01",
                    chapter = "Chapter 1",
                    section = "1.2",
                    headingPath = "Chapter 1 > Euclid's Division Lemma",
                    page = 4,
                    language = "en",
                    text = "Given positive integers a and b, there exist unique integers q and r.",
                    embedding = floatArrayOf(1f, 0f, 0f)
                ),
                TestChunkRow(
                    chunkId = "math10_c02_s01",
                    chapter = "Chapter 2",
                    section = "2.1",
                    headingPath = "Chapter 2 > Polynomials",
                    page = 20,
                    language = "en",
                    text = "A polynomial of degree two is called a quadratic polynomial.",
                    embedding = floatArrayOf(0f, 1f, 0f)
                )
            )
        )

        createTestPack(
            packId = "tamil10",
            rows = listOf(
                TestChunkRow(
                    chunkId = "ta10_c01_s01",
                    chapter = "இயல் 1",
                    section = "1.1",
                    headingPath = "இயல் 1 > தமிழ் மொழி",
                    page = 2,
                    language = "ta",
                    text = "தமிழ் மிகவும் பழமையான செம்மொழி ஆகும்.",
                    embedding = floatArrayOf(0f, 0f, 1f)
                )
            )
        )

        val fakeEmbedder = object : Embedder {
            override val embedderId = testEmbedderId
            override val dimensions = 3
            override suspend fun embed(texts: List<String>): List<FloatArray> {
                return texts.map { q ->
                    when {
                        q.contains("Euclid", ignoreCase = true) -> floatArrayOf(1f, 0f, 0f)
                        q.contains("செம்மொழி") -> floatArrayOf(0f, 0f, 1f)
                        else -> floatArrayOf(0f, 1f, 0f)
                    }
                }
            }
        }

        SqlitePackProvider(tempFolder.root, driver = JdbcSqliteDriver()).use { provider ->
            val retriever = HybridRetriever(
                embedder = fakeEmbedder,
                packProvider = provider
            )

            // 1. English hybrid query on math10
            val mathResult = retriever.retrieve("Explain Euclid's division lemma?", "math10", limit = 2)
            assertTrue(mathResult.passedGate)
            assertEquals(ConfidenceLevel.HIGH, mathResult.confidenceLevel)
            assertEquals("math10_c01_s01", mathResult.chunks.first().chunkId)
            assertNotNull(mathResult.chunks.first().keywordScore)
            assertNotNull(mathResult.chunks.first().vectorScore)
            assertEquals(4, mathResult.chunks.first().page)

            // 2. Switch pack to tamil10 and query in Tamil
            val tamilResult = retriever.retrieve("தமிழ் செம்மொழி", "tamil10", limit = 2)
            assertTrue(tamilResult.passedGate)
            assertEquals("ta", tamilResult.queryLanguage)
            assertEquals("ta10_c01_s01", tamilResult.chunks.first().chunkId)
            assertNotNull(tamilResult.chunks.first().keywordScore)
        }
    }
}
