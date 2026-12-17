package com.education.offlineslm.adapters.sqlite

import androidx.sqlite.SQLiteConnection
import com.education.offlineslm.contracts.GlossaryEntry
import com.education.offlineslm.contracts.PackMetadata
import com.education.offlineslm.contracts.PackStore
import com.education.offlineslm.contracts.RankedHit
import com.education.offlineslm.contracts.TextbookChunk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.Normalizer

/**
 * [PackStore] backed by an open SQLite pack connection (C1 schema).
 */
class SqlitePackStore(
    private val connection: SQLiteConnection,
    private val mutex: Mutex = Mutex()
) : PackStore {

    override suspend fun getMetadata(): PackMetadata? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val map = HashMap<String, String>()
            connection.prepare("SELECT key, value FROM meta").use { stmt ->
                while (stmt.step()) {
                    map[stmt.getText(0)] = stmt.getText(1)
                }
            }
            val packId = map["pack_id"] ?: return@withContext null
            val embedderId = map["embedder_id"] ?: return@withContext null
            PackMetadata(
                packId = packId,
                version = map["version"] ?: "1",
                embedderId = embedderId,
                chunkingVersion = map["chunking_version"] ?: "1",
                schemaVersion = map["schema_version"] ?: "1"
            )
        }
    }

    override suspend fun getChunk(chunkId: String): TextbookChunk? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val sql = """
                SELECT chunk_id, chapter, text, section, heading_path, page, content_language
                FROM chunks
                WHERE chunk_id = ?
                LIMIT 1
            """.trimIndent()

            connection.prepare(sql).use { stmt ->
                stmt.bindText(1, chunkId)
                if (!stmt.step()) return@withContext null
                TextbookChunk(
                    chunkId = stmt.getText(0),
                    chapter = if (stmt.isNull(1)) "" else stmt.getText(1),
                    text = if (stmt.isNull(2)) "" else stmt.getText(2),
                    section = if (stmt.isNull(3)) "" else stmt.getText(3),
                    headingPath = if (stmt.isNull(4)) "" else stmt.getText(4),
                    page = if (stmt.isNull(5)) 0 else stmt.getInt(5),
                    contentLanguage = if (stmt.isNull(6)) "en" else stmt.getText(6)
                )
            }
        }
    }

    override suspend fun getChunks(chunkIds: List<String>): List<TextbookChunk> =
        withContext(Dispatchers.IO) {
            if (chunkIds.isEmpty()) return@withContext emptyList()

            mutex.withLock {
                val placeholders = chunkIds.joinToString(",") { "?" }
                val sql = """
                    SELECT chunk_id, chapter, text, section, heading_path, page, content_language
                    FROM chunks
                    WHERE chunk_id IN ($placeholders)
                """.trimIndent()

                val results = ArrayList<TextbookChunk>(chunkIds.size)
                connection.prepare(sql).use { stmt ->
                    chunkIds.forEachIndexed { index, id ->
                        stmt.bindText(index + 1, id)
                    }
                    while (stmt.step()) {
                        results.add(
                            TextbookChunk(
                                chunkId = stmt.getText(0),
                                chapter = if (stmt.isNull(1)) "" else stmt.getText(1),
                                text = if (stmt.isNull(2)) "" else stmt.getText(2),
                                section = if (stmt.isNull(3)) "" else stmt.getText(3),
                                headingPath = if (stmt.isNull(4)) "" else stmt.getText(4),
                                page = if (stmt.isNull(5)) 0 else stmt.getInt(5),
                                contentLanguage = if (stmt.isNull(6)) "en" else stmt.getText(6)
                            )
                        )
                    }
                }
                results
            }
        }

    override suspend fun searchGlossary(
        query: String,
        limit: Int
    ): List<GlossaryEntry> = withContext(Dispatchers.IO) {
        if (limit <= 0 || query.isBlank()) return@withContext emptyList()

        val normalizedQuery = Normalizer.normalize(query, Normalizer.Form.NFC)
            .trim()
            .lowercase()
        val tokens = normalizedQuery
            .split(WHITESPACE_REGEX)
            .map { it.replace(STRIP_PUNCTUATION_REGEX, "") }
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .distinct()
            .take(12)

        if (tokens.isEmpty()) return@withContext emptyList()

        mutex.withLock {
            val hasTable = connection.prepare(
                "SELECT 1 FROM sqlite_master WHERE type='table' AND name='glossary' LIMIT 1"
            ).use { it.step() }
            if (!hasTable) return@withContext emptyList()

            // Only match meaning_en for non-ASCII (e.g. Tamil) synonym lookups so English
            // question words don't match unrelated definitions containing common words.
            val synonymTokens = tokens
                .filter { token -> token.length >= 3 && token.any { it.code > 127 } }
                .take(4)

            val tokenPlaceholders = tokens.joinToString(",") { "?" }
            val synonymConditions = synonymTokens.joinToString(" OR ") { "LOWER(meaning_en) LIKE '%' || ? || '%'" }

            val whereClauses = buildList {
                add("LOWER(term) IN ($tokenPlaceholders)")
                add("(LENGTH(term) >= 3 AND ? LIKE '%' || LOWER(term) || '%')")
                if (synonymConditions.isNotEmpty()) add("($synonymConditions)")
            }.joinToString(" OR ")

            val sql = """
                SELECT DISTINCT term, language, meaning_en, chunk_id,
                    CASE WHEN LOWER(term) IN ($tokenPlaceholders) OR (LENGTH(term) >= 3 AND ? LIKE '%' || LOWER(term) || '%')
                         THEN 0 ELSE 1 END AS match_priority
                FROM glossary
                WHERE $whereClauses
                ORDER BY match_priority ASC, LENGTH(term) DESC
                LIMIT ?
            """.trimIndent()

            val results = ArrayList<GlossaryEntry>(limit)
            connection.prepare(sql).use { stmt ->
                var paramIdx = 1
                // CASE expression params
                for (token in tokens) stmt.bindText(paramIdx++, token)
                stmt.bindText(paramIdx++, normalizedQuery)
                // WHERE clause params
                for (token in tokens) stmt.bindText(paramIdx++, token)
                stmt.bindText(paramIdx++, normalizedQuery)
                for (syn in synonymTokens) stmt.bindText(paramIdx++, syn)
                stmt.bindInt(paramIdx, limit)

                while (stmt.step()) {
                    results.add(
                        GlossaryEntry(
                            term = if (stmt.isNull(0)) "" else stmt.getText(0),
                            language = if (stmt.isNull(1)) "en" else stmt.getText(1),
                            meaningEn = if (stmt.isNull(2)) "" else stmt.getText(2),
                            chunkId = if (stmt.isNull(3)) "" else stmt.getText(3)
                        )
                    )
                }
            }
            results
        }
    }

    private companion object {
        val WHITESPACE_REGEX = Regex("\\s+")
        val STRIP_PUNCTUATION_REGEX = Regex("^[\\p{Punct}]+|[\\p{Punct}]+$")
        val STOP_WORDS = setOf(
            "what", "is", "are", "of", "by", "mean", "meant", "means", "meaning",
            "define", "definition", "the", "and", "for", "with", "from", "that",
            "this", "was", "does", "do",
            "என்ன", "என்றால்", "பொருள்", "குறித்து", "ஆகிய", "சொற்களின்", "சொல்",
            "யாது", "என்பதன்", "கூறு", "கூறுக", "எழுது", "எது"
        )
    }
}
