package com.education.offlineslm.contracts

/**
 * A textbook chunk scored by hybrid retrieval (BM25 keyword + vector similarity + RRF).
 */
data class ScoredChunk(
    val chunkId: String,
    val text: String,
    val chapter: String = "",
    val headingPath: String = "",
    val page: Int = 0,
    val contentLanguage: String = "en",
    val keywordScore: Float? = null,
    val vectorScore: Float? = null,
    val rrfScore: Float = 0f
)

/**
 * Three-tier retrieval confidence used by RAG B to decide whether to answer
 * directly ([HIGH]), answer with a user-feedback check ([UNCERTAIN]), or
 * refuse/retry without calling the SLM ([LOW]).
 */
enum class ConfidenceLevel {
    HIGH,
    UNCERTAIN,
    LOW
}

/**
 * A single candidate hit from a retrieval lane (keyword or vector).
 */
data class LaneHit(
    val chunkId: String,
    val score: Float,
    val packId: String
)

/**
 * A single candidate hit from the glossary lane.
 */
data class GlossaryLaneHit(
    val term: String,
    val language: String,
    val meaningEn: String,
    val chunkId: String,
    val score: Float?,
    val packId: String
)

/**
 * Gate evaluation details captured for retrieval diagnostics.
 */
data class GateDecisionTrace(
    val level: String,
    val passed: Boolean,
    val needsFeedback: Boolean,
    val reason: String? = null,
    val topRrfScore: Float? = null,
    val bestVectorScore: Float? = null
)

/**
 * Per-stage timings (in milliseconds) for a single [Retriever.retrieve] call.
 */
data class RetrievalTimings(
    val languageMs: Long = 0L,
    val keywordMs: Long = 0L,
    val embedMs: Long = 0L,
    val vectorMs: Long = 0L,
    val glossaryMs: Long = 0L,
    val rrfMs: Long = 0L,
    val enrichMs: Long = 0L,
    val gateMs: Long = 0L,
    val totalMs: Long = 0L
)

/**
 * Full retrieval diagnostics for a single query, showing each lane's top hits,
 * gate decision, and stage timings.
 */
data class RetrievalDebugTrace(
    val packId: String,
    val detectedLanguage: String,
    val normalizedQuery: String,
    val keywordTop5: List<LaneHit> = emptyList(),
    val vectorTop5: List<LaneHit> = emptyList(),
    val glossaryTop5: List<GlossaryLaneHit> = emptyList(),
    val gateDecision: GateDecisionTrace? = null,
    val timingsMs: RetrievalTimings = RetrievalTimings()
)

/**
 * Outcome of a hybrid retrieval pass, including confidence-gate decision.
 */
data class RetrievalResult(
    val chunks: List<ScoredChunk>,
    val glossary: List<GlossaryEntry> = emptyList(),
    val passedGate: Boolean,
    val confidenceLevel: ConfidenceLevel =
        if (passedGate) ConfidenceLevel.HIGH else ConfidenceLevel.LOW,
    val needsUserFeedback: Boolean = confidenceLevel == ConfidenceLevel.UNCERTAIN,
    val queryLanguage: String = "en",
    val isCrossLanguage: Boolean = false,
    val failureReason: String? = null,
    val debugTrace: RetrievalDebugTrace? = null
)

/**
 * Contract for hybrid textbook pack retrieval (RAG A).
 *
 * Implementations must remain pure JVM / platform-agnostic so the same
 * retrieval pipeline runs on both desktop (evaluation) and Android.
 */
interface Retriever {

    /**
     * Searches the given pack for chunks relevant to [query] and applies
     * the confidence gate.
     *
     * @param query Normalized student question.
     * @param packId Identifier (or placeholder pack key/path) for the target pack.
     * @param limit Maximum number of fused chunks to return (default 4).
     */
    suspend fun retrieve(
        query: String,
        packId: String,
        limit: Int = 4
    ): RetrievalResult
}
