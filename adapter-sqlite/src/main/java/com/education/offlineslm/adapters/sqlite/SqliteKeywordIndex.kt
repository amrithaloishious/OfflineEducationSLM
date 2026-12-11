package com.education.offlineslm.adapters.sqlite

import androidx.sqlite.SQLiteConnection
import com.education.offlineslm.contracts.KeywordIndex
import com.education.offlineslm.contracts.KeywordSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * [KeywordIndex] backed by SQLite FTS5 (`chunks_fts`) with BM25 ranking.
 *
 * Uses `BundledSQLiteDriver` (in [SqlitePackProvider]) because Android's built-in
 * SQLite does not enable FTS5 on all devices.
 */
class SqliteKeywordIndex(
    private val connection: SQLiteConnection,
    private val mutex: Mutex = Mutex()
) : KeywordIndex {

    override suspend fun search(
        query: String,
        limit: Int
    ): List<KeywordSearchResult> = withContext(Dispatchers.IO) {
        if (limit <= 0) return@withContext emptyList()

        val matchExpr = FtsQuerySanitizer.toMatchExpression(query)
        if (matchExpr.isEmpty()) return@withContext emptyList()

        mutex.withLock {
            // SQLite FTS5 bm25() returns negative values where more negative = better match.
            val sql = """
                SELECT c.chunk_id, c.text, -bm25(chunks_fts) AS score
                FROM chunks_fts
                JOIN chunks c ON c.rowid = chunks_fts.rowid
                WHERE chunks_fts MATCH ?
                ORDER BY bm25(chunks_fts) ASC
                LIMIT ?
            """.trimIndent()

            val results = ArrayList<KeywordSearchResult>(limit)
            connection.prepare(sql).use { stmt ->
                stmt.bindText(1, matchExpr)
                stmt.bindInt(2, limit)
                while (stmt.step()) {
                    results.add(
                        KeywordSearchResult(
                            chunkId = stmt.getText(0),
                            text = if (stmt.isNull(1)) "" else stmt.getText(1),
                            score = stmt.getDouble(2).toFloat()
                        )
                    )
                }
            }
            results
        }
    }
}
