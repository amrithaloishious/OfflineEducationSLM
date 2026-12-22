package com.education.offlineslm.pack

import com.education.offlineslm.pipeline.PackInfo

/**
 * Allowed v3 chunk types stored in SQLite `chunks.chunk_type`.
 */
enum class ChunkType(val dbValue: String) {
    CONCEPT("concept"),
    EXAMPLE("example"),
    EXERCISE("exercise"),
    QA("qa"),
    ;

    companion object {
        fun fromDbValueOrNull(raw: String?): ChunkType? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase()
            return entries.firstOrNull { it.dbValue == norm }
        }
    }
}

/**
 * Pack metadata stored in SQLite `meta` key-value table (v3).
 */
data class PackMeta(
    val packId: String,
    val displayName: String,
    val subject: String,
    val language: String,
    val gradeClass: String,
    val embedderId: String,
    val subjectKeywords: Set<String>,
    val schemaVersion: Int,
    val version: String = "",
    val unicodeNormalization: String = "NFC",
) {
    fun toPackInfo(): PackInfo = PackInfo(
        id = packId,
        subject = subject.ifBlank { displayName },
        language = language,
        subjectKeywords = subjectKeywords,
    )
}

/**
 * Single content chunk stored in v3 `chunks`.
 */
data class PackChunk(
    val chunkId: String,
    val lessonId: String? = null,
    val chapter: String = "",
    val section: String = "",
    val headingPath: String = "",
    val page: Int = 0,
    val contentLanguage: String = "en",
    val text: String,
    val chunkType: ChunkType = ChunkType.CONCEPT,
    val titleEn: String = "",
    val summaryEn: String = "",
)

/**
 * Deterministic lesson record stored in v3 `lessons`.
 */
data class LessonRecord(
    val lessonId: String,
    val titleTa: String,
    val titleEn: String = "",
    val author: String = "",
    val genre: String = "",
    val chapter: String = "",
    val firstPage: Int = 0,
)

/**
 * Structured glossary entry stored in v3 `glossary` (with linked synonyms from `glossary_synonyms`).
 */
data class GlossaryEntry(
    val entryId: String,
    val term: String,
    val meaningTa: String = "",
    val meaningEn: String = "",
    val lessonId: String? = null,
    val page: Int? = null,
    val synonyms: List<String> = emptyList(),
)

/**
 * Result of looking up a term in `glossary_synonyms`.
 * [isReverse] is true when the matched query term was found inside another entry's synonym list
 * (e.g., searching `வயல்` finds canonical entry `கழனி` or vice versa via reverse mapping).
 */
data class SynonymHit(
    val synonym: String,
    val entry: GlossaryEntry,
    val isReverse: Boolean,
)

/**
 * Ranked result from keyword search over pack chunks.
 */
data class KeywordSearchHit(
    val chunk: PackChunk,
    val score: Double,
    val bestSentence: String,
    val matchedTerms: Set<String>,
)

/**
 * Ranked match from searching lesson titles (`title_ta` / `title_en`).
 */
data class LessonMatchHit(
    val lesson: LessonRecord,
    val score: Double,
    val matchedTitle: String,
)

/**
 * Validation output emitted by [PackValidator] on pack load or install.
 */
