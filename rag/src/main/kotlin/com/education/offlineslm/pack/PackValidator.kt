package com.education.offlineslm.pack

import java.util.Locale

/**
 * Validates v3 pack schema and data integrity on load/install.
 *
 * Errors (pack must NOT be activated):
 * - missing required tables
 * - missing required columns
 * - invalid `chunk_type`
 * - chunks pointing to missing `lesson_id`
 * - duplicate IDs (`chunk_id`, `lesson_id`, `entry_id`)
 * - empty chunk `text`
 * - missing `embedder_id` or `subject_keywords` in `meta`
 *
 * Warning (non-fatal, surfaced in debug panel with `%`):
 * - Tamil chunks lacking `title_en` or `summary_en`
 */
object PackValidator {

    val REQUIRED_TABLES: Set<String> = setOf(
        "meta",
        "chunks",
        "lessons",
        "glossary",
        "glossary_synonyms",
    )

    val REQUIRED_COLUMNS: Map<String, Set<String>> = mapOf(
        "meta" to setOf("key", "value"),
        "chunks" to setOf("chunk_id", "text", "chunk_type", "title_en", "summary_en", "content_language"),
        "lessons" to setOf("lesson_id", "title_ta", "title_en", "author", "genre", "chapter", "first_page"),
        "glossary" to setOf("entry_id", "term", "meaning_ta", "meaning_en", "lesson_id", "page"),
        "glossary_synonyms" to setOf("synonym", "entry_id"),
    )

    fun validate(snapshot: RawPackSnapshot): PackValidationReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        // 1. Required tables
        for (table in REQUIRED_TABLES) {
            if (table !in snapshot.presentTables) {
                errors += "Missing required table: $table"
            }
        }

        // 2. Required columns (for present tables)
        for ((table, cols) in REQUIRED_COLUMNS) {
            if (table !in snapshot.presentTables) continue
            val presentCols = snapshot.tableColumns[table].orEmpty().map { it.lowercase() }.toSet()
            for (col in cols) {
                if (col.lowercase() !in presentCols) {
                    errors += "Missing required column: $table.$col"
                }
            }
        }

        // 3. Required meta keys
        if ("meta" in snapshot.presentTables) {
            val embedderId = snapshot.metaValues["embedder_id"].orEmpty().trim()
            if (embedderId.isEmpty()) {
                errors += "Missing required meta key: embedder_id"
            }
            val subjectKeywords = snapshot.metaValues["subject_keywords"].orEmpty().trim()
            if (subjectKeywords.isEmpty()) {
                errors += "Missing required meta key: subject_keywords"
            }
        }

        // 4. Duplicate lesson IDs
        val lessonIds = mutableSetOf<String>()
        for (lesson in snapshot.rawLessons) {
            if (lesson.lessonId.isBlank()) {
                errors += "Lesson has blank lesson_id"
            } else if (!lessonIds.add(lesson.lessonId)) {
                errors += "Duplicate lesson_id: ${lesson.lessonId}"
            }
        }

        // 5. Duplicate glossary entry IDs
        val entryIds = mutableSetOf<String>()
        for (entry in snapshot.rawGlossary) {
            if (entry.entryId.isBlank()) {
                errors += "Glossary entry '${entry.term}' has blank entry_id"
            } else if (!entryIds.add(entry.entryId)) {
                errors += "Duplicate glossary entry_id: ${entry.entryId}"
            }
        }

        // 6. Chunks checks: duplicates, empty text, invalid chunk_type, dangling lesson_id
        val chunkIds = mutableSetOf<String>()
        var tamilChunkCount = 0
        var missingEnrichmentCount = 0

        for (chunk in snapshot.rawChunks) {
            if (chunk.chunkId.isBlank()) {
                errors += "Chunk has blank chunk_id"
            } else if (!chunkIds.add(chunk.chunkId)) {
                errors += "Duplicate chunk_id: ${chunk.chunkId}"
            }

            if (chunk.text.isBlank()) {
                errors += "Empty chunk text for chunk_id: ${chunk.chunkId}"
            }

            if (ChunkType.fromDbValueOrNull(chunk.chunkType) == null) {
                errors += "Invalid chunk_type '${chunk.chunkType}' for chunk_id: ${chunk.chunkId}"
            }

            val lid = chunk.lessonId?.trim().orEmpty()
            if (lid.isNotEmpty() && "lessons" in snapshot.presentTables && lid !in lessonIds) {
                errors += "Chunk '${chunk.chunkId}' references missing lesson_id: $lid"
            }

            if (chunk.contentLanguage.trim().lowercase() in setOf("ta", "tamil")) {
                tamilChunkCount++
                if (chunk.titleEn.isNullOrBlank() || chunk.summaryEn.isNullOrBlank()) {
                    missingEnrichmentCount++
                }
            }
        }

        // 7. Warning: Tamil chunks lacking title_en or summary_en
        val missingPct = if (tamilChunkCount > 0) {
            100.0 * missingEnrichmentCount / tamilChunkCount
        } else 0.0
        if (missingEnrichmentCount > 0) {
            val pctStr = String.format(Locale.US, "%.1f", missingPct)
            warnings += "$pctStr% of Tamil chunks ($missingEnrichmentCount/$tamilChunkCount) are missing title_en or summary_en enrichment."
        }

        return PackValidationReport(
            errors = errors,
            warnings = warnings,
            missingEnrichmentCount = missingEnrichmentCount,
            totalTamilChunks = tamilChunkCount,
            missingEnrichmentPct = missingPct,
        )
    }

    /**
     * Parses `subject_keywords` stored as a comma-separated string (or JSON array string) in `meta`.
     */
    fun parseSubjectKeywords(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        val trimmed = raw.trim()
        val inner = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        return inner.split(',')
            .map { it.trim().trim('"', '\'').lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
    }
}
