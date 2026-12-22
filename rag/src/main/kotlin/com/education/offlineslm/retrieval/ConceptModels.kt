package com.education.offlineslm.retrieval

import com.education.offlineslm.pack.GlossaryEntry
import com.education.offlineslm.pack.PackChunk
import com.education.offlineslm.pipeline.Intent
import com.education.offlineslm.pipeline.QueryAnalysis

/**
 * Pure-Kotlin embedding abstraction for Concept Retrieval (`:rag` has zero Android imports).
 * Wrapped over `OnnxEmbedder` in `:app`; mocked with a fake in JVM unit tests.
 */
interface TextEmbedder {
    val embedderId: String
    val dimensions: Int
    val isReady: Boolean
    suspend fun embedQuery(text: String): FloatArray
}

object NoOpTextEmbedder : TextEmbedder {
    override val embedderId: String = "none"
    override val dimensions: Int = 384
    override val isReady: Boolean = false
    override suspend fun embedQuery(text: String): FloatArray = FloatArray(0)
}

/**
 * Pure-Kotlin SLM abstraction for Concept Retrieval answer modes M1/M2.
 * Wrapped over lazy `LlamaCppGenerator` in `:app`; faked in JVM unit tests.
 */
interface ConceptSlm {
    val isAvailable: Boolean
    val isLoaded: Boolean
    fun countTokens(text: String): Int
    suspend fun generate(
        request: SlmGenerationRequest,
        onLoadingChanged: (Boolean) -> Unit = {},
        onToken: (String) -> Unit = {},
    ): SlmGenerationResult
}

data class SlmGenerationRequest(
    val systemPrompt: String,
    val userPrompt: String,
    val maxNewTokens: Int,
    val temperature: Float,
    val topP: Float,
    val topK: Int,
    val stopTokens: List<String>,
    val enableThinking: Boolean = false,
    val grammar: String? = null,
)

data class SlmGenerationResult(
    val rawText: String,
    val firstTokenMs: Double,
    val totalMs: Double,
    val promptTokens: Int,
    val generatedTokens: Int = 0,
    val stopReason: String = "EOS",
)

object UnavailableConceptSlm : ConceptSlm {
    override val isAvailable: Boolean = false
    override val isLoaded: Boolean = false
    override fun countTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var ascii = 0
        var nonAscii = 0
        for (ch in text) {
            if (ch.code < 128) ascii++ else nonAscii++
        }
        return maxOf(1, (ascii + 3) / 4 + nonAscii * 2)
    }

    override suspend fun generate(
        request: SlmGenerationRequest,
        onLoadingChanged: (Boolean) -> Unit,
        onToken: (String) -> Unit,
    ): SlmGenerationResult {
        throw IllegalStateException("SLM runtime is not available.")
    }
}

/**
 * Output of Stage C1 (Query Builder — active pack only).
 */
data class BuiltConceptQuery(
    val wholeQuery: String,
    val tamilSpans: List<String>,
    val englishSpans: List<String>,
    val expandedTamilTerms: List<String>,
    val expandedEnglishTerms: List<String>,
    val matchedGlossaryEntries: List<GlossaryEntry>,
    val questionType: Intent,
    val analysis: QueryAnalysis,
)

/**
 * Single ranked candidate from BM25 or Vector lane.
 */
data class LaneCandidate(
    val chunk: PackChunk,
    val score: Double,
    val rank: Int,
    val bestSentence: String = "",
    val matchedTerms: Set<String> = emptySet(),
)

/**
 * Candidate produced by RRF fusion of BM25 and Vector lanes.
 */
data class FusedCandidate(
    val chunk: PackChunk,
    val rrfScore: Float,
    val bm25Score: Double?,
    val bm25Rank: Int?,
    val vectorScore: Float?,
    val vectorRank: Int?,
    val inBothLanes: Boolean,
    val bestSentence: String,
)

enum class GateVerdict {
    PASS,
    UNCERTAIN,
    FAIL,
}

data class GateInputs(
    val topRrfScore: Float,
    val rrfGap: Float,
    val bestVectorScore: Float?,
    val vectorGap: Float?,
    val topBm25Score: Double?,
    val inBothLanesCount: Int,
    val hasKeywordEvidence: Boolean,
    val isCrossLanguage: Boolean,
    val questionType: Intent,
    val vectorAvailable: Boolean,
)

data class GateEvaluation(
    val verdict: GateVerdict,
    val reason: String,
    val inputs: GateInputs,
)

enum class AnswerMode {
    SLM_EN_EN,
    SLM_EN_TA,
    EXTRACTIVE_TA_TA,
    NONE,
}

data class OutputCheckResult(
    val passed: Boolean,
    val isFormatErrorOnly: Boolean,
    val isNotFound: Boolean,
    val checkResults: List<String>,
    val failureReason: String? = null,
)
