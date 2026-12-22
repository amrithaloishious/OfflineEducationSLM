package com.education.offlineslm.adapters.sqlite

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.education.offlineslm.pack.ChunkType
import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.InMemoryPackRepository
import com.education.offlineslm.pack.LessonMatchHit
import com.education.offlineslm.pack.LessonRecord
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pack.PackLoadResult
import com.education.offlineslm.pack.PackLoadStatus
import com.education.offlineslm.pack.PackMeta
import com.education.offlineslm.pack.PackRepository
import com.education.offlineslm.pack.PackValidationReport
import com.education.offlineslm.pack.PackValidator
import com.education.offlineslm.pack.RawPackSnapshot
import com.education.offlineslm.pack.SynonymHit
import com.education.offlineslm.pack.InMemoryPackVectorStore
import com.education.offlineslm.pack.KeywordSearchField
import com.education.offlineslm.pack.KeywordSearchHit
import com.education.offlineslm.pack.PackVectorStore
import com.education.offlineslm.pipeline.PipelineConfig
import com.vector.BruteforceIndex

/**
 * Real SQLite implementation of the pure-Kotlin [PackRepository] interface.
 *
 * - For `schema_version >= 3`: validates via [PackValidator] before activating.
 *   Invalid packs are never activated and return [PackLoadStatus.INVALID] with full error details.
 * - For `schema_version < 3` (legacy v1 packs): loads safely through [LegacyPackAdapter]
 *   with a warning and never crashes the app.
 */
