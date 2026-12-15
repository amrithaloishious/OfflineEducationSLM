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
 * Outcome of a hybrid retrieval pass, including confidence-gate decision.
 */
data class RetrievalResult(
    val chunks: List<ScoredChunk>,
    val passedGate: Boolean,
    val confidenceLevel: ConfidenceLevel =
        if (passedGate) ConfidenceLevel.HIGH else ConfidenceLevel.LOW,
    val needsUserFeedback: Boolean = confidenceLevel == ConfidenceLevel.UNCERTAIN,
    val queryLanguage: String = "en",
    val isCrossLanguage: Boolean = false,
    val failureReason: String? = null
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
