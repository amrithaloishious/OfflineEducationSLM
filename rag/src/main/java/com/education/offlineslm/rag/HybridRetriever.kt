package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.contracts.GateDecisionTrace
import com.education.offlineslm.contracts.GlossaryLaneHit
import com.education.offlineslm.contracts.LaneHit
import com.education.offlineslm.contracts.LanguageProcessor
import com.education.offlineslm.contracts.LanguageResult
import com.education.offlineslm.contracts.PackProvider
import com.education.offlineslm.contracts.RetrievalDebugTrace
import com.education.offlineslm.contracts.RetrievalResult
import com.education.offlineslm.contracts.RetrievalTimings
import com.education.offlineslm.contracts.Retriever
import com.education.offlineslm.contracts.ScoredChunk
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.text.Normalizer
import kotlin.math.roundToLong

/**
 * Pure-JVM hybrid retrieval pipeline (RAG A).
 *
 * Combines FTS5/BM25 keyword search and dense vector search via [RRF],
 * enriches chunks with metadata from [PackStore], and applies [ConfidenceGate].
 */
class HybridRetriever(
    private val embedder: Embedder,
    private val packProvider: PackProvider,
    private val languageProcessor: LanguageProcessor? = null,
    private val confidenceGate: ConfidenceGate = ConfidenceGate(),
    private val rrfK: Int = RRF.DEFAULT_K,
    private val candidateMultiplier: Int = 3,
    private val minCandidatesPerIndex: Int = 12
) : Retriever {

    override suspend fun retrieve(
        query: String,
        packId: String,
        limit: Int
    ): RetrievalResult {
        val totalStartNs = System.nanoTime()
        if (limit <= 0) {
            return RetrievalResult(
                chunks = emptyList(),
                passedGate = false,
                confidenceLevel = ConfidenceLevel.LOW,
                failureReason = "Requested limit must be positive.",
                debugTrace = RetrievalDebugTrace(
                    packId = packId,
                    detectedLanguage = "unknown",
                    normalizedQuery = "",
                    gateDecision = GateDecisionTrace(
                        level = ConfidenceLevel.LOW.name,
                        passed = false,
                        needsFeedback = false,
                        reason = "Requested limit must be positive."
                    ),
                    timingsMs = RetrievalTimings(totalMs = elapsedMs(totalStartNs))
                )
            )
        }

        val langStartNs = System.nanoTime()
        val langResult = languageProcessor?.detectAndNormalize(query)
            ?: defaultLanguageProcess(query)
        val languageMs = elapsedMs(langStartNs)
        val normalizedQuery = langResult.normalizedText

        if (normalizedQuery.isBlank()) {
            return RetrievalResult(
                chunks = emptyList(),
                passedGate = false,
                confidenceLevel = ConfidenceLevel.LOW,
                queryLanguage = langResult.detectedLanguage,
                failureReason = "Question is empty.",
                debugTrace = RetrievalDebugTrace(
                    packId = packId,
                    detectedLanguage = langResult.detectedLanguage,
                    normalizedQuery = normalizedQuery,
                    gateDecision = GateDecisionTrace(
                        level = ConfidenceLevel.LOW.name,
                        passed = false,
                        needsFeedback = false,
                        reason = "Question is empty."
                    ),
                    timingsMs = RetrievalTimings(
                        languageMs = languageMs,
                        totalMs = elapsedMs(totalStartNs)
                    )
                )
            )
        }

        val pack = packProvider.getPack(packId)
        val metadata = pack.packStore.getMetadata()
        if (metadata != null && metadata.embedderId != embedder.embedderId) {
            throw IllegalStateException(
                "Embedder mismatch for pack '$packId': pack requires '${metadata.embedderId}', " +
                    "but active embedder is '${embedder.embedderId}'."
            )
        }

        val candidateLimit = maxOf(limit * candidateMultiplier, minCandidatesPerIndex)
        val isDefinition = isDefinitionQuery(normalizedQuery)

        val (keywordTimed, embedTimed, glossaryTimed) = coroutineScope {
            val kwDeferred = async {
                val t0 = System.nanoTime()
                val hits = pack.keywordIndex.search(normalizedQuery, candidateLimit)
                hits to elapsedMs(t0)
            }
            val vecDeferred = async {
                val t0 = System.nanoTime()
                val emb = embedder.embedQuery(normalizedQuery)
                emb to elapsedMs(t0)
            }
            val glossaryDeferred = async {
                if (!isDefinition) {
                    emptyList<com.education.offlineslm.contracts.GlossaryEntry>() to 0L
                } else {
                    val t0 = System.nanoTime()
                    val hits = pack.packStore.searchGlossary(normalizedQuery, limit = 5)
                    hits to elapsedMs(t0)
                }
            }
            Triple(kwDeferred.await(), vecDeferred.await(), glossaryDeferred.await())
        }
        val (keywordHits, keywordMs) = keywordTimed
        val (queryEmbedding, embedMs) = embedTimed
        val (glossaryHits, glossaryMs) = glossaryTimed

        val vecSearchStartNs = System.nanoTime()
        val vectorHits = pack.vectorIndex.search(queryEmbedding, candidateLimit)
        val vectorMs = elapsedMs(vecSearchStartNs)

        val rrfStartNs = System.nanoTime()
        val fused = RRF.fuse(
            keywordResults = keywordHits,
            vectorResults = vectorHits,
            k = rrfK,
            limit = limit
        )
        val rrfMs = elapsedMs(rrfStartNs)

        val enrichStartNs = System.nanoTime()
        val storedChunksById = if (fused.isNotEmpty()) {
            pack.packStore.getChunks(fused.map { it.chunkId }).associateBy { it.chunkId }
        } else {
            emptyMap()
        }

        val enriched = fused.map { scored ->
            val stored = storedChunksById[scored.chunkId]
            if (stored == null) {
                scored
            } else {
                ScoredChunk(
                    chunkId = scored.chunkId,
                    text = stored.text.ifEmpty { scored.text },
                    chapter = stored.chapter,
                    headingPath = stored.headingPath,
                    page = stored.page,
                    contentLanguage = stored.contentLanguage,
                    keywordScore = scored.keywordScore,
                    vectorScore = scored.vectorScore,
                    rrfScore = scored.rrfScore
                )
            }
        }
        val enrichMs = elapsedMs(enrichStartNs)

        val isCrossLanguage = enriched.isNotEmpty() &&
            enriched.none { it.contentLanguage.equals(langResult.detectedLanguage, ignoreCase = true) }

        val keywordTop5Ids = keywordHits.take(5).map { it.chunkId }.toSet()
        val vectorTop5Ids = vectorHits.take(5).map { it.chunkId }.toSet()
        val vectorTopScoreGap = if (vectorHits.size >= 2) {
            vectorHits.first().score - vectorHits[minOf(4, vectorHits.lastIndex)].score
        } else {
            null
        }
        val hasKeywordEvidence = keywordHits.isNotEmpty()

        val gateStartNs = System.nanoTime()
        val gateDecision = confidenceGate.evaluate(
            chunks = enriched,
            isCrossLanguage = isCrossLanguage,
            keywordTop5Ids = keywordTop5Ids,
            vectorTop5Ids = vectorTop5Ids,
            vectorTopScoreGap = vectorTopScoreGap,
            hasKeywordEvidence = hasKeywordEvidence
        )
        val gateMs = elapsedMs(gateStartNs)
        val totalMs = elapsedMs(totalStartNs)

        val debugTrace = RetrievalDebugTrace(
            packId = packId,
            detectedLanguage = langResult.detectedLanguage,
            normalizedQuery = normalizedQuery,
            keywordTop5 = keywordHits.take(5).map { hit ->
                LaneHit(chunkId = hit.chunkId, score = hit.score, packId = packId)
            },
            vectorTop5 = vectorHits.take(5).map { hit ->
                LaneHit(chunkId = hit.chunkId, score = hit.score, packId = packId)
            },
            glossaryTop5 = glossaryHits.take(5).map { entry ->
                val resolvedId = entry.chunkId.ifBlank { "glossary_${entry.language}_${entry.term}" }
                GlossaryLaneHit(
                    term = entry.term,
                    language = entry.language,
                    meaningEn = entry.meaningEn,
                    chunkId = resolvedId,
                    score = null,
                    packId = packId
                )
            },
            gateDecision = GateDecisionTrace(
                level = gateDecision.level.name,
                passed = gateDecision.passed,
                needsFeedback = gateDecision.needsFeedback,
                reason = gateDecision.reason,
                topRrfScore = enriched.firstOrNull()?.rrfScore,
                bestVectorScore = enriched.mapNotNull { it.vectorScore }.maxOrNull()
            ),
            timingsMs = RetrievalTimings(
                languageMs = languageMs,
                keywordMs = keywordMs,
                embedMs = embedMs,
                vectorMs = vectorMs,
                glossaryMs = glossaryMs,
                rrfMs = rrfMs,
                enrichMs = enrichMs,
                gateMs = gateMs,
                totalMs = totalMs
            )
        )

        val hasGlossaryFallback = glossaryHits.isNotEmpty()
        return RetrievalResult(
            chunks = enriched,
            glossary = glossaryHits,
            passedGate = gateDecision.passed || hasGlossaryFallback,
            confidenceLevel = gateDecision.level,
            needsUserFeedback = gateDecision.needsFeedback,
            queryLanguage = langResult.detectedLanguage,
            isCrossLanguage = isCrossLanguage,
            failureReason = if (hasGlossaryFallback && !gateDecision.passed) null else gateDecision.reason,
            debugTrace = debugTrace
        )
    }

    private fun isDefinitionQuery(normalizedQuery: String): Boolean {
        val lower = normalizedQuery.lowercase()
        return DEFINITION_PATTERNS.any { it.containsMatchIn(lower) }
    }

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000.0).roundToLong().coerceAtLeast(0L)

    private fun defaultLanguageProcess(input: String): LanguageResult {
        val normalized = Normalizer.normalize(input, Normalizer.Form.NFC)
            .trim()
            .replace(WHITESPACE_REGEX, " ")
        val hasTamil = normalized.any { it in '\u0B80'..'\u0BFF' }
        val lang = if (hasTamil) "ta" else "en"
        return LanguageResult(detectedLanguage = lang, normalizedText = normalized)
    }

    private companion object {
        val WHITESPACE_REGEX = Regex("\\s+")
        val DEFINITION_PATTERNS = listOf(
            Regex("\\bwhat\\s+(?:is|are)\\b"),
            Regex("\\bwhat\\s+does\\b.*\\bmean\\b"),
            Regex("\\bwhat\\s+is\\s+meant\\s+by\\b"),
            Regex("\\bdefine\\b"),
            Regex("\\bdefinition\\s+of\\b"),
            Regex("\\bmeaning\\s+of\\b"),
            Regex("\\bmean\\s+by\\b"),
            Regex("என்றால்\\s+என்ன"),
            Regex("பொருள்\\s+(?:யாது|என்ன|கூறு|எழுது)"),
            Regex("என்பதன்\\s+பொருள்")
        )
    }
}