data class PackValidationReport(
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val missingEnrichmentCount: Int = 0,
    val totalTamilChunks: Int = 0,
    val missingEnrichmentPct: Double = 0.0,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

enum class PackLoadStatus {
    VALID_V3,
    LEGACY_V1_ADAPTED,
    INVALID,
}

data class PackLoadResult(
    val sourceFileName: String,
    val status: PackLoadStatus,
    val meta: PackMeta? = null,
    val repository: PackRepository? = null,
    val validation: PackValidationReport,
) {
    val isUsable: Boolean get() = status != PackLoadStatus.INVALID && repository != null && meta != null
}

/**
 * Raw SQLite/fixture snapshot passed into [PackValidator] so missing tables, missing columns,
 * invalid `chunk_type` values, duplicates, dangling links, and enrichment warnings can be checked.
 */
data class RawPackSnapshot(
    val presentTables: Set<String>,
    val tableColumns: Map<String, Set<String>>,
    val metaValues: Map<String, String>,
    val rawChunks: List<RawChunkRow>,
    val rawLessons: List<LessonRecord>,
    val rawGlossary: List<GlossaryEntry>,
    val rawSynonymPairs: List<Pair<String, String>>,
) {
    data class RawChunkRow(
        val chunkId: String,
        val lessonId: String?,
        val chunkType: String?,
        val contentLanguage: String,
        val text: String,
        val titleEn: String?,
        val summaryEn: String?,
    )
}

/**
 * Pure-Kotlin vector hit returned by [PackVectorStore].
 */
data class VectorChunkHit(
    val chunkId: String,
    val score: Float,
)

/**
 * Pure-Kotlin abstraction over stored dense chunk embeddings (`chunk_vec`).
 * Implemented by [InMemoryPackVectorStore] (for both JVM tests and preloaded SQLite blobs).
 */
interface PackVectorStore {
    val embedderId: String
    val dimensions: Int
    val size: Int
    fun search(
        queryEmbedding: FloatArray,
        allowedChunkIds: Set<String>? = null,
        limit: Int = 12,
    ): List<VectorChunkHit>
}

class InMemoryPackVectorStore(
    override val embedderId: String,
    private val vectors: Map<String, FloatArray>,
    enableMeanCentering: Boolean = true,
    minVectorsForMeanCentering: Int = 16,
    minCentroidNormForMeanCentering: Float = 0.70f,
) : PackVectorStore {
    override val dimensions: Int = vectors.values.firstOrNull()?.size ?: 0
    override val size: Int get() = vectors.size

    val centroidNorm: Float
    val isMeanCentered: Boolean
    private val centroid: FloatArray?
    private val searchVectors: Map<String, FloatArray>

    init {
        if (vectors.isEmpty() || dimensions <= 0) {
            centroidNorm = 0f
            isMeanCentered = false
            centroid = null
            searchVectors = emptyMap()
        } else {
            val mean = FloatArray(dimensions)
            for (vec in vectors.values) {
                if (vec.size != dimensions) continue
                for (i in 0 until dimensions) {
                    mean[i] += vec[i]
                }
            }
            val invN = 1.0f / vectors.size.toFloat()
            var normSq = 0.0
            for (i in 0 until dimensions) {
                mean[i] *= invN
                normSq += mean[i].toDouble() * mean[i].toDouble()
            }
            centroidNorm = kotlin.math.sqrt(normSq).toFloat()

            val shouldCenter = enableMeanCentering &&
                vectors.size >= minVectorsForMeanCentering &&
                centroidNorm >= minCentroidNormForMeanCentering

            if (shouldCenter) {
                isMeanCentered = true
                centroid = mean
                searchVectors = HashMap<String, FloatArray>(vectors.size).apply {
                    for ((chunkId, vec) in vectors) {
                        if (vec.size == dimensions) {
                            put(chunkId, centerAndNormalize(vec, mean))
                        }
                    }
                }
            } else {
                isMeanCentered = false
                centroid = null
                searchVectors = vectors
            }
        }
    }

    override fun search(
        queryEmbedding: FloatArray,
        allowedChunkIds: Set<String>?,
        limit: Int,
    ): List<VectorChunkHit> {
        if (limit <= 0 || searchVectors.isEmpty() || dimensions <= 0) return emptyList()
        if (queryEmbedding.size != dimensions) return emptyList()

        val effectiveQuery = if (isMeanCentered && centroid != null) {
            centerAndNormalize(queryEmbedding, centroid)
        } else {
            queryEmbedding
        }

        val scored = ArrayList<VectorChunkHit>(minOf(searchVectors.size, limit * 4))
        for ((chunkId, vec) in searchVectors) {
            if (allowedChunkIds != null && chunkId !in allowedChunkIds) continue
            var dot = 0f
            for (i in effectiveQuery.indices) {
                dot += effectiveQuery[i] * vec[i]
            }
            scored += VectorChunkHit(chunkId = chunkId, score = dot)
        }
        return scored.sortedByDescending { it.score }.take(limit)
    }

    private companion object {
        fun centerAndNormalize(vec: FloatArray, centroid: FloatArray): FloatArray {
            val out = FloatArray(vec.size)
            var normSq = 0.0
            for (i in vec.indices) {
                val centered = vec[i] - centroid[i]
                out[i] = centered
                normSq += centered.toDouble() * centered.toDouble()
            }
            val norm = kotlin.math.sqrt(normSq).toFloat()
            if (norm > 1e-12f) {
                val invNorm = 1.0f / norm
                for (i in out.indices) {
                    out[i] *= invNorm
                }
            }
            return out
        }
    }
}
