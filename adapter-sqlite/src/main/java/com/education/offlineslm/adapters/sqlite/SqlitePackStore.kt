package com.education.offlineslm.adapters.sqlite

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import com.education.offlineslm.contracts.GlossaryEntry
import com.education.offlineslm.contracts.KeywordIndex
import com.education.offlineslm.contracts.PackStore
import com.education.offlineslm.contracts.RankedHit
import com.education.offlineslm.contracts.TextbookChunk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * SQLite-backed knowledge pack store and FTS5 BM25 keyword index.
 * Uses androidx.sqlite.driver.bundled.BundledSQLiteDriver so FTS5 is available on all minSdk 24+ devices.
 */
class SqlitePackStore(
    private val dbPath: String
) : PackStore, KeywordIndex, Closeable {

    private val driver = BundledSQLiteDriver()
    private val connectionLock = Any()

    @Volatile
    private var connection: SQLiteConnection? = null

    private fun getConnection(): SQLiteConnection {
        connection?.let { return it }
        synchronized(connectionLock) {
            connection?.let { return it }
            return driver.open(dbPath, SQLITE_OPEN_READONLY).also { connection = it }
        }
    }

    override suspend fun getChunk(chunkId: String): TextbookChunk? = withContext(Dispatchers.IO) {
        synchronized(connectionLock) {
            val conn = getConnection()
            conn.prepare(
                "SELECT chunk_id, chapter, section, heading_path, page, content_language, text " +
                    "FROM chunks WHERE chunk_id = ? LIMIT 1"
            ).use { stmt ->
                stmt.bindText(1, chunkId)
                if (stmt.step()) {
                    TextbookChunk(
                        chunkId = stmt.getText(0),
                        chapter = stmt.getText(1),
                        section = if (stmt.isNull(2)) "" else stmt.getText(2),
                        headingPath = if (stmt.isNull(3)) "" else stmt.getText(3),
                        page = if (stmt.isNull(4)) 0 else stmt.getLong(4).toInt(),
                        contentLanguage = if (stmt.isNull(5)) "en" else stmt.getText(5),
                        text = stmt.getText(6)
                    )
                } else {
                    null
                }
            }
        }
    }

    override suspend fun getChunks(chunkIds: List<String>): List<TextbookChunk> = withContext(Dispatchers.IO) {
        if (chunkIds.isEmpty()) return@withContext emptyList()
        val result = ArrayList<TextbookChunk>(chunkIds.size)
        for (id in chunkIds) {
            getChunk(id)?.let { result.add(it) }
        }
        result
    }

    override suspend fun getMeta(): Map<String, String> = withContext(Dispatchers.IO) {
        synchronized(connectionLock) {
            val map = LinkedHashMap<String, String>()
            val conn = getConnection()
            conn.prepare("SELECT key, value FROM meta").use { stmt ->
                while (stmt.step()) {
                    map[stmt.getText(0)] = stmt.getText(1)
                }
            }
            map
        }
    }

    override suspend fun searchGlossary(query: String, limit: Int): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        val tokens = query.trim().split(Regex("\\s+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return@withContext emptyList()
        synchronized(connectionLock) {
            val list = ArrayList<GlossaryEntry>()
            val conn = getConnection()
            conn.prepare("SELECT term, language, meaning_en, chunk_id FROM glossary").use { stmt ->
                while (stmt.step()) {
                    val term = stmt.getText(0)
                    val lowerTerm = term.lowercase()
                    if (tokens.any { lowerTerm.contains(it.lowercase()) } ||
                        query.lowercase().contains(lowerTerm)
                    ) {
                        list.add(
                            GlossaryEntry(
                                term = term,
                                language = if (stmt.isNull(1)) "en" else stmt.getText(1),
                                meaningEn = if (stmt.isNull(2)) "" else stmt.getText(2),
                                chunkId = if (stmt.isNull(3)) "" else stmt.getText(3)
                            )
                        )
                        if (list.size >= limit) break
                    }
                }
            }
            list
        }
    }

    override suspend fun search(query: String, limit: Int): List<RankedHit> = withContext(Dispatchers.IO) {
        val ftsQuery = buildSafeFtsQuery(query)
        if (ftsQuery.isEmpty()) return@withContext emptyList()

        synchronized(connectionLock) {
            val hits = ArrayList<RankedHit>()
            val conn = getConnection()
            val sql = """
                SELECT c.chunk_id, -bm25(chunks_fts) AS score
                FROM chunks_fts
                JOIN chunks c ON chunks_fts.rowid = c.rowid
                WHERE chunks_fts MATCH ?
                ORDER BY bm25(chunks_fts) ASC
                LIMIT ?
            """.trimIndent()
            try {
                conn.prepare(sql).use { stmt ->
                    stmt.bindText(1, ftsQuery)
                    stmt.bindLong(2, limit.toLong())
                    while (stmt.step()) {
                        hits.add(
                            RankedHit(
                                chunkId = stmt.getText(0),
                                score = stmt.getDouble(1).toFloat()
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                // Fallback LIKE search if FTS query syntax fails on unusual Unicode punctuation
                return@withContext fallbackLikeSearch(conn, query, limit)
            }
            if (hits.size < 4 && query.any { it.code in 0x0B80..0x0BFF }) {
                val extra = fallbackLikeSearch(conn, query, limit)
                val seen = hits.mapTo(HashSet()) { it.chunkId }
                for (h in extra) {
                    if (seen.add(h.chunkId)) hits.add(h)
                }
            }
            hits.take(limit)
        }
    }

    private fun fallbackLikeSearch(conn: SQLiteConnection, query: String, limit: Int): List<RankedHit> {
        val terms = query.trim().split(Regex("\\s+")).filter { it.length >= 2 }.take(4)
        if (terms.isEmpty()) return emptyList()
        val hits = ArrayList<RankedHit>()
        conn.prepare("SELECT chunk_id, text FROM chunks LIMIT 500").use { stmt ->
            while (stmt.step()) {
                val id = stmt.getText(0)
                val text = stmt.getText(1).lowercase()
                val matches = terms.count { text.contains(it.lowercase()) }
                if (matches > 0) {
                    hits.add(RankedHit(id, matches.toFloat()))
                }
            }
        }
        return hits.sortedByDescending { it.score }.take(limit)
    }

    suspend fun loadAllVectors(): Map<String, FloatArray> = withContext(Dispatchers.IO) {
        synchronized(connectionLock) {
            val vectors = LinkedHashMap<String, FloatArray>()
            val conn = getConnection()
            conn.prepare("SELECT chunk_id, embedding FROM chunk_vec").use { stmt ->
                while (stmt.step()) {
                    val id = stmt.getText(0)
                    val bytes = stmt.getBlob(1)
                    if (bytes.size >= 4) {
                        val floats = FloatArray(bytes.size / 4)
                        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
                        // Check if vector is non-zero (in case pack vectors are pending)
                        var normSq = 0f
                        for (v in floats) normSq += v * v
                        if (normSq > 1e-6f) {
                            vectors[id] = floats
                        }
                    }
                }
            }
            vectors
        }
    }

    override fun close() {
        synchronized(connectionLock) {
            connection?.close()
            connection = null
        }
    }

    companion object {
        fun buildSafeFtsQuery(raw: String): String {
            val cleaned = raw
                .replace(Regex("[\\p{Punct}&&[^_]]+"), " ")
                .trim()
            if (cleaned.isEmpty()) return ""
            val terms = cleaned
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
                .distinct()
                .take(8)
            if (terms.isEmpty()) return ""
            // Quote each term and join with OR so partial matches rank via BM25
            return terms.joinToString(" OR ") { "\"${it.replace("\"", "")}\"" }
        }
    }
}