class SqlitePackRepository private constructor(
    override val meta: PackMeta,
    override val validationReport: PackValidationReport,
    override val isLegacyAdapted: Boolean,
    private val delegate: InMemoryPackRepository,
) : PackRepository {

    override val vectorStore: PackVectorStore? get() = delegate.vectorStore

    override fun getLessonById(lessonId: String): LessonRecord? = delegate.getLessonById(lessonId)

    override fun getAllLessons(): List<LessonRecord> = delegate.getAllLessons()

    override fun getAllChunks(): List<PackChunk> = delegate.getAllChunks()

    override fun getAllGlossaryEntries(): List<GlossaryEntry> = delegate.getAllGlossaryEntries()

    override fun searchLessonsByTitle(
        query: String,
        config: PipelineConfig.TamilLookupConfig,
    ): List<LessonMatchHit> = delegate.searchLessonsByTitle(query, config)

    override fun lookupGlossaryExact(term: String): List<GlossaryEntry> =
        delegate.lookupGlossaryExact(term)

    override fun lookupGlossarySynonyms(term: String): List<SynonymHit> =
        delegate.lookupGlossarySynonyms(term)

    override fun searchChunks(
        query: String,
        chunkTypes: Set<ChunkType>,
        limit: Int,
        config: PipelineConfig.TamilLookupConfig,
    ): List<KeywordSearchHit> = delegate.searchChunks(query, chunkTypes, limit, config)

    override fun searchPreindexedField(
        query: String,
        chunkTypes: Set<ChunkType>,
        field: KeywordSearchField,
        limit: Int,
        config: PipelineConfig.TamilLookupConfig,
        minScoreOverride: Double,
        preExtractedTerms: List<String>?,
    ): List<KeywordSearchHit> = delegate.searchPreindexedField(
        query = query,
        chunkTypes = chunkTypes,
        field = field,
        limit = limit,
        config = config,
        minScoreOverride = minScoreOverride,
        preExtractedTerms = preExtractedTerms,
    )

    override fun getChunkById(chunkId: String): PackChunk? = delegate.getChunkById(chunkId)

    companion object {
        /**
         * Opens a SQLite pack file using [BundledSQLiteDriver], validates (v3) or adapts (v1),
         * closes the connection cleanly, and returns [PackLoadResult]. Never throws on bad packs.
         */
        fun openAndValidateFile(
            filePath: String,
            sourceFileName: String = filePath.substringAfterLast('/').substringAfterLast('\\'),
        ): PackLoadResult {
            return try {
                val conn = BundledSQLiteDriver().open(filePath)
                try {
                    openAndValidate(conn, sourceFileName)
                } finally {
                    runCatching { conn.close() }
                }
            } catch (t: Throwable) {
                PackLoadResult(
                    sourceFileName = sourceFileName,
                    status = PackLoadStatus.INVALID,
                    meta = null,
                    repository = null,
                    validation = PackValidationReport(
                        errors = listOf("Failed to open pack '$sourceFileName': ${t.message ?: t::class.simpleName}"),
                    ),
                )
            }
        }

        fun openAndValidate(
            connection: SQLiteConnection,
            sourceFileName: String,
        ): PackLoadResult {
            return try {
                val presentTables = readTableNames(connection)
                val tableColumns = presentTables.associateWith { readTableColumns(connection, it) }
                val metaValues = if ("meta" in presentTables) readMetaValues(connection) else emptyMap()
                val schemaVersion = metaValues["schema_version"]?.trim()?.toIntOrNull() ?: 1

                if (schemaVersion >= 3) {
                    loadV3(connection, sourceFileName, presentTables, tableColumns, metaValues)
                } else {
                    LegacyPackAdapter.adapt(connection, sourceFileName, presentTables, tableColumns, metaValues)
                }
            } catch (t: Throwable) {
                PackLoadResult(
                    sourceFileName = sourceFileName,
                    status = PackLoadStatus.INVALID,
                    meta = null,
                    repository = null,
                    validation = PackValidationReport(
                        errors = listOf("Failed to read pack '$sourceFileName': ${t.message ?: t::class.simpleName}"),
                    ),
                )
            }
        }

        private fun loadV3(
            connection: SQLiteConnection,
            sourceFileName: String,
            presentTables: Set<String>,
            tableColumns: Map<String, Set<String>>,
            metaValues: Map<String, String>,
        ): PackLoadResult {
            val rawChunks = if ("chunks" in presentTables) {
                readRawChunks(connection, tableColumns["chunks"].orEmpty())
            } else {
                emptyList()
            }
            val rawLessons = if ("lessons" in presentTables) {
                readLessons(connection, tableColumns["lessons"].orEmpty())
            } else {
                emptyList()
            }
            val rawGlossary = if ("glossary" in presentTables) {
                readGlossaryV3(connection, tableColumns["glossary"].orEmpty())
            } else {
                emptyList()
            }
            val rawSynonyms = if ("glossary_synonyms" in presentTables) {
                readSynonyms(connection, tableColumns["glossary_synonyms"].orEmpty())
            } else {
                emptyList()
            }

            val snapshot = RawPackSnapshot(
                presentTables = presentTables,
                tableColumns = tableColumns,
                metaValues = metaValues,
                rawChunks = rawChunks,
                rawLessons = rawLessons,
                rawGlossary = rawGlossary,
                rawSynonymPairs = rawSynonyms,
            )

            val report = PackValidator.validate(snapshot)
            if (!report.isValid) {
                return PackLoadResult(
                    sourceFileName = sourceFileName,
                    status = PackLoadStatus.INVALID,
                    meta = null,
                    repository = null,
                    validation = report,
                )
            }

            val meta = PackMeta(
                packId = metaValues["pack_id"].orEmpty().ifBlank { sourceFileName.removeSuffix(".sqlite") },
                displayName = metaValues["display_name"].orEmpty()
                    .ifBlank { metaValues["subject"].orEmpty() }
                    .ifBlank { metaValues["pack_id"].orEmpty() },
                subject = metaValues["subject"].orEmpty().ifBlank { metaValues["display_name"].orEmpty() },
                language = metaValues["language"].orEmpty().ifBlank { "en" },
                gradeClass = metaValues["class"].orEmpty(),
                embedderId = metaValues["embedder_id"].orEmpty(),
                subjectKeywords = PackValidator.parseSubjectKeywords(metaValues["subject_keywords"]),
                schemaVersion = metaValues["schema_version"]?.toIntOrNull() ?: 3,
                version = metaValues["version"].orEmpty(),
                unicodeNormalization = metaValues["unicode_normalization"].orEmpty().ifBlank { "NFC" },
            )

            val fullChunks = readFullChunksV3(connection, tableColumns["chunks"].orEmpty())
            val synonymsByEntryId = rawSynonyms.groupBy({ it.second }, { it.first })
            val enrichedGlossary = rawGlossary.map { entry ->
                val combinedSyns = (entry.synonyms + synonymsByEntryId[entry.entryId].orEmpty()).distinct()
                entry.copy(synonyms = combinedSyns)
            }

            val vectorStore = if ("chunk_vec" in presentTables) {
                readVectorStore(connection, meta.embedderId)
            } else {
                null
            }

            val delegate = InMemoryPackRepository(
                meta = meta,
                chunks = fullChunks,
                lessons = rawLessons,
                glossaryEntries = enrichedGlossary,
                synonymPairs = rawSynonyms,
                validationReport = report,
                isLegacyAdapted = false,
                vectorStore = vectorStore,
            )

            return PackLoadResult(
                sourceFileName = sourceFileName,
                status = PackLoadStatus.VALID_V3,
                meta = meta,
                repository = SqlitePackRepository(meta, report, isLegacyAdapted = false, delegate = delegate),
                validation = report,
            )
        }

        private fun readTableNames(connection: SQLiteConnection): Set<String> {
            val out = linkedSetOf<String>()
            connection.prepare("SELECT name FROM sqlite_master WHERE type='table'").use { stmt ->
                while (stmt.step()) {
                    if (!stmt.isNull(0)) out += stmt.getText(0)
                }
            }
            return out
        }

        private fun readTableColumns(connection: SQLiteConnection, table: String): Set<String> {
            val safe = table.replace("\"", "\"\"")
            val out = linkedSetOf<String>()
            connection.prepare("PRAGMA table_info(\"$safe\")").use { stmt ->
                while (stmt.step()) {
                    if (!stmt.isNull(1)) out += stmt.getText(1)
                }
            }
            return out
        }

        private fun readMetaValues(connection: SQLiteConnection): Map<String, String> {
            val map = linkedMapOf<String, String>()
            connection.prepare("SELECT key, value FROM meta").use { stmt ->
                while (stmt.step()) {
                    if (!stmt.isNull(0)) {
                        map[stmt.getText(0)] = if (stmt.isNull(1)) "" else stmt.getText(1)
                    }
                }
            }
            return map
        }

        private fun readRawChunks(
            connection: SQLiteConnection,
            cols: Set<String>,
        ): List<RawPackSnapshot.RawChunkRow> {
            val colList = listOf(
                if ("chunk_id" in cols) "chunk_id" else "''",
                if ("lesson_id" in cols) "lesson_id" else "NULL",
                if ("chunk_type" in cols) "chunk_type" else "NULL",
                if ("content_language" in cols) "content_language" else "''",
                if ("text" in cols) "text" else "''",
                if ("title_en" in cols) "title_en" else "NULL",
                if ("summary_en" in cols) "summary_en" else "NULL",
            ).joinToString(", ")

            val rows = mutableListOf<RawPackSnapshot.RawChunkRow>()
            connection.prepare("SELECT $colList FROM chunks").use { stmt ->
                while (stmt.step()) {
                    rows += RawPackSnapshot.RawChunkRow(
                        chunkId = stmt.safeText(0),
                        lessonId = stmt.nullableText(1),
                        chunkType = stmt.nullableText(2),
                        contentLanguage = stmt.safeText(3),
                        text = stmt.safeText(4),
                        titleEn = stmt.nullableText(5),
                        summaryEn = stmt.nullableText(6),
                    )
                }
            }
            return rows
        }

        private fun readFullChunksV3(
            connection: SQLiteConnection,
            cols: Set<String>,
        ): List<PackChunk> {
            val colList = listOf(
                "chunk_id",
                if ("lesson_id" in cols) "lesson_id" else "NULL",
                if ("chapter" in cols) "chapter" else "''",
                if ("section" in cols) "section" else "''",
                if ("heading_path" in cols) "heading_path" else "''",
                if ("page" in cols) "page" else "0",
                if ("content_language" in cols) "content_language" else "'en'",
                "text",
                "chunk_type",
                if ("title_en" in cols) "title_en" else "''",
                if ("summary_en" in cols) "summary_en" else "''",
            ).joinToString(", ")

            val out = mutableListOf<PackChunk>()
            connection.prepare("SELECT $colList FROM chunks").use { stmt ->
                while (stmt.step()) {
                    val ct = ChunkType.fromDbValueOrNull(stmt.nullableText(8)) ?: ChunkType.CONCEPT
                    out += PackChunk(
                        chunkId = stmt.safeText(0),
                        lessonId = stmt.nullableText(1)?.takeIf { it.isNotBlank() },
                        chapter = stmt.safeText(2),
                        section = stmt.safeText(3),
                        headingPath = stmt.safeText(4),
                        page = if (stmt.isNull(5)) 0 else stmt.getInt(5),
                        contentLanguage = stmt.safeText(6).ifBlank { "en" },
                        text = stmt.safeText(7),
                        chunkType = ct,
                        titleEn = stmt.safeText(9),
                        summaryEn = stmt.safeText(10),
                    )
                }
            }
            return out
        }

        private fun readLessons(
            connection: SQLiteConnection,
            cols: Set<String>,
        ): List<LessonRecord> {
            val colList = listOf(
                if ("lesson_id" in cols) "lesson_id" else "''",
                if ("title_ta" in cols) "title_ta" else "''",
                if ("title_en" in cols) "title_en" else "''",
                if ("author" in cols) "author" else "''",
                if ("genre" in cols) "genre" else "''",
                if ("chapter" in cols) "chapter" else "''",
                if ("first_page" in cols) "first_page" else "0",
            ).joinToString(", ")

            val out = mutableListOf<LessonRecord>()
            connection.prepare("SELECT $colList FROM lessons").use { stmt ->
                while (stmt.step()) {
                    out += LessonRecord(
                        lessonId = stmt.safeText(0),
                        titleTa = stmt.safeText(1),
                        titleEn = stmt.safeText(2),
                        author = stmt.safeText(3),
                        genre = stmt.safeText(4),
                        chapter = stmt.safeText(5),
                        firstPage = if (stmt.isNull(6)) 0 else stmt.getInt(6),
                    )
                }
            }
            return out
        }

        private fun readGlossaryV3(
            connection: SQLiteConnection,
            cols: Set<String>,
        ): List<GlossaryEntry> {
            val colList = listOf(
                if ("entry_id" in cols) "entry_id" else "''",
                if ("term" in cols) "term" else "''",
                if ("meaning_ta" in cols) "meaning_ta" else "''",
                if ("meaning_en" in cols) "meaning_en" else "''",
                if ("lesson_id" in cols) "lesson_id" else "NULL",
                if ("page" in cols) "page" else "NULL",
            ).joinToString(", ")

            val out = mutableListOf<GlossaryEntry>()
            connection.prepare("SELECT $colList FROM glossary").use { stmt ->
                while (stmt.step()) {
                    out += GlossaryEntry(
                        entryId = stmt.safeText(0),
                        term = stmt.safeText(1),
                        meaningTa = stmt.safeText(2),
                        meaningEn = stmt.safeText(3),
                        lessonId = stmt.nullableText(4)?.takeIf { it.isNotBlank() },
                        page = if (stmt.isNull(5)) null else stmt.getInt(5),
                    )
                }
            }
            return out
        }

        private fun readSynonyms(
            connection: SQLiteConnection,
            cols: Set<String>,
        ): List<Pair<String, String>> {
            if ("synonym" !in cols || "entry_id" !in cols) return emptyList()
            val out = mutableListOf<Pair<String, String>>()
            connection.prepare("SELECT synonym, entry_id FROM glossary_synonyms").use { stmt ->
                while (stmt.step()) {
                    val syn = stmt.safeText(0)
                    val eid = stmt.safeText(1)
                    if (syn.isNotBlank() && eid.isNotBlank()) out += syn to eid
                }
            }
            return out
        }

        internal fun readVectorStore(connection: SQLiteConnection, embedderId: String): PackVectorStore? {
            return try {
                val map = HashMap<String, FloatArray>()
                connection.prepare("SELECT chunk_id, embedding FROM chunk_vec").use { stmt ->
                    while (stmt.step()) {
                        val cid = stmt.safeText(0)
                        val blob = if (stmt.isNull(1)) null else stmt.getBlob(1)
                        if (cid.isNotBlank() && blob != null && blob.size >= 4 && blob.size % 4 == 0) {
                            map[cid] = BruteforceIndex.floatArrayFromLittleEndianBytes(blob)
                        }
                    }
                }
                if (map.isEmpty()) null else InMemoryPackVectorStore(embedderId = embedderId, vectors = map)
            } catch (_: Throwable) {
                null
            }
        }

        internal fun createFromDelegate(
            meta: PackMeta,
            report: PackValidationReport,
            isLegacyAdapted: Boolean,
            delegate: InMemoryPackRepository,
        ): SqlitePackRepository = SqlitePackRepository(meta, report, isLegacyAdapted, delegate)
    }
}

