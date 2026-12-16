package com.education.offlineslm.rag

import com.education.offlineslm.contracts.ConfidenceLevel
import com.education.offlineslm.contracts.Embedder
import com.education.offlineslm.contracts.LanguageProcessor
import com.education.offlineslm.contracts.LanguageResult
import com.education.offlineslm.contracts.PackProvider
import com.education.offlineslm.contracts.RetrievalResult
import com.education.offlineslm.contracts.Retriever
import com.education.offlineslm.contracts.ScoredChunk
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.text.Normalizer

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
        if (limit <= 0) {
            return RetrievalResult(
                chunks = emptyList(),
                passedGate = false,
                confidenceLevel = ConfidenceLevel.LOW,
                failureReason = "Requested limit must be positive."
            )
        }

        val langResult = languageProcessor?.detectAndNormalize(query)
            ?: defaultLanguageProcess(query)
        val normalizedQuery = langResult.normalizedText

        if (normalizedQuery.isBlank()) {
            return RetrievalResult(
                chunks = emptyList(),
                passedGate = false,
                confidenceLevel = ConfidenceLevel.LOW,
                queryLanguage = langResult.detectedLanguage,
                failureReason = "Question is empty."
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

        val (keywordHits, queryEmbedding, glossaryHits) = coroutineScope {
            val kwDeferred = async { pack.keywordIndex.search(normalizedQuery, candidateLimit) }
            val vecDeferred = async { embedder.embedQuery(normalizedQuery) }
            val glossaryDeferred = async { pack.packStore.searchGlossary(normalizedQuery, limit = 3) }
            Triple(kwDeferred.await(), vecDeferred.await(), glossaryDeferred.await())
        }

        val vectorHits = pack.vectorIndex.search(queryEmbedding, candidateLimit)

        val fused = RRF.fuse(
            keywordResults = keywordHits,
            vectorResults = vectorHits,
            k = rrfK,
            limit = limit
        )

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

        val glossaryChunks = glossaryHits.map { entry ->
            val resolvedId = entry.chunkId.ifBlank { "glossary_${entry.language}_${entry.term}" }
            ScoredChunk(
                chunkId = resolvedId,
                text = "Glossary (${entry.term}): ${entry.meaningEn}",
                chapter = "Glossary",
                headingPath = "Glossary > ${entry.term}",
                page = 0,
                contentLanguage = entry.language,
                keywordScore = 10.0f,
                vectorScore = 0.85f,
                rrfScore = 2.0f / (rrfK + 1)
            )
        }

        val combined = if (glossaryChunks.isEmpty()) {
            enriched
        } else {
            val seenIds = HashSet<String>(glossaryChunks.size + enriched.size)
            val merged = ArrayList<ScoredChunk>(limit)
            for (g in glossaryChunks) {
                if (seenIds.add(g.chunkId)) merged.add(g)
            }
            for (c in enriched) {
                if (merged.size >= limit) break
                if (seenIds.add(c.chunkId)) merged.add(c)
            }
            merged.take(limit)
        }

        val isCrossLanguage = combined.isNotEmpty() &&
            combined.none { it.contentLanguage.equals(langResult.detectedLanguage, ignoreCase = true) }

        val gateDecision = confidenceGate.evaluate(
            chunks = combined,
            isCrossLanguage = isCrossLanguage
        )

        return RetrievalResult(
            chunks = combined,
            passedGate = gateDecision.passed,
            confidenceLevel = gateDecision.level,
            needsUserFeedback = gateDecision.needsFeedback,
            queryLanguage = langResult.detectedLanguage,
            isCrossLanguage = isCrossLanguage,
            failureReason = gateDecision.reason
        )
    }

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
    }
}