/**
 * Compatibility adapter for legacy v1 SQLite packs (no `lessons`, `glossary_synonyms`,
 * `chunk_type`, `subject_keywords`, etc.). Always loads read-only with a warning and never crashes.
 */
object LegacyPackAdapter {
    private val SYNONYM_SPLIT_REGEX = Regex("[,;]+")
    private val PAREN_EN_REGEX = Regex("^(.*?)\\s*\\(([^)]+)\\)\\s*$")

    fun adapt(
        connection: SQLiteConnection,
        sourceFileName: String,
        presentTables: Set<String>,
        tableColumns: Map<String, Set<String>>,
        metaValues: Map<String, String>,
    ): PackLoadResult {
        if ("meta" !in presentTables || "chunks" !in presentTables) {
            val missing = listOf("meta", "chunks").filter { it !in presentTables }
            return PackLoadResult(
                sourceFileName = sourceFileName,
                status = PackLoadStatus.INVALID,
                meta = null,
                repository = null,
                validation = PackValidationReport(
                    errors = listOf("Legacy pack '$sourceFileName' is missing required tables: ${missing.joinToString()}"),
                ),
            )
        }

        val packId = metaValues["pack_id"].orEmpty().ifBlank { sourceFileName.removeSuffix(".sqlite") }
        val isTamil = packId.contains("tamil", ignoreCase = true) ||
            sourceFileName.contains("tamil", ignoreCase = true)
        val defaultSubject = if (isTamil) "Tamil" else "Math"
        val defaultLang = if (isTamil) "ta" else "en"
        val meta = PackMeta(
            packId = packId,
            displayName = metaValues["display_name"].orEmpty().ifBlank { "Class 10 $defaultSubject" },
            subject = metaValues["subject"].orEmpty().ifBlank { defaultSubject },
            language = metaValues["language"].orEmpty().ifBlank { defaultLang },
            gradeClass = metaValues["class"].orEmpty().ifBlank { "10" },
            embedderId = metaValues["embedder_id"].orEmpty().ifBlank { "legacy-unknown" },
            subjectKeywords = PackValidator.parseSubjectKeywords(metaValues["subject_keywords"])
                .ifEmpty { if (isTamil) setOf("tamil", "தமிழ்") else setOf("math", "mathematics") },
            schemaVersion = metaValues["schema_version"]?.toIntOrNull() ?: 1,
            version = metaValues["version"].orEmpty(),
            unicodeNormalization = metaValues["unicode_normalization"].orEmpty().ifBlank { "NFC" },
        )

        val chunkCols = tableColumns["chunks"].orEmpty()
        val chunks = mutableListOf<PackChunk>()
        val sql = buildString {
            append("SELECT chunk_id, ")
            append(if ("chapter" in chunkCols) "chapter" else "''").append(", ")
            append(if ("section" in chunkCols) "section" else "''").append(", ")
            append(if ("heading_path" in chunkCols) "heading_path" else "''").append(", ")
            append(if ("page" in chunkCols) "page" else "0").append(", ")
            append(if ("content_language" in chunkCols) "content_language" else "'$defaultLang'").append(", ")
            append("text FROM chunks")
        }
        connection.prepare(sql).use { stmt ->
            while (stmt.step()) {
                val chapter = stmt.safeText(1)
                val section = stmt.safeText(2)
                val heading = stmt.safeText(3)
                val text = stmt.safeText(6)
                if (text.isBlank()) continue
                chunks += PackChunk(
                    chunkId = stmt.safeText(0),
                    chapter = chapter,
                    section = section,
                    headingPath = heading,
                    page = if (stmt.isNull(4)) 0 else stmt.getInt(4),
                    contentLanguage = stmt.safeText(5).ifBlank { defaultLang },
                    text = text,
                    chunkType = inferChunkType(chapter, section, heading, text),
                )
            }
        }

        val glossaryEntries = mutableListOf<GlossaryEntry>()
        val synonymPairs = mutableListOf<Pair<String, String>>()
        if ("glossary" in presentTables) {
            val gCols = tableColumns["glossary"].orEmpty()
            val gSql = buildString {
                append("SELECT term, ")
                append(if ("meaning_en" in gCols) "meaning_en" else "''").append(", ")
                append(if ("chunk_id" in gCols) "chunk_id" else "''").append(" FROM glossary")
            }
            var idx = 0
            connection.prepare(gSql).use { stmt ->
                while (stmt.step()) {
                    idx++
                    val term = stmt.safeText(0)
                    val packedMeaning = stmt.safeText(1)
                    if (term.isBlank()) continue
                    val entryId = "legacy_g_$idx"
                    val parsed = parseLegacyPackedMeaning(packedMeaning)
                    glossaryEntries += GlossaryEntry(
                        entryId = entryId,
                        term = term,
                        meaningTa = parsed.meaningTa,
                        meaningEn = parsed.meaningEn,
                        page = null,
                        synonyms = parsed.synonyms,
                    )
                    for (syn in parsed.synonyms) {
                        synonymPairs += syn to entryId
                    }
                }
            }
        }

        val tamilCount = chunks.count { it.contentLanguage.lowercase() in setOf("ta", "tamil") }
        val warnings = mutableListOf(
            "Loaded legacy v${meta.schemaVersion} pack '$sourceFileName' via LegacyPackAdapter (no lessons table; best-effort glossary parsing)."
        )
        if (tamilCount > 0) {
            warnings += "100.0% of Tamil chunks ($tamilCount/$tamilCount) are missing title_en or summary_en enrichment."
        }
        val report = PackValidationReport(
            errors = emptyList(),
            warnings = warnings,
            missingEnrichmentCount = tamilCount,
            totalTamilChunks = tamilCount,
            missingEnrichmentPct = if (tamilCount > 0) 100.0 else 0.0,
        )

        val vectorStore = if ("chunk_vec" in presentTables) {
            SqlitePackRepository.readVectorStore(connection, meta.embedderId)
        } else {
            null
        }

        val delegate = InMemoryPackRepository(
            meta = meta,
            chunks = chunks,
            lessons = emptyList(),
            glossaryEntries = glossaryEntries,
            synonymPairs = synonymPairs,
            validationReport = report,
            isLegacyAdapted = true,
            vectorStore = vectorStore,
        )

        return PackLoadResult(
            sourceFileName = sourceFileName,
            status = PackLoadStatus.LEGACY_V1_ADAPTED,
            meta = meta,
            repository = SqlitePackRepository.createFromDelegate(meta, report, isLegacyAdapted = true, delegate = delegate),
            validation = report,
        )
    }

    private data class ParsedMeaning(
        val meaningTa: String,
        val meaningEn: String,
        val synonyms: List<String>,
    )

    private fun parseLegacyPackedMeaning(raw: String): ParsedMeaning {
        val parts = raw.split("|")
        val main = parts[0].trim()
        val syns = mutableListOf<String>()
        if (parts.size > 1) {
            val synPart = parts.drop(1).joinToString("|")
                .substringAfter(":", "")
                .trim()
            syns += synPart.split(SYNONYM_SPLIT_REGEX)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }
        val paren = PAREN_EN_REGEX.matchEntire(main)
        return if (paren != null) {
            ParsedMeaning(
                meaningTa = paren.groupValues[1].trim(),
                meaningEn = paren.groupValues[2].trim(),
                synonyms = syns,
            )
        } else {
            val hasTamil = main.any { it.code in 0x0B80..0x0BFF }
            ParsedMeaning(
                meaningTa = if (hasTamil) main else "",
                meaningEn = if (hasTamil) "" else main,
                synonyms = syns,
            )
        }
    }

    private fun inferChunkType(chapter: String, section: String, heading: String, text: String): ChunkType {
        val combined = "$chapter $section $heading".lowercase()
        return when {
            "q&a" in combined || "கேள்விகள்" in combined || "வினா" in combined || "மதிப்பீடு" in combined -> ChunkType.QA
            "exercise" in combined || "பயிற்சி" in combined -> ChunkType.EXERCISE
            "example" in combined || "எடுத்துக்காட்டு" in combined -> ChunkType.EXAMPLE
            text.trimStart().startsWith("example", ignoreCase = true) -> ChunkType.EXAMPLE
            else -> ChunkType.CONCEPT
        }
    }
}

private fun SQLiteStatement.safeText(index: Int): String =
    if (isNull(index)) "" else getText(index)

private fun SQLiteStatement.nullableText(index: Int): String? =
    if (isNull(index)) null else getText(index)
